package com.u1_2.effect.recurrence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.u1_2.effect.TestcontainersConfiguration;
import com.u1_2.effect.config.jwt.JwtProvider;
import com.u1_2.effect.user.domain.Role;
import java.util.List;
import java.util.Map;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 재발 여부 확정 조건과 pcb.recurrence_review 기록 규칙 (AI 명세 3-3 "QA 재발 판정의 기록") */
@SpringBootTest(properties = "app.clock.fixed=2025-12-31T09:00:00+09:00")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Transactional
@Sql({"/sql/meta-fixture.sql", "/sql/recurrence-decision-fixture.sql"})
class RecurrenceDecisionIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired JwtProvider jwtProvider;
    @Autowired JdbcClient jdbcClient;
    @Autowired JsonMapper jsonMapper;

    @Test
    void 재발_확정은_품목마다_재발_기록을_남기고_같은_요청을_다시_보내도_한_번만_남긴다() throws Exception {
        decide("RMA-REC", "RECURRENCE", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.decision").value("재발"));
        decide("RMA-REC", "RECURRENCE", null).andExpect(status().isOk());

        assertThat(reviews("RMA-REC")).extracting(r -> r.get("rma_item_id"))
                .containsExactly("ITEM-REC-1", "ITEM-REC-2");
        assertThat(reviews("RMA-REC")).allSatisfy(row -> {
            assertThat(row.get("corrective_action_id")).isEqualTo("CA-1");
            assertThat(row.get("verdict")).isEqualTo("RECURRENCE");
            assertThat(row.get("lot_produced_after_action")).isEqualTo(1L);
            assertThat(row.get("symptom_match")).isEqualTo(1L);
            assertThat(row.get("cause_match")).isEqualTo(1L);
            assertThat(row.get("reviewed_at")).isEqualTo("2025-12-31T09:00:00+09:00");
            assertThat((String) row.get("review_id")).startsWith("REV-");
        });
        assertThat(saved("RMA-REC")).containsEntry("ai_status", "RECURRENCE").containsEntry("reason", null);
    }

    @Test
    void 확산형_재발은_재발과_같은_값으로_기록한다() throws Exception {
        decide("RMA-REC", "확산형 재발", null).andExpect(status().isOk());

        assertThat(reviews("RMA-REC")).extracting(r -> r.get("verdict")).containsOnly("RECURRENCE");
    }

    @Test
    void AI_제안과_다르게_확정하면_사유가_필요하고_신규는_NOT_RECURRENCE로_기록한다() throws Exception {
        decide("RMA-REC", "NEW", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RECURRENCE_REASON_REQUIRED"));
        decide("RMA-REC", "NEW", "   ").andExpect(status().isBadRequest());
        assertThat(reviews("RMA-REC")).isEmpty();

        decide("RMA-REC", "NEW", " 대책 범위 밖 설비에서 생긴 다른 불량 ").andExpect(status().isOk())
                .andExpect(jsonPath("$.content.decision").value("신규"));

        assertThat(reviews("RMA-REC")).extracting(r -> r.get("verdict")).containsOnly("NOT_RECURRENCE");
        assertThat(saved("RMA-REC")).containsEntry("reason", "대책 범위 밖 설비에서 생긴 다른 불량");
    }

    @Test
    void 조치_전_생산품은_PRE_ACTION_PRODUCT로_기록한다() throws Exception {
        decide("RMA-PRE", "조치 전 생산품", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.decision").value("조치 전 생산품"));

        assertThat(reviews("RMA-PRE")).singleElement().satisfies(row -> {
            assertThat(row.get("verdict")).isEqualTo("PRE_ACTION_PRODUCT");
            assertThat(row.get("lot_produced_after_action")).isEqualTo(0L);
        });
    }

    @Test
    void 채택_원인이_대책_원인과_다르거나_대책이_없으면_판정만_저장하고_기록하지_않는다() throws Exception {
        decide("RMA-OTHER", "재발", null).andExpect(status().isOk());
        decide("RMA-NOACT", "신규", null).andExpect(status().isOk());

        assertThat(reviews("RMA-OTHER")).isEmpty();
        assertThat(reviews("RMA-NOACT")).isEmpty();
        assertThat(saved("RMA-OTHER")).containsEntry("decision", "RECURRENCE");
        assertThat(saved("RMA-NOACT")).containsEntry("ai_status", "NOT_APPLICABLE");
    }

    @Test
    void 원인_판정_전이거나_분석이_없으면_확정할_수_없다() throws Exception {
        decide("RMA-WAIT", "재발", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECURRENCE_NOT_DECIDABLE"));
        decide("RMA-NONE", "신규", "분석 없음").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECURRENCE_NOT_DECIDABLE"));

        assertThat(jdbcClient.sql("SELECT count(*) FROM app.rma_recurrence_decision").query(Long.class).single())
                .isZero();
    }

    private ResultActions decide(String rmaId, String decision, String reason) throws Exception {
        var body = jsonMapper.createObjectNode().put("decision", decision);
        if (reason != null) {
            body.put("reason", reason);
        }
        return mockMvc.perform(post("/api/rmas/{rmaId}/recurrence", rmaId).contextPath("/api")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtProvider.createAccessToken(1L, Role.QUALITY))
                .contentType(MediaType.APPLICATION_JSON).content(body.toString()));
    }

    private List<Map<String, Object>> reviews(String rmaId) {
        return jdbcClient.sql("""
                SELECT r.* FROM pcb.recurrence_review r JOIN pcb.rma_item i USING (rma_item_id)
                WHERE i.rma_id = :rmaId ORDER BY r.rma_item_id
                """).param("rmaId", rmaId).query().listOfRows();
    }

    private Map<String, Object> saved(String rmaId) {
        return jdbcClient.sql("SELECT decision, ai_status, reason FROM app.rma_recurrence_decision WHERE rma_id = :rmaId")
                .param("rmaId", rmaId).query().singleRow();
    }
}
