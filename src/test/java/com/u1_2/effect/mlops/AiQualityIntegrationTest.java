package com.u1_2.effect.mlops;

import static org.assertj.core.api.Assertions.assertThat;

import com.u1_2.effect.TestcontainersConfiguration;
import com.u1_2.effect.mlops.domain.AiQualityRepository;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Transactional
@Sql("/sql/mlops-quality-fixture.sql")
class AiQualityIntegrationTest {

    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-03T01:00:00+09:00");

    @Autowired AiQualityRepository repository;
    @Autowired JdbcClient jdbcClient;

    @Test
    void 운영_판정은_판정일에_원인과_재발_일치를_센다() {
        recompute();

        assertThat(metrics("2026-12-02", "DECISION")).containsExactlyInAnyOrderEntriesOf(Map.of(
                "cause_top1", "1/2",          // RMA-1 일치, RMA-2는 2순위 채택
                "cause_top3", "2/2",
                "cause_top1_direct", "0/1",   // 그대로 승인한 RMA-1은 빼고 QA가 바꾼 RMA-2만
                "cause_top3_direct", "1/1",
                "recurrence_match", "1/2",    // 보류(RMA-3)는 분모에서 빠짐
                "recurrence_pending", "1/3"));
    }

    @Test
    void 운영_판정이_없는_반품은_pcb_과거_확정과_비교한다() {
        recompute();

        // RMA-1은 운영 판정이 있어 과거 비교에서 빠지고, RMA-3(C5가 2순위)과 RMA-5 재발만 남음
        assertThat(metrics("2026-12-01", "HISTORY")).containsExactlyInAnyOrderEntriesOf(Map.of(
                "cause_top1", "0/1",
                "cause_top3", "1/1",
                "recurrence_match", "1/1",
                "recurrence_pending", "0/1"));
    }

    @Test
    void 실패율은_완료된_분석_전체를_분모로_센다() {
        recompute();

        assertThat(metrics("2026-12-01", "ALL")).containsExactlyInAnyOrderEntriesOf(Map.of(
                "analysis_partial", "1/5",
                "analysis_failed", "1/5",
                "analysis_lost", "1/5",
                "masking_unavailable", "1/5"));
    }

    @Test
    void 다시_계산해도_결과가_같다() {
        int first = recompute();
        int second = recompute();

        assertThat(second).isEqualTo(first);
        assertThat(jdbcClient.sql("SELECT count(*) FROM app.ai_quality_daily").query(Long.class).single())
                .isEqualTo(first);
        assertThat(jdbcClient.sql("SELECT DISTINCT cause_ranker FROM app.ai_quality_daily").query(String.class).list())
                .containsExactly("cause-lr-v6");
    }

    private int recompute() {
        assertThat(repository.tryLock()).isTrue();
        return repository.recompute(NOW);
    }

    private Map<String, String> metrics(String day, String source) {
        return jdbcClient.sql("""
                        SELECT metric, hits || '/' || total AS ratio FROM app.ai_quality_daily
                        WHERE day = CAST(:day AS date) AND source = :source
                        """)
                .param("day", day).param("source", source)
                .query((rs, i) -> Map.entry(rs.getString("metric"), rs.getString("ratio")))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}
