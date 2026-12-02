package com.u1_2.effect.mlops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.u1_2.effect.TestcontainersConfiguration;
import com.u1_2.effect.mlops.application.LangSmithClient;
import com.u1_2.effect.mlops.application.LangSmithClient.LangSmithException;
import com.u1_2.effect.mlops.application.LangSmithFeedbackRecorder;
import com.u1_2.effect.mlops.application.LangSmithSenderJob;
import com.u1_2.effect.mlops.domain.LangSmithOutboxRepository;
import com.u1_2.effect.recurrence.domain.RecurrenceDecision;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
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
class LangSmithFeedbackIntegrationTest {

    private static final OffsetDateTime DECIDED = OffsetDateTime.parse("2026-12-02T11:00:00+09:00");

    @Autowired LangSmithFeedbackRecorder recorder;
    @Autowired LangSmithOutboxRepository repository;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void seed() {
        jdbc.sql("""
                INSERT INTO app.ai_analysis (analysis_id, rma_id, mode, analysis_state, as_of, result_json,
                                             model_versions_json, langsmith_run_id, created_at, completed_at)
                VALUES ('AN-1', 'RMA-1', 'B', 'SUCCEEDED', '2026-12-01T09:00:00+09:00',
                        '{"cause_candidates":[{"cause_code":"C1"},{"cause_code":"C2"},{"cause_code":"C3"},{"cause_code":"C4"}]}',
                        '{"cause_ranker":"cause-lr-v6"}', 'run-1', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
                       ('AN-2', 'RMA-2', 'B', 'SUCCEEDED', NULL, '{"cause_candidates":[{"cause_code":"C1"}]}',
                        NULL, NULL, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """).update();
    }

    @Test
    void 원인_판정은_피드백_세_개와_틀린_사례_예제를_남긴다() {
        recorder.recordCause("AN-1", "C2", false, DECIDED);

        assertThat(scores()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "FEEDBACK:cause_top1_match", 0, "FEEDBACK:cause_top3_match", 1, "FEEDBACK:qa_kept_default", 0,
                "EXAMPLE:effect-rma-cause-misses", -1));
        var example = jsonMapper.readTree(jdbc.sql("""
                SELECT payload::text FROM app.langsmith_outbox WHERE kind = 'EXAMPLE'
                """).query(String.class).single());
        assertThat(example.path("inputs").path("rma_id").asString()).isEqualTo("RMA-1");
        assertThat(example.path("inputs").has("raw_text")).isFalse();
        assertThat(example.path("outputs").path("cause_code").asString()).isEqualTo("C2");
        assertThat(example.path("metadata").path("ai_top3").toString()).isEqualTo("[\"C1\",\"C2\",\"C3\"]");
        assertThat(jdbc.sql("SELECT payload ->> 'comment' FROM app.langsmith_outbox WHERE item_key = 'cause_top1_match'")
                .query(String.class).single()).isEqualTo("adopted=C2 ai_top3=C1,C2,C3");
    }

    @Test
    void 판정을_고치면_같은_피드백을_다시_보낼_대상으로_바꾼다() {
        recorder.recordCause("AN-1", "C2", null, DECIDED);
        jdbc.sql("UPDATE app.langsmith_outbox SET status = 'SENT'").update();

        recorder.recordCause("AN-1", "C1", null, DECIDED.plusHours(1));

        // 화면이 kept_default를 보내지 않으면 그 키는 없음. 예제는 처음 틀렸을 때 것이 남음
        assertThat(scores()).containsEntry("FEEDBACK:cause_top1_match", 1).doesNotContainKey("FEEDBACK:qa_kept_default");
        assertThat(jdbc.sql("SELECT count(*) FROM app.langsmith_outbox WHERE status = 'PENDING' AND kind = 'FEEDBACK'")
                .query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void 재발_판정은_AI_용어로_바꿔_비교한다() {
        recorder.recordRecurrence("AN-1", RecurrenceDecision.SPREAD_RECURRENCE, "RECURRENCE", DECIDED);

        assertThat(scores()).containsExactlyEntriesOf(Map.of("FEEDBACK:recurrence_match", 1));
    }

    @Test
    void 추적_ID가_없는_분석은_아무것도_남기지_않는다() {
        recorder.recordCause("AN-2", "C9", false, DECIDED);

        assertThat(scores()).isEmpty();
    }

    @Test
    void 보내면_SENT로_바꾸고_피드백_ID는_uuid5로_만든다() {
        recorder.recordCause("AN-1", "C1", true, DECIDED);
        LangSmithClient client = configuredClient();

        new LangSmithSenderJob(repository, client, jsonMapper).sendDue();

        // python: uuid.uuid5(uuid.NAMESPACE_URL, "run-1:cause_top1_match")
        verify(client).upsertFeedback(UUID.fromString("70777958-ab4f-587e-b7f0-9f44460740eb"), "run-1",
                "cause_top1_match", 1, "adopted=C1 ai_top3=C1,C2,C3");
        verify(client, never()).addExample(anyString(), any(), any(), any(), any());
        assertThat(statuses()).containsOnlyKeys("SENT").containsEntry("SENT", 3L);
    }

    @Test
    void 일시_오류는_다시_보내고_고칠_수_없는_오류는_실패로_끝낸다() {
        recorder.recordCause("AN-1", "C1", null, DECIDED);
        LangSmithClient client = configuredClient();
        doThrow(new LangSmithException("LangSmith 503", true))
                .when(client).upsertFeedback(any(), anyString(), eq("cause_top1_match"), anyInt(), anyString());
        doThrow(new LangSmithException("LangSmith 400", false))
                .when(client).upsertFeedback(any(), anyString(), eq("cause_top3_match"), anyInt(), anyString());

        new LangSmithSenderJob(repository, client, jsonMapper).sendDue();

        assertThat(jdbc.sql("""
                SELECT item_key || ':' || status || ':' || attempts || ':' || (next_attempt_at > CURRENT_TIMESTAMP)::text
                FROM app.langsmith_outbox WHERE status <> 'FAILED'
                """).query(String.class).list()).containsExactly("cause_top1_match:PENDING:1:true");
        assertThat(jdbc.sql("SELECT last_error FROM app.langsmith_outbox WHERE status = 'FAILED'")
                .query(String.class).single()).isEqualTo("LangSmith 400");
    }

    @Test
    void API_키가_없으면_보내지_않고_기다린다() {
        recorder.recordCause("AN-1", "C1", null, DECIDED);
        LangSmithClient client = mock(LangSmithClient.class);

        new LangSmithSenderJob(repository, client, jsonMapper).sendDue();

        verify(client, never()).upsertFeedback(any(), anyString(), anyString(), anyInt(), anyString());
        assertThat(statuses()).containsOnlyKeys("PENDING");
    }

    private LangSmithClient configuredClient() {
        LangSmithClient client = mock(LangSmithClient.class);
        when(client.configured()).thenReturn(true);
        return client;
    }

    /** 종류:키 → score (예제는 -1) */
    private Map<String, Integer> scores() {
        return jdbc.sql("""
                        SELECT kind || ':' || item_key AS k, COALESCE((payload ->> 'score')::int, -1) AS score
                        FROM app.langsmith_outbox
                        """)
                .query((rs, i) -> Map.entry(rs.getString("k"), rs.getInt("score")))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private Map<String, Long> statuses() {
        return jdbc.sql("SELECT status, count(*) AS n FROM app.langsmith_outbox GROUP BY status")
                .query((rs, i) -> Map.entry(rs.getString("status"), rs.getLong("n")))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}
