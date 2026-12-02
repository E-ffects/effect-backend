package com.u1_2.effect.dashboard.domain;

import com.u1_2.effect.global.time.KoreaDateRange;
import com.u1_2.effect.investigation.domain.InvestigationClaimSql;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class QualityDashboardRepository {

    private final JdbcClient jdbcClient;

    public Totals findTotals(KoreaDateRange period) {
        // 접수와 원인 확정은 RMA 단위, 대책 효과는 완료 대책 단위로 각각 한 번만 셈
        return InvestigationClaimSql.comparison(jdbcClient, period, InvestigationClaimSql.SCOPED_CLAIMS + """
                , receipt_counts AS (
                    SELECT count(*) FILTER (WHERE is_current) AS received,
                           count(*) FILTER (WHERE NOT is_current) AS previous_received
                    FROM claims
                ), loss_totals AS (
                    SELECT coalesce(sum(amount_krw) FILTER (WHERE occurred_at::timestamptz >= :start), 0) AS loss,
                           coalesce(sum(amount_krw) FILTER (WHERE occurred_at::timestamptz < :start), 0) AS previous_loss
                    FROM pcb.loss_ledger
                    WHERE occurred_at::timestamptz >= :previousStart AND occurred_at::timestamptz < :end
                ), confirmed AS (
                    SELECT count(DISTINCT item.rma_id) AS confirmed
                    FROM current_items item
                    JOIN pcb.claim_cause link USING (rma_item_id)
                    JOIN pcb.cause_assessment ca USING (cause_assessment_id)
                    WHERE link.applicability IN ('APPLIES', 'APPLIES_PHOTO_ONLY')
                      AND link.decided_at::timestamptz < :end
                      AND ca.certainty_status = 'CONFIRMED' AND ca.approved_at::timestamptz < :end
                ), latest_action_reviews AS (
                    -- 재발 판정은 번복될 수 있어 (품목, 대책)별 가장 늦은 판정만 남김. AI 명세 3-3과 같은 기준
                    SELECT DISTINCT ON (r.rma_item_id, r.corrective_action_id)
                           r.rma_item_id, r.corrective_action_id, r.verdict, r.reviewed_at::timestamptz AS reviewed_at
                    FROM pcb.recurrence_review r
                    WHERE r.reviewed_at::timestamptz < :end
                    ORDER BY r.rma_item_id, r.corrective_action_id, r.reviewed_at::timestamptz DESC, r.review_id DESC
                ), actions AS (
                    SELECT count(*) AS completed_actions,
                           count(*) FILTER (WHERE check_result.result = 'EFFECTIVE'
                               AND NOT EXISTS (
                                   SELECT 1 FROM latest_action_reviews r
                                   WHERE r.corrective_action_id = a.corrective_action_id
                                     AND r.verdict = 'RECURRENCE'
                               )) AS effective_actions
                    FROM pcb.corrective_action a
                    LEFT JOIN LATERAL (
                        SELECT e.result FROM pcb.effectiveness_check e
                        WHERE e.corrective_action_id = a.corrective_action_id AND e.checked_at::timestamptz < :end
                        ORDER BY e.checked_at::timestamptz DESC, e.check_id DESC
                        LIMIT 1
                    ) check_result ON true
                    WHERE a.implemented_at::timestamptz >= :start AND a.implemented_at::timestamptz < :end
                ), current_shipments AS (
                    SELECT sl.shipment_lot_id, sl.board_qty
                    FROM pcb.shipment s
                    JOIN pcb.shipment_lot sl ON sl.shipment_id = s.shipment_id
                    WHERE s.shipped_at::timestamptz >= :start AND s.shipped_at::timestamptz < :end
                ), previous_shipments AS (
                    SELECT sl.shipment_lot_id, sl.board_qty
                    FROM pcb.shipment s
                    JOIN pcb.shipment_lot sl ON sl.shipment_id = s.shipment_id
                    WHERE s.shipped_at::timestamptz >= :previousStart AND s.shipped_at::timestamptz < :start
                ), ppm_totals AS (
                    SELECT (SELECT coalesce(sum(ri.verified_defect_qty), 0)
                            FROM pcb.rma_item ri
                            JOIN current_shipments cs ON cs.shipment_lot_id = ri.shipment_lot_id
                            WHERE ri.verified_defect_qty IS NOT NULL) AS ppm_defect_qty,
                           (SELECT coalesce(sum(board_qty), 0) FROM current_shipments) AS ppm_shipped_qty,
                           (SELECT coalesce(sum(ri.verified_defect_qty), 0)
                            FROM pcb.rma_item ri
                            JOIN previous_shipments ps ON ps.shipment_lot_id = ri.shipment_lot_id
                            WHERE ri.verified_defect_qty IS NOT NULL) AS prev_ppm_defect_qty,
                           (SELECT coalesce(sum(board_qty), 0) FROM previous_shipments) AS prev_ppm_shipped_qty
                ), observed_closed AS (
                    SELECT inv.investigation_id, inv.closed_at::timestamptz AS closed_at
                    FROM pcb.investigation inv
                    WHERE inv.closed_at IS NOT NULL
                      AND inv.closed_at::timestamptz + interval '6 months' <= :end
                ), six_month_recurrence AS (
                    SELECT count(*) AS observed_closed_count,
                           count(*) FILTER (WHERE EXISTS (
                               SELECT 1
                               FROM pcb.corrective_action ca
                               JOIN latest_action_reviews rr ON rr.corrective_action_id = ca.corrective_action_id
                               WHERE ca.investigation_id = oc.investigation_id
                                 AND rr.verdict = 'RECURRENCE'
                                 AND rr.reviewed_at >= oc.closed_at
                                 AND rr.reviewed_at <= oc.closed_at + interval '6 months'
                           ) OR EXISTS (
                               SELECT 1
                               FROM pcb.investigation reopened
                               WHERE reopened.reopened_from = oc.investigation_id
                                 AND reopened.opened_at::timestamptz >= oc.closed_at
                                 AND reopened.opened_at::timestamptz <= oc.closed_at + interval '6 months'
                           )) AS recurred_closed_count
                    FROM observed_closed oc
                )
                SELECT receipt_counts.*, loss_totals.*, confirmed.*, actions.*, ppm_totals.*, six_month_recurrence.*,
                       (SELECT count(DISTINCT r.rma_id) FROM reviews r
                        WHERE r.verdict = 'PENDING_CAUSE_REVIEW' AND NOT EXISTS (
                            SELECT 1 FROM app.rma_recurrence_decision d
                            WHERE d.rma_id = r.rma_id AND d.decided_at < :end
                        )) AS recurrence_suspected
                FROM receipt_counts
                CROSS JOIN loss_totals
                CROSS JOIN confirmed
                CROSS JOIN actions
                CROSS JOIN ppm_totals
                CROSS JOIN six_month_recurrence
                """, null).query(Totals.class).single();
    }

    public List<DefectCount> findDefects(KoreaDateRange period) {
        // 목록의 defectType 필터와 같은 대분류를 쓰며 분류 전 접수는 집계에서 제외함
        return InvestigationClaimSql.comparison(jdbcClient, period, InvestigationClaimSql.SCOPED_CLAIMS + InvestigationClaimSql.CLASSIFIED_CLAIMS + """
                SELECT defect_type, count(*) AS count
                FROM classified_claims
                WHERE defect_type IS NOT NULL
                GROUP BY defect_type
                ORDER BY count DESC, defect_type
                LIMIT 5
                """, null).query(DefectCount.class).list();
    }

    public record Totals(
            long received, long previousReceived, long loss, long previousLoss, long confirmed,
            long completedActions, long effectiveActions,
            long ppmDefectQty, long ppmShippedQty, long prevPpmDefectQty, long prevPpmShippedQty,
            long observedClosedCount, long recurredClosedCount,
            long recurrenceSuspected
    ) {
    }

    public record DefectCount(String defectType, long count) {
    }
}
