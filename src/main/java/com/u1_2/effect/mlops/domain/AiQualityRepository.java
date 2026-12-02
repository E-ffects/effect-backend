package com.u1_2.effect.mlops.domain;

import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * AI 결과와 사람 판정을 비교해 {@code app.ai_quality_daily}를 다시 계산함.
 *
 * <p>비교 단위(피드백 행)는 아래 CTE로 만들고 따로 뷰를 두지 않음. {@code pcb} 테이블은 원천 적재 Job이 만들어
 * 마이그레이션 시점에 없을 수 있어, 알림 작업처럼 실행할 때 있는지 확인하고 있는 것만 씀.
 *
 * <ul>
 *   <li>원인({@code DECISION}): 승인·확인된 {@code cause_decision}의 채택 원인 vs 그 분석의 AI 상위 3개</li>
 *   <li>원인({@code HISTORY}): 운영 판정이 없는 반품의 최신 분석 vs {@code pcb}의 QA 확정 원인</li>
 *   <li>재발({@code DECISION}): {@code rma_recurrence_decision}의 판정을 AI 용어로 바꾼 값 vs 판정 당시 AI 값</li>
 *   <li>재발({@code HISTORY}): 운영 판정이 없는 반품의 최신 분석 vs {@code pcb.recurrence_review} 최신 판정</li>
 *   <li>AI가 {@code PENDING_CAUSE_REVIEW}(원인 재검토)로 보류한 재발은 일치율 분모에서 빼고 보류율로 셈</li>
 * </ul>
 */
@Repository
@RequiredArgsConstructor
public class AiQualityRepository {

    // RecurrenceDecision.aiStatus, pcb.recurrence_review.verdict를 AI recurrence_check.status 용어로 맞춤
    private static final String TO_AI_STATUS = """
            CASE %s WHEN 'RECURRENCE' THEN 'RECURRENCE' WHEN 'SPREAD_RECURRENCE' THEN 'RECURRENCE'
                    WHEN 'PRE_ACTION_PRODUCT' THEN 'PRE_ACTION_PRODUCT'
                    WHEN 'NEW' THEN 'NOT_APPLICABLE' WHEN 'NOT_RECURRENCE' THEN 'NOT_APPLICABLE'
                    ELSE %<s END""";

    private static final String BASE = """
            WITH analyses AS (
                SELECT a.analysis_id, a.rma_id, a.analysis_state, a.completed_at, a.result_json,
                       a.warnings_json, a.error_json,
                       COALESCE(NULLIF(a.model_versions_json ->> 'cause_ranker', ''), 'none') AS cause_ranker,
                       (a.completed_at AT TIME ZONE 'Asia/Seoul')::date AS day
                FROM app.ai_analysis a
                WHERE a.completed_at IS NOT NULL
            ), ranked AS (
                SELECT an.*,
                       ARRAY(SELECT c ->> 'cause_code'
                             FROM jsonb_array_elements(COALESCE(an.result_json -> 'cause_candidates', '[]'::jsonb))
                                  WITH ORDINALITY AS t(c, ord)
                             WHERE ord <= 3 ORDER BY ord) AS ai_top3
                FROM analyses an
                WHERE an.analysis_state IN ('SUCCEEDED', 'PARTIAL')
            ), cause_decided AS (
                SELECT 'DECISION'::text AS source, (d.decided_at AT TIME ZONE 'Asia/Seoul')::date AS day,
                       r.cause_ranker, r.ai_top3, d.kept_default,
                       (SELECT c ->> 'cause_code' FROM jsonb_array_elements(d.candidates_json) c
                        WHERE c ->> 'status' = 'ADOPTED' LIMIT 1) AS truth
                FROM ranked r JOIN app.cause_decision d USING (analysis_id)
                WHERE d.approval_status IN ('APPROVED', 'CONFIRMED') AND d.decided_at IS NOT NULL
            ), cause_history AS (
                %s
            ), cause_rows AS (
                SELECT source, day, cause_ranker, truth, ai_top3, kept_default FROM cause_decided WHERE truth IS NOT NULL
                UNION ALL
                SELECT source, day, cause_ranker, truth, ai_top3, NULL FROM cause_history
            ), recurrence_decided AS (
                SELECT 'DECISION'::text AS source, (d.decided_at AT TIME ZONE 'Asia/Seoul')::date AS day,
                       COALESCE((SELECT a.cause_ranker FROM analyses a
                                 WHERE a.rma_id = d.rma_id AND a.completed_at <= d.decided_at
                                 ORDER BY a.completed_at DESC LIMIT 1), 'none') AS cause_ranker,
                       d.ai_status AS ai, %s AS qa
                FROM app.rma_recurrence_decision d
                WHERE d.ai_status IS NOT NULL
            ), recurrence_history AS (
                %s
            ), recurrence_rows AS (
                SELECT source, day, cause_ranker, ai, qa FROM recurrence_decided
                UNION ALL
                SELECT source, day, cause_ranker, ai, qa FROM recurrence_history
            ), metrics (day, source, cause_ranker, metric, hits, total) AS (
                SELECT day, source, cause_ranker, 'cause_top1', count(*) FILTER (WHERE ai_top3[1] = truth), count(*)
                FROM cause_rows GROUP BY day, source, cause_ranker
                UNION ALL
                SELECT day, source, cause_ranker, 'cause_top3', count(*) FILTER (WHERE truth = ANY (ai_top3)), count(*)
                FROM cause_rows GROUP BY day, source, cause_ranker
                UNION ALL
                -- QA가 미리 골라 둔 1순위를 바꾼 판정만. 그대로 승인한 건까지 세면 실제보다 높게 나옴
                SELECT day, source, cause_ranker, 'cause_top1_direct', count(*) FILTER (WHERE ai_top3[1] = truth), count(*)
                FROM cause_rows WHERE kept_default = false GROUP BY day, source, cause_ranker
                UNION ALL
                SELECT day, source, cause_ranker, 'cause_top3_direct', count(*) FILTER (WHERE truth = ANY (ai_top3)), count(*)
                FROM cause_rows WHERE kept_default = false GROUP BY day, source, cause_ranker
                UNION ALL
                SELECT day, source, cause_ranker, 'recurrence_match', count(*) FILTER (WHERE ai = qa),
                       count(*) FILTER (WHERE ai <> 'PENDING_CAUSE_REVIEW')
                FROM recurrence_rows GROUP BY day, source, cause_ranker
                UNION ALL
                SELECT day, source, cause_ranker, 'recurrence_pending', count(*) FILTER (WHERE ai = 'PENDING_CAUSE_REVIEW'), count(*)
                FROM recurrence_rows GROUP BY day, source, cause_ranker
                UNION ALL
                SELECT day, 'ALL', cause_ranker, m.metric, count(*) FILTER (WHERE m.hit), count(*)
                FROM analyses
                CROSS JOIN LATERAL (VALUES
                    ('analysis_partial', analysis_state = 'PARTIAL'),
                    ('analysis_failed', analysis_state = 'FAILED'),
                    ('analysis_lost', error_json ->> 'code' = 'ANALYSIS_LOST'),
                    -- JdbcClient가 ?를 파라미터로 읽어 jsonb ? 대신 @>를 씀
                    ('masking_unavailable', COALESCE(warnings_json @> '["MASKING_UNAVAILABLE"]'::jsonb, false))
                ) AS m(metric, hit)
                WHERE analysis_state IN ('SUCCEEDED', 'PARTIAL', 'FAILED')
                GROUP BY day, cause_ranker, m.metric
            )
            INSERT INTO app.ai_quality_daily (day, source, cause_ranker, metric, hits, total, computed_at)
            SELECT day, source, cause_ranker, metric, hits, total, :now FROM metrics WHERE total > 0
            """;

    private static final String CAUSE_HISTORY = """
                SELECT DISTINCT ON (r.rma_id) 'HISTORY'::text AS source, r.day, r.cause_ranker, r.ai_top3,
                       ca.cause_code AS truth
                FROM ranked r
                JOIN pcb.rma_item i ON i.rma_id = r.rma_id
                JOIN pcb.claim_cause cc ON cc.rma_item_id = i.rma_item_id
                JOIN pcb.cause_assessment ca ON ca.cause_assessment_id = cc.cause_assessment_id
                WHERE NOT EXISTS (SELECT 1 FROM app.cause_decision d
                                  WHERE d.rma_id = r.rma_id AND d.approval_status IN ('APPROVED', 'CONFIRMED'))
                ORDER BY r.rma_id, r.completed_at DESC, r.analysis_id DESC, cc.decided_at DESC NULLS LAST""";

    private static final String RECURRENCE_HISTORY = """
                SELECT DISTINCT ON (r.rma_id) 'HISTORY'::text AS source, r.day, r.cause_ranker,
                       r.result_json #>> '{recurrence_check,status}' AS ai, %s AS qa
                FROM ranked r
                JOIN pcb.rma_item i ON i.rma_id = r.rma_id
                JOIN pcb.recurrence_review v ON v.rma_item_id = i.rma_item_id
                WHERE r.result_json #>> '{recurrence_check,status}' IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM app.rma_recurrence_decision d WHERE d.rma_id = r.rma_id)
                ORDER BY r.rma_id, r.completed_at DESC, r.analysis_id DESC, v.reviewed_at DESC""";

    private static final String EMPTY_CAUSE = """
                SELECT NULL::text AS source, NULL::date AS day, NULL::text AS cause_ranker, NULL::text[] AS ai_top3,
                       NULL::text AS truth WHERE false""";

    private static final String EMPTY_RECURRENCE = """
                SELECT NULL::text AS source, NULL::date AS day, NULL::text AS cause_ranker, NULL::text AS ai,
                       NULL::text AS qa WHERE false""";

    private final JdbcClient jdbcClient;

    /** 여러 서버가 동시에 실행해도 한 트랜잭션만 다시 계산함. 호출하는 쪽이 트랜잭션을 염 */
    public boolean tryLock() {
        return jdbcClient.sql("SELECT pg_try_advisory_xact_lock(40215, 2)").query(Boolean.class).single();
    }

    /** 전체를 지우고 다시 계산함. 판정은 분석보다 늦게 들어와 지난 날짜도 바뀔 수 있어 범위를 자르지 않음 */
    public int recompute(OffsetDateTime now) {
        var sources = jdbcClient.sql("""
                SELECT (to_regclass('pcb.rma_item') IS NOT NULL AND to_regclass('pcb.claim_cause') IS NOT NULL
                        AND to_regclass('pcb.cause_assessment') IS NOT NULL) AS cause_history,
                       (to_regclass('pcb.rma_item') IS NOT NULL
                        AND to_regclass('pcb.recurrence_review') IS NOT NULL) AS recurrence_history
                """).query(Sources.class).single();
        String sql = BASE.formatted(
                sources.causeHistory() ? CAUSE_HISTORY : EMPTY_CAUSE,
                TO_AI_STATUS.formatted("d.decision"),
                sources.recurrenceHistory() ? RECURRENCE_HISTORY.formatted(TO_AI_STATUS.formatted("v.verdict"))
                        : EMPTY_RECURRENCE);
        jdbcClient.sql("DELETE FROM app.ai_quality_daily").update();
        return jdbcClient.sql(sql).param("now", now).update();
    }

    private record Sources(boolean causeHistory, boolean recurrenceHistory) {
    }
}
