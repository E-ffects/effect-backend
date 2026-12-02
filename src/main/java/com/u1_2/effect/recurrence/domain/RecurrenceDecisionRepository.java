package com.u1_2.effect.recurrence.domain;

import java.time.OffsetDateTime;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class RecurrenceDecisionRepository {

    private final JdbcClient jdbcClient;

    /**
     * 한 RMA에 다른 판정이 동시에 와도 최초 확정만 저장함.
     *
     * @return 이번 요청으로 새로 저장했으면 true, 이미 확정돼 있어 아무것도 바꾸지 않았으면 false
     */
    public boolean insert(NewDecision row) {
        return jdbcClient.sql("""
                INSERT INTO app.rma_recurrence_decision
                    (rma_id, decision, decided_by, decided_by_name, decided_at, ai_status, reason)
                VALUES (:rmaId, :decision, :userId, :name, :decidedAt, :aiStatus, :reason)
                ON CONFLICT (rma_id) DO NOTHING
                """).param("rmaId", row.rmaId()).param("decision", row.decision().name())
                .param("userId", row.userId()).param("name", row.name()).param("decidedAt", row.decidedAt())
                .param("aiStatus", row.aiStatus()).param("reason", row.reason()).update() == 1;
    }

    public Optional<Decision> find(String rmaId) {
        return jdbcClient.sql("""
                SELECT decision, decided_by_name, decided_at FROM app.rma_recurrence_decision WHERE rma_id = :rmaId
                """).param("rmaId", rmaId).query((row, index) -> new Decision(
                        RecurrenceDecision.valueOf(row.getString("decision")), row.getString("decided_by_name"),
                        row.getObject("decided_at", OffsetDateTime.class))).optional();
    }

    public record Decision(RecurrenceDecision decision, String decidedBy, OffsetDateTime decidedAt) {
    }

    /** 새로 저장할 확정. aiStatus·reason은 비어 있을 수 있음 */
    public record NewDecision(String rmaId, RecurrenceDecision decision, long userId, String name,
                              OffsetDateTime decidedAt, String aiStatus, String reason) {
    }
}
