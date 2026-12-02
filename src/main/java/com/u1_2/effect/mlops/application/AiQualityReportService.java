package com.u1_2.effect.mlops.application;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 일별 집계({@code app.ai_quality_daily})로 주간 AI 운영 품질 리포트를 만듦 (MLOps B3).
 *
 * <p>업무 화면에는 넣지 않고 S3 리포트·Grafana·LangSmith로 봄. 알림은 기준선이 쌓인 뒤 붙이므로 지금 verdict는 항상
 * {@code OK}이고, 기준선과의 차이만 적음. summary.json은 effect-ai docs/mlops.md 1장의 공통 필드를 따름.
 */
@Service
@RequiredArgsConstructor
public class AiQualityReportService {

    private static final int TREND_WEEKS = 4;
    private static final List<String> METRIC_ORDER = List.of(
            "cause_top1", "cause_top1_direct", "cause_top3", "cause_top3_direct", "recurrence_match",
            "recurrence_pending", "analysis_partial", "analysis_failed", "analysis_lost", "masking_unavailable");

    private final JdbcClient jdbcClient;
    private final JsonMapper jsonMapper;
    @Value("${app.mlops.quality.baseline-cause-top1:0.922}")
    private double baselineCauseTop1;

    /** @param monday 리포트할 주의 월요일(서울). 월~일 7일을 셈 */
    public Report build(LocalDate monday, OffsetDateTime startedAt) {
        LocalDate end = monday.plusDays(7);
        List<Row> week = totals(monday, end);
        List<ModelRow> byModel = jdbcClient.sql("""
                        SELECT source, cause_ranker, metric, sum(hits) AS hits, sum(total) AS total
                        FROM app.ai_quality_daily
                        WHERE day >= :from AND day < :to AND metric IN ('cause_top1', 'cause_top3')
                        GROUP BY source, cause_ranker, metric ORDER BY source, cause_ranker, metric
                        """).param("from", monday).param("to", end).query(ModelRow.class).list();
        List<TrendRow> trend = jdbcClient.sql("""
                        SELECT (day - ((day - :monday) % 7 + 7) % 7) AS week, source, sum(hits) AS hits, sum(total) AS total
                        FROM app.ai_quality_daily
                        WHERE day >= :from AND day < :to AND metric = 'cause_top1'
                        GROUP BY 1, source ORDER BY 1, source
                        """).param("monday", monday).param("from", monday.minusWeeks(TREND_WEEKS - 1))
                .param("to", end).query(TrendRow.class).list();

        ObjectNode summary = summary(monday, end, startedAt, week, byModel);
        return new Report(jsonMapper.writeValueAsString(summary), markdown(monday, end, week, byModel, trend));
    }

    private List<Row> totals(LocalDate from, LocalDate to) {
        return jdbcClient.sql("""
                SELECT source, metric, sum(hits) AS hits, sum(total) AS total FROM app.ai_quality_daily
                WHERE day >= :from AND day < :to GROUP BY source, metric
                """).param("from", from).param("to", to).query(Row.class).list().stream()
                .sorted((a, b) -> a.source().equals(b.source())
                        ? Integer.compare(order(a.metric()), order(b.metric())) : a.source().compareTo(b.source()))
                .toList();
    }

    private ObjectNode summary(LocalDate monday, LocalDate end, OffsetDateTime startedAt, List<Row> week,
                               List<ModelRow> byModel) {
        ObjectNode root = jsonMapper.createObjectNode().put("task", "quality_report")
                .put("started_at", startedAt.toString()).put("finished_at", OffsetDateTime.now().toString())
                .put("week_start", monday.toString()).put("data_until", end.toString())
                .put("code_version", System.getenv().getOrDefault("GIT_SHA", ""))
                .put("verdict", "OK").put("exit_code", 0);
        ObjectNode metrics = root.putObject("metrics");
        metrics.put("baseline_cause_top1", baselineCauseTop1);
        for (Row row : week) {
            metrics.withObject(row.source().toLowerCase(Locale.ROOT)).putObject(row.metric())
                    .put("hits", row.hits()).put("total", row.total()).put("rate", rate(row.hits(), row.total()));
        }
        for (ModelRow row : byModel) {
            metrics.withObject("by_model").withObject(row.causeRanker()).withObject(row.source().toLowerCase(Locale.ROOT))
                    .putObject(row.metric()).put("hits", row.hits()).put("total", row.total())
                    .put("rate", rate(row.hits(), row.total()));
        }
        root.putArray("artifacts").add("report.md").add("summary.json");
        return root;
    }

    private String markdown(LocalDate monday, LocalDate end, List<Row> week, List<ModelRow> byModel,
                            List<TrendRow> trend) {
        var md = new StringBuilder();
        md.append("# AI 운영 품질 주간 리포트 (").append(monday).append(" ~ ").append(end.minusDays(1)).append(")\n\n");
        md.append("- 기준선: 오프라인 평가 원인 1순위 ").append(percent(baselineCauseTop1)).append('\n');
        md.append("- 출처: DECISION = 운영 QA 판정, HISTORY = 운영 판정이 없는 반품의 pcb 과거 확정, ALL = 분석 실패율\n");
        md.append("- `_direct` = 화면이 미리 고른 AI 1순위를 QA가 바꾼 판정만. 그대로 승인한 건까지 세면 실제보다 높게 나옴\n");
        md.append("- 알림 없음. 기준선이 몇 주 쌓이면 하락 기준을 정해 메신저 연동을 붙임\n\n");

        md.append("## 이번 주\n\n| 출처 | 지표 | 비율 | 건수 | 기준선 대비 |\n|---|---|---:|---:|---:|\n");
        if (week.isEmpty()) {
            md.append("| - | 데이터 없음 | | | |\n");
        }
        for (Row row : week) {
            String diff = row.metric().startsWith("cause_top1") && row.total() > 0
                    ? String.format(Locale.ROOT, "%+.1f%%p", (rate(row.hits(), row.total()) - baselineCauseTop1) * 100)
                    : "";
            md.append(String.format(Locale.ROOT, "| %s | %s | %s | %d/%d | %s |%n", row.source(), row.metric(),
                    percent(rate(row.hits(), row.total())), row.hits(), row.total(), diff));
        }

        md.append("\n## 원인 모델 버전별\n\n| 출처 | 원인 모델 | 지표 | 비율 | 건수 |\n|---|---|---|---:|---:|\n");
        for (ModelRow row : byModel) {
            md.append(String.format(Locale.ROOT, "| %s | %s | %s | %s | %d/%d |%n", row.source(), row.causeRanker(),
                    row.metric(), percent(rate(row.hits(), row.total())), row.hits(), row.total()));
        }

        md.append("\n## 최근 ").append(TREND_WEEKS).append("주 원인 1순위\n\n| 주 시작 | 출처 | 비율 | 건수 |\n|---|---|---:|---:|\n");
        for (TrendRow row : trend) {
            md.append(String.format(Locale.ROOT, "| %s | %s | %s | %d/%d |%n", row.week(), row.source(),
                    percent(rate(row.hits(), row.total())), row.hits(), row.total()));
        }
        md.append("\n건수가 적은 주는 비율이 크게 흔들린다. 분모를 함께 본다.\n");
        return md.toString();
    }

    private static int order(String metric) {
        int i = METRIC_ORDER.indexOf(metric);
        return i < 0 ? METRIC_ORDER.size() : i;
    }

    private static double rate(long hits, long total) {
        return total == 0 ? 0 : Math.round(hits * 10000.0 / total) / 10000.0;
    }

    private static String percent(double value) {
        return String.format(Locale.ROOT, "%.1f%%", value * 100);
    }

    public record Report(String summaryJson, String markdown) {
    }

    record Row(String source, String metric, long hits, long total) {
    }

    record ModelRow(String source, String causeRanker, String metric, long hits, long total) {
    }

    record TrendRow(LocalDate week, String source, long hits, long total) {
    }
}
