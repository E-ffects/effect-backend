package com.u1_2.effect.patternreport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.u1_2.effect.TestcontainersConfiguration;
import com.u1_2.effect.config.jwt.JwtProvider;
import com.u1_2.effect.pattern.domain.PatternRepository.Selection;
import com.u1_2.effect.patternreport.domain.PatternReportSourceRepository;
import com.u1_2.effect.user.domain.Role;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "app.clock.fixed=2025-12-31T11:00:00+09:00")
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@DirtiesContext
@Sql(scripts = {"/sql/quality-dashboard-fixture.sql", "/sql/pattern-fixture.sql", "/sql/pattern-report-fixture.sql"},
        executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS)
class PatternReportIntegrationTest {

    private static final String CREATE = "/api/patterns/INV-A/reports";
    private static final String REPORTS = "/api/pattern-reports";
    private static final String SCOPE = """
            {"from":"2025-12-02","to":"2025-12-31"}
            """;

    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    @Autowired JdbcClient jdbc;
    @Autowired JsonMapper json;
    @Autowired PatternReportSourceRepository sources;

    @Test
    void 보고서_대책_상태는_기간_끝까지_기록된_효과_검증으로_정한다() {
        // ACT-A: 12-03 시행, 12-10 효과있음, 01-01 효과없음. 저장된 최종 판정(EFFECTIVE)은 쓰지 않음
        assertThat(actionStatus("2025-12-05T00:00:00+09:00")).isEqualTo("MONITORING");
        assertThat(actionStatus("2025-12-11T00:00:00+09:00")).isEqualTo("EFFECTIVE");
        assertThat(actionStatus("2026-01-02T00:00:00+09:00")).isEqualTo("NOT_EFFECTIVE");
    }

    private String actionStatus(String end) {
        var selection = new Selection(OffsetDateTime.parse("2025-12-01T00:00:00+09:00"), OffsetDateTime.parse(end),
                null, "INV-A");
        return sources.actions(selection).getFirst().verificationStatus();
    }

    @Test
    void 패턴_보고서는_중복_없이_저장하고_부서마다_다른_근거를_보여준다() throws Exception {
        String first = mvc.perform(authorized(post(CREATE), Role.QUALITY).contentType(MediaType.APPLICATION_JSON)
                        .content(SCOPE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.header.pattern_id").value("INV-A"))
                .andExpect(jsonPath("$.content.report.totals.claims").value(2))
                .andExpect(jsonPath("$.content.report.narrative.conclusion")
                        .value("조사에서 발생 원인으로 ‘접합 이상’ 항목을 확인했다. 조사에서 검출 누락 원인으로 ‘검사 누락’ 항목을 확인했다."))
                .andExpect(jsonPath("$.content.report.totals.lots").value(2))
                .andExpect(jsonPath("$.content.report.totals.claimed_quantity").value(36))
                .andExpect(jsonPath("$.content.report.totals.unresolved_claims").value(1))
                .andExpect(jsonPath("$.content.report.totals.investigation_loss_krw").value(1000))
                .andExpect(jsonPath("$.content.report.monthly[0].claims").value(2))
                .andExpect(jsonPath("$.content.report.process_flow[0].defect_occurrence").value(true))
                .andExpect(jsonPath("$.content.report.process_flow[1].detection_escape").value(true))
                .andExpect(jsonPath("$.content.report.evidence_cases.length()").value(2))
                .andExpect(jsonPath("$.content.report.evidence_cases[0].rma_id").value("RMA-A"))
                .andExpect(jsonPath("$.content.report.evidence_cases[0].selection_reason").value("CONFIRMED_TEST"))
                .andExpect(jsonPath("$.content.report.findings[0].summary").value("노즐 막힘 확인"))
                .andExpect(jsonPath("$.content.report.actions[0].checks.length()").value(1))
                .andReturn().getResponse().getContentAsString();
        long id = json.readTree(first).at("/content/header/report_id").asLong();
        jdbc.sql("UPDATE pcb.investigation SET title='수정된 조사명' WHERE investigation_id='INV-A'").update();

        mvc.perform(authorized(post(CREATE), Role.QUALITY).contentType(MediaType.APPLICATION_JSON).content(SCOPE))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.header.report_id").value(id))
                .andExpect(jsonPath("$.content.header.title").value("납땜 불량 조사"));
        mvc.perform(authorized(get(REPORTS), Role.QUALITY).param("pattern_id", "INV-A").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.total").value(1))
                .andExpect(jsonPath("$.content.items[0].report_id").value(id));
        mvc.perform(authorized(get(REPORTS), Role.QUALITY).param("pattern_id", "INV-OTHER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.items").isEmpty());
        mvc.perform(authorized(get(REPORTS + "/" + id), Role.QUALITY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.header.title").value("납땜 불량 조사"));

        String previewPath = REPORTS + "/" + id + "/delivery-preview";
        mvc.perform(authorized(post(previewPath), Role.QUALITY).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"department":"PROCESS_ENGINEERING","request_note":"압력을 확인해 주세요.",
                                 "reply_due_date":"2026-01-02"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.department.recommended").value(true))
                .andExpect(jsonPath("$.content.request_note").value("압력을 확인해 주세요."))
                .andExpect(jsonPath("$.content.reply_due_date").value("2026-01-02"))
                .andExpect(jsonPath("$.content.actions.length()").value(1))
                .andExpect(jsonPath("$.content.evidence_cases[0].items[0].observations.length()").value(1))
                .andExpect(jsonPath("$.content.evidence_cases[0].items[0].measurements").isEmpty());

        mvc.perform(authorized(post(previewPath), Role.QUALITY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"department\":\"QUALITY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.assessments[0].kind").value("DETECTION_ESCAPE"))
                .andExpect(jsonPath("$.content.actions").isEmpty())
                .andExpect(jsonPath("$.content.evidence_cases[0].items[0].measurements.length()").value(1))
                .andExpect(jsonPath("$.content.evidence_cases[0].items[0].observations").isEmpty());
        mvc.perform(authorized(post(previewPath), Role.QUALITY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"department\":\"PURCHASING\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.materials[0].supplier").value("공급사 A"));
        assertThat(jdbc.sql("SELECT count(*) FROM app.pattern_report").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void 이력은_오늘_이후에_만든_보고서를_빼고_최신순으로_보여준다() throws Exception {
        // 앱 시계는 2025-12-31 11:00(서울). 오늘 밤 보고서까지는 보이고 내일 0시 이후 보고서는 숨김
        jdbc.sql("""
                INSERT INTO app.pattern_report
                    (pattern_id, scope_from, scope_to, title, generated_by, generated_at, content)
                VALUES ('INV-CUTOFF', '2025-01-01', '2025-01-31', 'future', 1, '2026-12-31T10:00:00+09:00', '{}'),
                       ('INV-CUTOFF', '2025-02-01', '2025-02-28', 'past', 1, '2025-12-30T09:00:00+09:00', '{}'),
                       ('INV-CUTOFF', '2025-03-01', '2025-03-31', 'tonight', 1, '2025-12-31T23:59:00+09:00', '{}'),
                       ('INV-CUTOFF', '2025-04-01', '2025-04-30', 'tomorrow', 1, '2026-01-01T00:00:00+09:00', '{}'),
                       ('INV-CUTOFF', '2025-05-01', '2025-05-31', 'this-morning', 1, '2025-12-31T08:00:00+09:00', '{}')
                """).update();
        try {
            mvc.perform(authorized(get(REPORTS), Role.QUALITY).param("pattern_id", "INV-CUTOFF"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content.total").value(3))
                    .andExpect(jsonPath("$.content.items.length()").value(3))
                    .andExpect(jsonPath("$.content.items[0].title").value("tonight"))
                    .andExpect(jsonPath("$.content.items[1].title").value("this-morning"))
                    .andExpect(jsonPath("$.content.items[2].title").value("past"));
            mvc.perform(authorized(get(REPORTS), Role.QUALITY).param("size", "100"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content.items[?(@.title == 'future')]").isEmpty())
                    .andExpect(jsonPath("$.content.items[?(@.title == 'tomorrow')]").isEmpty());
        } finally {
            jdbc.sql("DELETE FROM app.pattern_report WHERE pattern_id = 'INV-CUTOFF'").update();
        }
    }

    @Test
    void 품질_권한과_조회_범위를_확인한다() throws Exception {
        mvc.perform(get(REPORTS).contextPath("/api")).andExpect(status().isUnauthorized());
        mvc.perform(authorized(get(REPORTS), Role.CS)).andExpect(status().isForbidden());
        mvc.perform(authorized(get(REPORTS + "/99999"), Role.QUALITY))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PATTERN_REPORT_NOT_FOUND"));
        mvc.perform(authorized(post("/api/patterns/INV-EMPTY/reports"), Role.QUALITY)
                        .contentType(MediaType.APPLICATION_JSON).content(SCOPE))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PATTERN_REPORT_NO_CASES"));
        mvc.perform(authorized(post(CREATE), Role.QUALITY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"from\":\"2025-12-31\",\"to\":\"2025-12-01\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request, Role role) {
        return request.contextPath("/api").header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt.createAccessToken(1L, role));
    }
}
