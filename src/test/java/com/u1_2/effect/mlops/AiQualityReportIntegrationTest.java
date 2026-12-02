package com.u1_2.effect.mlops;

import static org.assertj.core.api.Assertions.assertThat;

import com.u1_2.effect.TestcontainersConfiguration;
import com.u1_2.effect.mlops.application.AiQualityReportService;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Transactional
class AiQualityReportIntegrationTest {

    private static final LocalDate MONDAY = LocalDate.parse("2026-11-30");

    @Autowired AiQualityReportService service;
    @Autowired JdbcClient jdbc;
    @Autowired JsonMapper jsonMapper;

    @BeforeEach
    void seed() {
        jdbc.sql("""
                INSERT INTO app.ai_quality_daily (day, source, cause_ranker, metric, hits, total, computed_at) VALUES
                ('2026-11-30', 'DECISION', 'cause-lr-v6', 'cause_top1', 8, 10, now()),
                ('2026-12-02', 'DECISION', 'cause-lr-v6', 'cause_top1', 9, 10, now()),
                ('2026-12-02', 'DECISION', 'cause-lr-v6', 'cause_top1_direct', 3, 5, now()),
                ('2026-12-01', 'HISTORY', 'cause-lr-v5', 'cause_top1', 45, 50, now()),
                ('2026-12-01', 'ALL', 'cause-lr-v6', 'analysis_failed', 1, 40, now()),
                -- 다음 주(12/7)는 이번 주 합계에 넣지 않고, 지난주(11/23)는 추이에만 나옴
                ('2026-12-07', 'DECISION', 'cause-lr-v6', 'cause_top1', 0, 10, now()),
                ('2026-11-23', 'DECISION', 'cause-lr-v6', 'cause_top1', 7, 10, now())
                """).update();
    }

    @Test
    void 이번_주_합계와_모델별_수치를_summary에_담는다() {
        var report = service.build(MONDAY, OffsetDateTime.parse("2026-12-07T07:00:00+09:00"));

        var summary = jsonMapper.readTree(report.summaryJson());
        assertThat(summary.path("task").asString()).isEqualTo("quality_report");
        assertThat(summary.path("verdict").asString()).isEqualTo("OK");
        assertThat(summary.path("data_until").asString()).isEqualTo("2026-12-07");
        var metrics = summary.path("metrics");
        assertThat(metrics.path("decision").path("cause_top1").path("hits").asLong()).isEqualTo(17);
        assertThat(metrics.path("decision").path("cause_top1").path("total").asLong()).isEqualTo(20);
        assertThat(metrics.path("decision").path("cause_top1").path("rate").asDouble()).isEqualTo(0.85);
        assertThat(metrics.path("history").path("cause_top1").path("rate").asDouble()).isEqualTo(0.9);
        assertThat(metrics.path("by_model").path("cause-lr-v5").path("history").path("cause_top1").path("total").asLong())
                .isEqualTo(50);
        assertThat(metrics.path("baseline_cause_top1").asDouble()).isEqualTo(0.922);
    }

    @Test
    void 리포트는_기준선_대비와_최근_4주_추이를_보여준다() {
        var md = service.build(MONDAY, OffsetDateTime.parse("2026-12-07T07:00:00+09:00")).markdown();

        assertThat(md).contains("2026-11-30 ~ 2026-12-06")
                .contains("| DECISION | cause_top1 | 85.0% | 17/20 | -7.2%p |")
                .contains("| DECISION | cause_top1_direct | 60.0% | 3/5 | -32.2%p |")
                .contains("| ALL | analysis_failed | 2.5% | 1/40 |  |")
                .contains("| 2026-11-23 | DECISION | 70.0% | 7/10 |")
                .contains("| 2026-11-30 | DECISION | 85.0% | 17/20 |")
                .doesNotContain("2026-12-07 | DECISION");
    }
}
