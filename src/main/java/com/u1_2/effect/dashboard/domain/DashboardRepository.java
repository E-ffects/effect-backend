package com.u1_2.effect.dashboard.domain;

import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class DashboardRepository {

    private final JdbcClient jdbcClient;

    public Kpis findKpis(OffsetDateTime periodStart, OffsetDateTime periodEnd, OffsetDateTime asOf) {
        // 품목이나 처리 실행이 여럿이어도 종료일은 마지막 실행 시각, 건수는 접수당 한 건임
        return jdbcClient.sql("""
                WITH closed_claims AS (
                    SELECT c.rma_id, max(a.executed_at::timestamptz) AS closed_at
                    FROM pcb.rma_claim c
                    JOIN pcb.rma_item i ON i.rma_id = c.rma_id
                    JOIN pcb.service_action a ON a.rma_item_id = i.rma_item_id
                    WHERE c.cs_status = 'CLOSED' AND a.executed_at IS NOT NULL
                    GROUP BY c.rma_id
                ), due_claims AS (
                    SELECT c.rma_id, c.opened_at::timestamptz AS opened_at
                    FROM pcb.rma_claim c
                    WHERE c.opened_at::timestamptz >= :periodStart
                      AND c.opened_at::timestamptz < :periodEnd
                      AND c.opened_at::timestamptz + interval '24 hours' <= :asOf
                ), first_replies AS (
                    SELECT m.rma_id, min(m.sent_at::timestamptz) AS first_sent_at
                    FROM pcb.communication m
                    WHERE m.rma_id IS NOT NULL
                      AND m.audience = 'customer'
                      AND m.sent_at IS NOT NULL
                    GROUP BY m.rma_id
                ), reply_sla AS (
                    SELECT count(*) AS reply_sla_den,
                           count(*) FILTER (
                               WHERE fr.first_sent_at IS NOT NULL
                                 AND fr.first_sent_at <= dc.opened_at + interval '24 hours'
                           ) AS reply_sla_num
                    FROM due_claims dc
                    LEFT JOIN first_replies fr ON fr.rma_id = dc.rma_id
                ), action_execution AS (
                    SELECT count(DISTINCT c.rma_id) AS action_exec_den,
                           count(DISTINCT c.rma_id) FILTER (WHERE a.executed_at IS NOT NULL) AS action_exec_num
                    FROM pcb.rma_claim c
                    JOIN pcb.rma_item i ON i.rma_id = c.rma_id
                    JOIN pcb.service_action a ON a.rma_item_id = i.rma_item_id
                    WHERE c.opened_at::timestamptz >= :periodStart
                      AND c.opened_at::timestamptz < :periodEnd
                      AND a.decided_at IS NOT NULL
                )
                SELECT count(*) FILTER (WHERE c.opened_at::timestamptz >= :periodStart
                                            AND c.opened_at::timestamptz < :periodEnd) AS received_count,
                       count(*) FILTER (WHERE c.cs_status <> 'CLOSED') AS pending_count,
                       (SELECT count(*) FROM closed_claims
                        WHERE closed_at >= :periodStart AND closed_at < :periodEnd) AS closed_count,
                       (SELECT coalesce(sum(amount_krw), 0) FROM pcb.loss_ledger
                        WHERE occurred_at::timestamptz >= :periodStart
                          AND occurred_at::timestamptz < :periodEnd) AS estimated_loss_krw,
                       (SELECT reply_sla_num FROM reply_sla) AS reply_sla_num,
                       (SELECT reply_sla_den FROM reply_sla) AS reply_sla_den,
                       (SELECT action_exec_num FROM action_execution) AS action_exec_num,
                       (SELECT action_exec_den FROM action_execution) AS action_exec_den
                FROM pcb.rma_claim c
                """).param("periodStart", periodStart).param("periodEnd", periodEnd).param("asOf", asOf)
                .query(Kpis.class).single();
    }

    public record Kpis(
            long receivedCount, long pendingCount, long closedCount, long estimatedLossKrw,
            long replySlaNum, long replySlaDen, long actionExecNum, long actionExecDen
    ) {
    }
}
