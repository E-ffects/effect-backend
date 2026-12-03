package com.u1_2.effect.alert;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.u1_2.effect.TestcontainersConfiguration;
import com.u1_2.effect.alert.domain.AlertSourceRepository;
import com.u1_2.effect.config.jwt.JwtProvider;
import com.u1_2.effect.user.domain.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "app.clock.fixed=2025-12-31T09:00:00+09:00")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Transactional
@Sql("/sql/alert-fixture.sql")
class AlertsIntegrationTest {

    private static final String ALERTS = "/api/alerts";
    private static final long USER = 91001;
    private static final long OTHER_USER = 91002;

    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    @Autowired AlertSourceRepository sources;
    @Autowired JdbcClient jdbcClient;

    long criticalId;
    long suspectedId;

    @BeforeEach
    void 원본에서_알림을_생성한다() {
        sources.refresh();
        criticalId = id("고위험");
        // 정책 변경 전에 저장된 알림도 조회·읽음·숨김이 가능해야 함
        jdbcClient.sql("""
                INSERT INTO app.alert (source_key, type, rma_id, corrective_action_id, target_label,
                                       reason, check_items, created_at)
                VALUES ('legacy-suspected', '재발 의심', 'RMA-B', 'CA-02', 'PCB-B · RMA-B',
                        '기존 알림', '기존 확인 항목', '2025-12-19T01:00:00Z')
                """).update();
        suspectedId = id("재발 의심");
    }

    @Test
    void 기능_적용_후_저장한_접수만_처리_상태와_관계없이_품질_알림을_한번_만든다() throws Exception {
        jdbcClient.sql("""
                INSERT INTO pcb.rma_claim (rma_id, reported_part_no) VALUES ('RMA-NEW-INTAKE', 'PCB-NEW');
                INSERT INTO app.intake (rma_id, intake_state, created_by, created_at, updated_at, notify_quality_on_intake)
                VALUES ('RMA-A', 'ACCEPTED', 91001, '2025-12-17T09:00:00+09:00', CURRENT_TIMESTAMP, FALSE);
                INSERT INTO app.intake (rma_id, intake_state, created_by, created_at, updated_at)
                VALUES ('RMA-NEW-INTAKE', 'FAILED', 91001, '2025-12-20T01:00:00Z', CURRENT_TIMESTAMP);
                """).update();
        sources.refresh();
        long newIntakeId = id("신규 반품 접수");
        jdbcClient.sql("UPDATE app.intake SET intake_state = 'ACCEPTED' WHERE rma_id = 'RMA-NEW-INTAKE'").update();
        sources.refresh();

        mvc.perform(quality(get(ALERTS)).param("type", "신규 반품 접수").param("after_id", Long.toString(suspectedId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.items.length()").value(1))
                .andExpect(jsonPath("$.content.items[0].id").value(newIntakeId))
                .andExpect(jsonPath("$.content.items[0].rma_id").value("RMA-NEW-INTAKE"))
                .andExpect(jsonPath("$.content.items[0].target_label").value("PCB-NEW · RMA-NEW-INTAKE"))
                .andExpect(jsonPath("$.content.items[0].created_at").value("2025-12-20T10:00:00+09:00"))
                .andExpect(jsonPath("$.content.unread_by_type['신규 반품 접수']").value(1));
        mvc.perform(request(get(ALERTS), USER, Role.CS).param("type", "신규 반품 접수"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 급증은_서울_날짜의_두_기간을_비교하고_최신_분류로_접수를_한번만_센다() throws Exception {
        jdbcClient.sql("""
                INSERT INTO pcb.rma_claim (rma_id, reported_part_no, opened_at)
                VALUES ('SPIKE-OLD', 'PCB-S', '2025-11-01T23:59:59+09:00'),
                       ('SPIKE-BASE', 'PCB-S', '2025-11-02T00:00:00+09:00'),
                       ('SPIKE-1', 'PCB-S', '2025-12-01T15:00:00Z'),
                       ('SPIKE-2', 'PCB-S', '2025-12-04T00:00:00+09:00'),
                       ('SPIKE-3', 'PCB-S', '2025-12-15T00:00:00+09:00'),
                       ('SPIKE-4', 'PCB-S', '2025-12-31T08:00:00+09:00'),
                       ('SPIKE-5', 'PCB-S', '2025-12-10T00:00:00+09:00'),
                       ('SPIKE-FUTURE', 'PCB-S', '2025-12-31T11:00:00+09:00');
                INSERT INTO pcb.rma_claim (rma_id, reported_part_no, opened_at)
                SELECT 'SPIKE-' || n, 'PCB-S', '2025-12-20T00:00:00+09:00' FROM generate_series(6, 11) n;
                -- 직전 20건에서 28건으로 8건 늘었지만 증가율이 50%에 못 미쳐 급증이 아님
                INSERT INTO pcb.rma_claim (rma_id, reported_part_no, opened_at)
                SELECT 'SPIKE-T-' || n, 'PCB-T',
                       CASE WHEN n <= 20 THEN '2025-11-15T00:00:00+09:00' ELSE '2025-12-15T00:00:00+09:00' END
                FROM generate_series(1, 48) n;
                -- 직전 1건에서 6건으로 늘었지만 최근 건수가 10건에 못 미쳐 급증이 아님
                INSERT INTO pcb.rma_claim (rma_id, reported_part_no, opened_at)
                SELECT 'SPIKE-U-' || n, 'PCB-U',
                       CASE WHEN n <= 1 THEN '2025-11-15T00:00:00+09:00' ELSE '2025-12-15T00:00:00+09:00' END
                FROM generate_series(1, 7) n;
                INSERT INTO pcb.symptom_definition VALUES ('M1', 'MAJ', '전기적 불량'), ('M2', 'OTHER', '외관');
                INSERT INTO pcb.rma_item SELECT 'ITEM-' || rma_id, rma_id FROM pcb.rma_claim WHERE rma_id LIKE 'SPIKE-%';
                INSERT INTO pcb.symptom_assessment
                    SELECT 'A-' || rma_item_id, rma_item_id, 'M1', '2025-12-20T01:00:00+09:00'
                    FROM pcb.rma_item WHERE rma_id LIKE 'SPIKE-%';
                INSERT INTO pcb.symptom_assessment
                    VALUES ('B-old', 'ITEM-SPIKE-4', 'M2', '2025-12-19T01:00:00+09:00');
                """).update();
        sources.refresh();
        sources.refresh();

        mvc.perform(quality(get(ALERTS)).param("type", "급증"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.items.length()").value(1))
                .andExpect(jsonPath("$.content.items[0].rma_id").value("SPIKE-4"))
                .andExpect(jsonPath("$.content.items[0].reason").value("같은 품번과 불량 대분류(전기적 불량) 접수가 직전 30일보다 10건 증가함"))
                .andExpect(jsonPath("$.content.unread_by_type['급증']").value(1));
    }

    @Test
    void 재발을_제안한_완료_결과에서_Lot과_원인별로_검토_요청을_한번_만든다() throws Exception {
        jdbcClient.sql("""
                INSERT INTO pcb.rma_claim (rma_id, reported_part_no)
                VALUES ('RMA-C', 'PCB-C'), ('RMA-D', 'PCB-D'), ('RMA-E', 'PCB-E'), ('RMA-F', 'PCB-F');
                """).update();
        recurrenceResult("pending-a", "RMA-A", "SUCCEEDED", "PENDING_CAUSE_REVIEW", null,
                "LOT-1", "CAUSE-1", false, "2025-12-20T00:00:00Z");
        recurrenceResult("followup-b", "RMA-B", "PARTIAL", "RECURRENCE", "확산형 재발",
                "LOT-1", "CAUSE-1", true, "2025-12-20T01:00:00Z");
        recurrenceResult("same-key-c", "RMA-C", "SUCCEEDED", "RECURRENCE", "재발",
                "LOT-1", "CAUSE-1", false, "2025-12-20T02:00:00Z");
        recurrenceResult("other-cause-d", "RMA-D", "SUCCEEDED", "RECURRENCE", "재발",
                "LOT-1", "CAUSE-2", false, "2025-12-20T03:00:00Z");
        recurrenceResult("other-lot-e", "RMA-E", "SUCCEEDED", "RECURRENCE", "재발",
                "LOT-2", "CAUSE-1", false, "2025-12-20T04:00:00Z");
        recurrenceResult("missing-lot-f", "RMA-F", "SUCCEEDED", "RECURRENCE", "재발",
                null, "CAUSE-1", false, "2025-12-20T05:00:00Z");
        sources.refresh();
        sources.refresh();

        mvc.perform(quality(get(ALERTS)).param("type", "재발 검토 요청"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.items[*].rma_id", containsInAnyOrder("RMA-B", "RMA-D", "RMA-E")))
                .andExpect(jsonPath("$.content.items[2].rma_id").value("RMA-B"))
                .andExpect(jsonPath("$.content.items[2].recur_id").value("CA-02"))
                .andExpect(jsonPath("$.content.items[2].pattern_id").value("INV-01"))
                .andExpect(jsonPath("$.content.items[2].reason").value("AI가 확산형 재발을 제안함"))
                .andExpect(jsonPath("$.content.unread_by_type['재발 검토 요청']").value(3));
    }

    @Test
    void 이미_판정했거나_최근_완료_결과에서_재발이_아닌_경우_검토_요청을_만들지_않는다() throws Exception {
        jdbcClient.sql("""
                INSERT INTO pcb.corrective_action VALUES ('CA-02', 'INV-01');
                INSERT INTO pcb.rma_item VALUES ('ITEM-A', 'RMA-A');
                INSERT INTO pcb.recurrence_review VALUES
                    ('REV-CONFIRMED-A', 'ITEM-A', 'CA-02', 'RECURRENCE', '2025-12-20T00:00:00Z'),
                    ('REV-CONFIRMED-B', 'ITEM-B1', 'CA-02', 'RECURRENCE', '2025-12-20T01:00:00Z');
                INSERT INTO app.rma_recurrence_decision (rma_id, decision, decided_by, decided_by_name, decided_at)
                VALUES ('RMA-A', 'SPREAD_RECURRENCE', :user, '품질 A', '2025-12-22T01:00:00Z');
                """).param("user", USER).update();
        recurrenceResult("decided-a", "RMA-A", "SUCCEEDED", "RECURRENCE", "확산형 재발",
                "LOT-1", "CAUSE-1", false, "2025-12-20T00:00:00Z");
        recurrenceResult("old-b", "RMA-B", "SUCCEEDED", "RECURRENCE", "재발",
                "LOT-2", "CAUSE-1", false, "2025-12-20T01:00:00Z");
        recurrenceResult("new-b", "RMA-B", "SUCCEEDED", "PRE_ACTION_PRODUCT", "조치 전 생산품",
                "LOT-2", "CAUSE-1", false, "2025-12-20T02:00:00Z");
        sources.refresh();

        for (String type : new String[]{"재발 검토 요청", "반복 재발", "확산형", "재발 의심"}) {
            mvc.perform(quality(get(ALERTS)).param("type", type).param("after_id", Long.toString(suspectedId)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.content.items").isEmpty());
        }
    }

    @Test
    void 원인_확인_대기는_아직_원인이_확정되지_않은_접수에만_한번_알린다() throws Exception {
        recurrenceResult("pending-old-a", "RMA-A", "SUCCEEDED", "PENDING_CAUSE_REVIEW", null,
                null, null, false, "2025-12-20T00:00:00Z");
        recurrenceResult("pending-b", "RMA-B", "PARTIAL", "PENDING_CAUSE_REVIEW", null,
                "LOT-1", "CAUSE-1", false, "2025-12-20T01:00:00Z");
        jdbcClient.sql("""
                INSERT INTO app.cause_decision (rma_id, analysis_id, analysis_level, approval_status, decided_at)
                VALUES ('RMA-B', 'pending-b', 'L2', 'CONFIRMED', '2025-12-20T02:00:00Z')
                """).update();
        sources.refresh();
        recurrenceResult("pending-new-a", "RMA-A", "PARTIAL", "PENDING_CAUSE_REVIEW", null,
                null, null, false, "2025-12-20T03:00:00Z");
        sources.refresh();

        mvc.perform(quality(get(ALERTS)).param("type", "원인 확인 요청"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.items.length()").value(1))
                .andExpect(jsonPath("$.content.items[0].rma_id").value("RMA-A"))
                .andExpect(jsonPath("$.content.items[0].created_at").value("2025-12-20T09:00:00+09:00"))
                .andExpect(jsonPath("$.content.unread_by_type['원인 확인 요청']").value(1));
        mvc.perform(quality(get(ALERTS)).param("type", "재발 검토 요청"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.items").isEmpty());
        mvc.perform(request(get(ALERTS), USER, Role.CS).param("type", "원인 확인 요청"))
                .andExpect(status().isForbidden());
    }

    @Test
    void 종료된_분석과_판정_결과만_분석별로_한번_생성한다() throws Exception {
        jdbcClient.sql("""
                INSERT INTO app.ai_analysis (analysis_id, rma_id, mode, analysis_state, created_at, completed_at)
                VALUES ('ana-a', 'RMA-A', 'B', 'SUCCEEDED', CURRENT_TIMESTAMP, '2025-12-20T03:00:00Z'),
                       ('ana-b', 'RMA-B', 'B', 'PARTIAL', CURRENT_TIMESTAMP, '2025-12-20T04:00:00Z'),
                       ('ana-c', 'RMA-A', 'B', 'FAILED', CURRENT_TIMESTAMP, '2025-12-20T05:00:00Z'),
                       ('ana-running', 'RMA-A', 'B', 'RUNNING', CURRENT_TIMESTAMP, NULL)
                """).update();
        jdbcClient.sql("""
                INSERT INTO app.cause_decision (rma_id, analysis_id, analysis_level, approval_status, decided_at)
                VALUES ('RMA-A', 'ana-a', 'L3', 'APPROVED', '2025-12-21T03:00:00Z'),
                       ('RMA-B', 'ana-b', 'L3', 'REJECTED', '2025-12-21T04:00:00Z'),
                       ('RMA-A', 'ana-running', 'L3', 'WAITING', NULL)
                """).update();
        sources.refresh();
        sources.refresh();

        mvc.perform(quality(get(ALERTS)).param("type", "원인 판정 결과"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.items[*].reason", containsInAnyOrder("원인 후보가 승인됨", "원인 후보가 반려됨")))
                .andExpect(jsonPath("$.content.unread_by_type['원인 판정 결과']").value(2));
        mvc.perform(quality(get(ALERTS)).param("type", "분석 결과"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.items[*].reason",
                        containsInAnyOrder("AI 분석이 완료됨", "AI 분석이 일부 완료됨", "AI 분석에 실패함")))
                .andExpect(jsonPath("$.content.unread_by_type['분석 결과']").value(3));
    }

    @Test
    void 원본을_반복_동기화해도_알림이_한번만_생성되고_필터와_커서를_지원한다() throws Exception {
        sources.refresh();
        mvc.perform(quality(get(ALERTS)).param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.items.length()").value(1))
                .andExpect(jsonPath("$.content.max_id").value(suspectedId))
                .andExpect(jsonPath("$.content.unread").value(2))
                .andExpect(jsonPath("$.content.items[0].rma_id").value("RMA-B"))
                .andExpect(jsonPath("$.content.items[0].recur_id").value("CA-02"))
                .andExpect(jsonPath("$.content.unread_by_type['고위험']").value(1))
                .andExpect(jsonPath("$.content.unread_by_type['재발 검토 요청']").value(0))
                .andExpect(jsonPath("$.content.unread_by_type['원인 확인 요청']").value(0));
        mvc.perform(quality(get(ALERTS)).param("after_id", Long.toString(criticalId)).param("type", "재발 의심"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.items.length()").value(1))
                .andExpect(jsonPath("$.content.items[0].id").value(suspectedId))
                .andExpect(jsonPath("$.content.items[0].created_at").value("2025-12-19T10:00:00+09:00"));
    }

    @Test
    void 읽음_즐겨찾기_숨김을_사용자별로_격리한다() throws Exception {
        mvc.perform(quality(post(ALERTS + "/" + criticalId + "/read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.read").value(true));
        mvc.perform(json(quality(post(ALERTS + "/" + criticalId + "/star")), "{\"starred\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.starred").value(true))
                .andExpect(jsonPath("$.content.read").value(true));
        mvc.perform(quality(get(ALERTS)).param("starred", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.items.length()").value(1))
                .andExpect(jsonPath("$.content.starred_count").value(1));
        mvc.perform(quality(delete(ALERTS + "/" + criticalId))).andExpect(status().isOk());
        mvc.perform(quality(post(ALERTS + "/" + criticalId + "/read")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ALERT_NOT_FOUND"));
        mvc.perform(request(get(ALERTS), OTHER_USER, Role.QUALITY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.unread").value(2))
                .andExpect(jsonPath("$.content.starred_count").value(0));
    }

    @Test
    void 일괄_처리는_유효한_알림만_반영하고_품질_권한을_확인한다() throws Exception {
        mvc.perform(json(quality(post(ALERTS + "/bulk-read")), "{\"ids\":[%d,%d,999999]}".formatted(criticalId, criticalId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.updated").value(1));
        mvc.perform(quality(post(ALERTS + "/read-all"))).andExpect(status().isOk());
        mvc.perform(quality(get(ALERTS))).andExpect(status().isOk()).andExpect(jsonPath("$.content.unread").value(0));
        mvc.perform(json(quality(post(ALERTS + "/bulk-delete")), "{\"ids\":[%d]}".formatted(suspectedId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.deleted").value(1));
        mvc.perform(quality(get(ALERTS))).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.items.length()").value(1))
                .andExpect(jsonPath("$.content.max_id").value(suspectedId));
        mvc.perform(get(ALERTS).contextPath("/api")).andExpect(status().isUnauthorized());
        mvc.perform(request(get(ALERTS), USER, Role.CS)).andExpect(status().isForbidden());
        mvc.perform(quality(get(ALERTS)).param("limit", "101")).andExpect(status().isBadRequest());
    }

    private void recurrenceResult(String id, String rmaId, String state, String status, String suggestion,
                                  String lot, String cause, boolean followup, String completedAt) {
        jdbcClient.sql("""
                INSERT INTO app.ai_analysis (analysis_id, rma_id, mode, analysis_state, created_at, completed_at, result_json)
                VALUES (:id, :rmaId, 'B', :state, CAST(:completedAt AS timestamptz), CAST(:completedAt AS timestamptz),
                        jsonb_build_object('recurrence_check', jsonb_build_object(
                            'status', CAST(:status AS text), 'suggestion', CAST(:suggestion AS text),
                            'checks', jsonb_build_object('lot_id', CAST(:lot AS text), 'cause_code', CAST(:cause AS text)),
                            'corrective_action', jsonb_build_object('corrective_action_id', 'CA-02', 'investigation_id', 'INV-01'),
                            'same_lot_followup', CAST(:followup AS boolean))))
                """).param("id", id).param("rmaId", rmaId).param("state", state).param("status", status)
                .param("suggestion", suggestion).param("lot", lot).param("cause", cause).param("followup", followup)
                .param("completedAt", completedAt).update();
    }

    private long id(String type) {
        return jdbcClient.sql("SELECT id FROM app.alert WHERE type = :type").param("type", type).query(Long.class).single();
    }

    private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private MockHttpServletRequestBuilder quality(MockHttpServletRequestBuilder request) {
        return request(request, USER, Role.QUALITY);
    }

    private MockHttpServletRequestBuilder request(MockHttpServletRequestBuilder request, long userId, Role role) {
        return request.contextPath("/api").header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt.createAccessToken(userId, role));
    }
}
