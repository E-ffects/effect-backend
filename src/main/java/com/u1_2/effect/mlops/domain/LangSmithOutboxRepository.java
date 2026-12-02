package com.u1_2.effect.mlops.domain;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code app.langsmith_outbox} 읽기·쓰기와 피드백 계산에 필요한 분석 정보 조회 */
@Repository
@RequiredArgsConstructor
public class LangSmithOutboxRepository {

    private final JdbcClient jdbcClient;

    public Optional<AnalysisRun> findRun(String analysisId) {
        return jdbcClient.sql("""
                SELECT analysis_id, rma_id, langsmith_run_id AS run_id, mode, as_of, result_json::text AS result,
                       model_versions_json::text AS model_versions
                FROM app.ai_analysis WHERE analysis_id = :analysisId
                """).param("analysisId", analysisId).query(AnalysisRun.class).optional();
    }

    /** 같은 실행·종류·키가 있으면 내용을 바꾸고 다시 보낼 대상으로 되돌림 */
    public void enqueue(String runId, Kind kind, String itemKey, String payload, OffsetDateTime now) {
        jdbcClient.sql("""
                INSERT INTO app.langsmith_outbox (run_id, kind, item_key, payload, status, attempts, next_attempt_at,
                                                  created_at, updated_at)
                VALUES (:runId, :kind, :itemKey, CAST(:payload AS jsonb), 'PENDING', 0, :now, :now, :now)
                ON CONFLICT (run_id, kind, item_key) DO UPDATE SET payload = EXCLUDED.payload, status = 'PENDING',
                    attempts = 0, next_attempt_at = EXCLUDED.next_attempt_at, last_error = NULL,
                    updated_at = EXCLUDED.updated_at
                """).param("runId", runId).param("kind", kind.name()).param("itemKey", itemKey)
                .param("payload", payload).param("now", now).update();
    }

    /** 보낼 때가 된 행을 선점함. 여러 서버가 같은 행을 집지 않게 다음 시도 시각을 선점 만료 시각으로 미룸 */
    public List<Item> claimDue(int limit, int leaseSeconds) {
        return jdbcClient.sql("""
                UPDATE app.langsmith_outbox o SET next_attempt_at = clock_timestamp() + :lease * INTERVAL '1 second'
                WHERE o.id IN (SELECT id FROM app.langsmith_outbox
                               WHERE status = 'PENDING' AND next_attempt_at <= CURRENT_TIMESTAMP
                               ORDER BY next_attempt_at, id LIMIT :limit FOR UPDATE SKIP LOCKED)
                RETURNING o.id, o.run_id, o.kind, o.item_key, o.payload::text AS payload, o.attempts,
                          o.next_attempt_at AS claimed_until
                """).param("lease", leaseSeconds).param("limit", limit).query(Item.class).list();
    }

    /** 선점한 뒤 판정이 다시 저장돼 내용이 바뀌었으면 이전 내용의 결과로 덮어쓰지 않음 */
    public void finish(Item item, String status, int attempts, OffsetDateTime nextAttemptAt, String error) {
        jdbcClient.sql("""
                UPDATE app.langsmith_outbox SET status = :status, attempts = :attempts, next_attempt_at = :next,
                    last_error = :error, updated_at = CURRENT_TIMESTAMP
                WHERE id = :id AND status = 'PENDING' AND next_attempt_at = :claimedUntil
                """).param("id", item.id()).param("status", status).param("attempts", attempts)
                .param("next", nextAttemptAt).param("error", error).param("claimedUntil", item.claimedUntil())
                .update();
    }

    public enum Kind { FEEDBACK, EXAMPLE }

    public record AnalysisRun(String analysisId, String rmaId, String runId, String mode, OffsetDateTime asOf,
                              String result, String modelVersions) {
    }

    public record Item(long id, String runId, String kind, String itemKey, String payload, int attempts,
                       OffsetDateTime claimedUntil) {
    }
}
