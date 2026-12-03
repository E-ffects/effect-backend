package com.u1_2.effect.alert.domain;

import com.u1_2.effect.global.time.KoreaDateRange;
import com.u1_2.effect.global.time.KoreaTime;
import com.u1_2.effect.rma.domain.RmaHistoryOrder;
import com.u1_2.effect.rma.domain.RmaSeverity;
import java.time.Clock;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AlertSourceRepository {

    private static final String INSERT_EVENTS = """
            INSERT INTO app.alert (source_key, type, rma_id, corrective_action_id, target_label,
                                   reason, check_items, created_at, pattern_id)
            SELECT e.source_key, e.type, e.rma_id, e.corrective_action_id,
                   concat_ws(' · ', c.reported_part_no, e.rma_id), e.reason, e.check_items, e.event_at, e.pattern_id
            FROM events e JOIN pcb.rma_claim c USING (rma_id)
            WHERE NOT EXISTS (SELECT 1 FROM app.alert a WHERE a.source_key = e.source_key)
              -- 데이터셋의 미래 기록은 그 시각이 지난 뒤 다음 갱신 때 알림이 됨
              AND e.event_at <= :now AND CAST(c.opened_at AS timestamptz) <= :now
            ORDER BY e.event_at, e.source_key
            ON CONFLICT (source_key) DO NOTHING
            """;

    // 급증 기준: 최근 30일 10건 이상, 직전 30일보다 5건 이상 그리고 50% 이상 증가
    static final int SPIKE_MIN_RECENT = 10;
    static final int SPIKE_MIN_INCREASE = 5;
    static final int SPIKE_MIN_INCREASE_PERCENT = 50;

    private final JdbcClient jdbcClient;
    private final Clock appClock;

    public void refresh() {
        // 여러 서버가 동시에 실행돼도 하나의 트랜잭션만 이벤트를 추가해 ID 순서를 유지함
        boolean locked = jdbcClient.sql("SELECT pg_try_advisory_xact_lock(40215, 1)").query(Boolean.class).single();
        if (!locked) {
            return;
        }
        var sources = jdbcClient.sql("""
                SELECT (to_regclass('pcb.qa_triage') IS NOT NULL AND to_regclass('pcb.rma_claim') IS NOT NULL)
                        AS case_events,
                    (to_regclass('pcb.rma_item') IS NOT NULL AND to_regclass('pcb.symptom_assessment') IS NOT NULL
                    AND to_regclass('pcb.symptom_definition') IS NOT NULL) AS spikes
                """).query(SourceAvailability.class).single();
        if (!sources.caseEvents()) {
            return;
        }
        insertCaseEvents();
        if (sources.spikes()) {
            insertSpikeEvents();
        }
    }

    private void insertCaseEvents() {
        jdbcClient.sql("""
                WITH critical AS (
                    SELECT DISTINCT ON (q.rma_id) q.rma_id, q.decided_at::timestamptz AS event_at
                    FROM pcb.qa_triage q
                    WHERE q.severity >= :critical
                    ORDER BY q.rma_id, q.decided_at::timestamptz, q.triage_id
                ), latest_ai AS (
                    -- 먼저 최신 완료 분석을 고름. 실패한 최신 분석 대신 과거 결과로 알림을 만들지 않음
                    SELECT DISTINCT ON (rma_id) rma_id, analysis_id, completed_at, analysis_state,
                           result_json -> 'recurrence_check' AS recurrence
                    FROM app.ai_analysis
                    WHERE completed_at IS NOT NULL
                    ORDER BY rma_id, completed_at DESC, created_at DESC, analysis_id DESC
                ), review_candidates AS (
                    SELECT rma_id, analysis_id, completed_at,
                           recurrence ->> 'status' AS recurrence_status,
                           recurrence ->> 'suggestion' AS suggestion,
                           NULLIF(btrim(recurrence #>> '{checks,lot_id}'), '') AS lot_id,
                           NULLIF(btrim(recurrence #>> '{checks,cause_code}'), '') AS cause_code,
                           recurrence #>> '{corrective_action,corrective_action_id}' AS corrective_action_id,
                           recurrence #>> '{corrective_action,investigation_id}' AS pattern_id
                    FROM latest_ai WHERE analysis_state IN ('SUCCEEDED', 'PARTIAL')
                ), recurrence_requests AS (
                    -- 같은 Lot·원인을 이번 작업에서 한 건만 고르고, 이미 발행했는지는 저장된 키로 확인함
                    SELECT DISTINCT ON (lot_id, cause_code) rma_id, completed_at, suggestion, lot_id, cause_code,
                           corrective_action_id, pattern_id
                    FROM review_candidates ai
                    WHERE recurrence_status = 'RECURRENCE'
                      AND lot_id IS NOT NULL AND cause_code IS NOT NULL
                      AND NOT EXISTS (SELECT 1 FROM app.rma_recurrence_decision d WHERE d.rma_id = ai.rma_id)
                    ORDER BY lot_id, cause_code, completed_at, rma_id
                ), cause_check_requests AS (
                    -- Lot·원인 정보가 비어 있어도 원인 확인 요청 대상임. 해당 분석에 이미 확정한 원인이 있으면 제외함
                    SELECT ai.rma_id, ai.completed_at
                    FROM review_candidates ai
                    WHERE ai.recurrence_status = 'PENDING_CAUSE_REVIEW'
                      AND NOT EXISTS (
                          SELECT 1 FROM app.cause_decision d
                          WHERE d.analysis_id = ai.analysis_id AND d.approval_status IN ('APPROVED', 'CONFIRMED')
                      )
                ), events (source_key, type, rma_id, corrective_action_id, event_at, reason, check_items, pattern_id) AS (
                    SELECT 'critical:' || rma_id, :criticalType, rma_id, NULL, event_at,
                           '품질 판정에서 고위험으로 기록됨', '접수 상세의 QA 판정과 근거 확인', NULL
                    FROM critical
                    UNION ALL
                    SELECT 'recurrence-review:' || jsonb_build_array(lot_id, cause_code)::text,
                           :recurrenceReviewType, rma_id, corrective_action_id, completed_at,
                           CASE WHEN suggestion = '확산형 재발'
                               THEN 'AI가 확산형 재발을 제안함' ELSE 'AI가 재발을 제안함' END,
                           '대책 시행일, Lot 생산 시작일, 같은 원인과 조치 범위 근거 확인', pattern_id
                    FROM recurrence_requests
                    UNION ALL
                    SELECT 'cause-check:' || rma_id, :causeCheckType, rma_id, NULL, completed_at,
                           'AI 분석에서 원인 확인이 필요함', '접수 증상과 부족한 원인 근거 확인', NULL
                    FROM cause_check_requests
                    UNION ALL
                    SELECT 'cause-outcome:' || analysis_id, :causeOutcomeType, rma_id, NULL, decided_at,
                           CASE approval_status
                               WHEN 'APPROVED' THEN '원인 후보가 승인됨'
                               WHEN 'CONFIRMED' THEN '원인 후보 확인이 완료됨'
                               WHEN 'REJECTED' THEN '원인 후보가 반려됨'
                           END, '접수 상세에서 원인 판정 결과 확인', NULL
                    FROM app.cause_decision
                    WHERE approval_status IN ('APPROVED', 'CONFIRMED', 'REJECTED') AND decided_at IS NOT NULL
                    UNION ALL
                    SELECT 'analysis-outcome:' || analysis_id, :analysisOutcomeType, rma_id, NULL, completed_at,
                           CASE analysis_state
                               WHEN 'SUCCEEDED' THEN 'AI 분석이 완료됨'
                               WHEN 'PARTIAL' THEN 'AI 분석이 일부 완료됨'
                               WHEN 'FAILED' THEN 'AI 분석에 실패함'
                           END, '접수 상세에서 분석 상태와 결과 확인', NULL
                    FROM app.ai_analysis
                    WHERE analysis_state IN ('SUCCEEDED', 'PARTIAL', 'FAILED') AND completed_at IS NOT NULL
                    UNION ALL
                    -- 저장이 완료된 신규 접수를 알림 대상으로 삼아 AI 처리에 실패해도 품질 담당자에게 보이게 함
                    SELECT 'new-intake:' || rma_id, :newIntakeType, rma_id, NULL, created_at,
                           '새로운 반품 접수가 저장됨', '접수 원문과 분류·QA 진행 상태 확인', NULL
                    FROM app.intake
                    WHERE notify_quality_on_intake
                )
                """ + INSERT_EVENTS)
                .param("critical", RmaSeverity.CRITICAL.minimum())
                .param("criticalType", AlertType.CRITICAL.label())
                .param("recurrenceReviewType", AlertType.RECURRENCE_REVIEW_REQUEST.label())
                .param("causeCheckType", AlertType.CAUSE_CHECK_REQUEST.label())
                .param("causeOutcomeType", AlertType.CAUSE_OUTCOME.label())
                .param("analysisOutcomeType", AlertType.ANALYSIS_OUTCOME.label())
                .param("newIntakeType", AlertType.NEW_INTAKE.label())
                .param("now", OffsetDateTime.now(appClock))
                .update();
    }

    private void insertSpikeEvents() {
        OffsetDateTime now = OffsetDateTime.now(appClock);
        // 대시보드와 같은 서울 날짜 범위를 쓰고 당일에는 현재 시각까지의 접수만 셈
        var period = KoreaDateRange.resolve(null, null, KoreaTime.inSeoul(now).toLocalDate());

        // 접수 하나에 분류나 품목이 여러 개 있어도 목록과 같은 최신 분류로 한 번만 셈
        jdbcClient.sql("""
                WITH classified AS (
                    SELECT DISTINCT ON (c.rma_id) c.rma_id, c.reported_part_no, d.major_code, d.major_name,
                           c.opened_at::timestamptz AS opened_at
                    FROM pcb.rma_claim c JOIN pcb.rma_item i USING (rma_id)
                    JOIN pcb.symptom_assessment symptom USING (rma_item_id)
                    JOIN pcb.symptom_definition d ON d.minor_code = symptom.primary_label
                    WHERE c.opened_at::timestamptz BETWEEN :baselineFrom AND :now
                    ORDER BY c.rma_id, %s
                ), spikes AS (
                    SELECT (array_agg(rma_id ORDER BY opened_at DESC, rma_id DESC))[1] AS rma_id,
                           (array_agg(major_name ORDER BY opened_at DESC, rma_id DESC))[1] AS major_name,
                           reported_part_no, major_code,
                           count(*) FILTER (WHERE opened_at >= :recentFrom) AS recent,
                           count(*) FILTER (WHERE opened_at < :recentFrom) AS previous
                    FROM classified
                    GROUP BY reported_part_no, major_code
                ), increases AS (
                    SELECT *, recent - previous AS increase FROM spikes
                ), events AS (
                    -- 새 접수마다 알림이 쌓이지 않게 품번·대분류별로 서울 날짜당 한 번만 만듦
                    SELECT 'spike:' || jsonb_build_array(reported_part_no, major_code, :today)::text AS source_key,
                           :spikeType AS type, rma_id,
                           NULL::text AS corrective_action_id, CAST(:now AS timestamptz) AS event_at,
                           format('같은 품번과 불량 대분류(%%s) 접수가 직전 30일보다 %%s건 증가함',
                                  major_name, increase) AS reason,
                           '최근 30일 접수 추이와 불량 분류 확인' AS check_items, NULL::text AS pattern_id
                    FROM increases
                    -- 건수가 적은 품번의 작은 변동은 빼고, 최근 건수와 증가율이 모두 기준을 넘을 때만 급증으로 봄
                    WHERE recent >= :minRecent AND increase >= :minIncrease
                      AND increase * 100 >= previous * :minIncreasePercent
                )
                """.formatted(RmaHistoryOrder.SYMPTOM) + INSERT_EVENTS)
                .param("spikeType", AlertType.SPIKE.label())
                .param("today", KoreaTime.inSeoul(now).toLocalDate().toString())
                .param("minRecent", SPIKE_MIN_RECENT)
                .param("minIncrease", SPIKE_MIN_INCREASE)
                .param("minIncreasePercent", SPIKE_MIN_INCREASE_PERCENT)
                .param("now", now)
                .param("recentFrom", period.start())
                .param("baselineFrom", period.previousStart())
                .update();
    }

    private record SourceAvailability(boolean caseEvents, boolean spikes) {
    }
}
