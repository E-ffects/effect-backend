package com.u1_2.effect.recurrence.domain;

import java.time.OffsetDateTime;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 재발 여부 확정 저장소. {@code app.rma_recurrence_decision}은 RMA별 현재 값 1행,
 * {@code app.rma_recurrence_decision_history}는 확정·변경할 때마다 1행씩 쌓는 이력.
 * 호출하는 쪽이 접수 잠금({@code RmaClaimRepository.requireForUpdate}) 안에서 부르는 것을 전제로 함.
 */
@Repository
@RequiredArgsConstructor
public class RecurrenceDecisionRepository {

    private final JdbcClient jdbcClient;

    /**
     * 최초 확정. 잠금 밖에서 동시에 와도 한 건만 저장되게 충돌은 무시함.
     *
     * @return 이번 요청으로 새로 저장했으면 true
     */
    public boolean insert(NewDecision row) {
        boolean inserted = jdbcClient.sql("""
                INSERT INTO app.rma_recurrence_decision
                    (rma_id, decision, decided_by, decided_by_name, decided_at, ai_status, reason)
                VALUES (:rmaId, :decision, :userId, :name, :decidedAt, :aiStatus, :reason)
                ON CONFLICT (rma_id) DO NOTHING
                """).param("rmaId", row.rmaId()).param("decision", row.decision().name())
                .param("userId", row.userId()).param("name", row.name()).param("decidedAt", row.decidedAt())
                .param("aiStatus", row.aiStatus()).param("reason", row.reason()).update() == 1;
        if (inserted) {
            insertHistory(row, null);
        }
        return inserted;
    }

    /** 확정한 값을 다른 값으로 바꿈. 현재 값은 덮어쓰고 바뀐 과정은 이력에 남김 */
    public void change(NewDecision row, RecurrenceDecision previous) {
        jdbcClient.sql("""
                UPDATE app.rma_recurrence_decision
                SET decision = :decision, decided_by = :userId, decided_by_name = :name, decided_at = :decidedAt,
                    ai_status = :aiStatus, reason = :reason
                WHERE rma_id = :rmaId
                """).param("rmaId", row.rmaId()).param("decision", row.decision().name())
                .param("userId", row.userId()).param("name", row.name()).param("decidedAt", row.decidedAt())
                .param("aiStatus", row.aiStatus()).param("reason", row.reason()).update();
        insertHistory(row, previous);
    }

    public Optional<Decision> find(String rmaId) {
        return jdbcClient.sql("""
                SELECT decision, decided_by_name, decided_at FROM app.rma_recurrence_decision WHERE rma_id = :rmaId
                """).param("rmaId", rmaId).query((row, index) -> new Decision(
                        RecurrenceDecision.valueOf(row.getString("decision")), row.getString("decided_by_name"),
                        row.getObject("decided_at", OffsetDateTime.class))).optional();
    }

    private void insertHistory(NewDecision row, RecurrenceDecision previous) {
        jdbcClient.sql("""
                INSERT INTO app.rma_recurrence_decision_history
                    (rma_id, decision, previous_decision, ai_status, reason, decided_by, decided_by_name, decided_at)
                VALUES (:rmaId, :decision, :previous, :aiStatus, :reason, :userId, :name, :decidedAt)
                """).param("rmaId", row.rmaId()).param("decision", row.decision().name())
                .param("previous", previous == null ? null : previous.name()).param("aiStatus", row.aiStatus())
                .param("reason", row.reason()).param("userId", row.userId()).param("name", row.name())
                .param("decidedAt", row.decidedAt()).update();
    }

    public record Decision(RecurrenceDecision decision, String decidedBy, OffsetDateTime decidedAt) {
    }

    /** 저장할 확정·변경. aiStatus·reason은 비어 있을 수 있음 */
    public record NewDecision(String rmaId, RecurrenceDecision decision, long userId, String name,
                              OffsetDateTime decidedAt, String aiStatus, String reason) {
    }
}
