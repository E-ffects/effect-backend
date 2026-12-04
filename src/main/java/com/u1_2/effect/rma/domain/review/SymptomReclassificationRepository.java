package com.u1_2.effect.rma.domain.review;

import com.u1_2.effect.rma.domain.RmaHistoryOrder;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 품질관리자의 소분류 재분류. pcb.symptom_assessment의 primary_label·reclassified_at을 바꾸고 접수 라벨은 intake_label에 둠.
 * AI는 분석 기준 시각(as_of)까지 재분류된 행의 primary_label로 분석함. 이전 코드·사유·담당자는 app 이력에 남김.
 */
@Repository
@RequiredArgsConstructor
public class SymptomReclassificationRepository {

    /** 분류를 못 한 상태를 나타내는 값이라 재분류 대상 소분류로 고를 수 없음 */
    private static final List<String> NOT_A_SYMPTOM = List.of("UNCLASSIFIED", "INSUFFICIENT_INFO");

    private final JdbcClient jdbcClient;

    public Optional<Current> findCurrent(String rmaId) {
        // 품목이 여러 개여도 목록·상세와 같은 최신 분류 한 건을 기준으로 함
        return jdbcClient.sql("""
                SELECT i.rma_item_id, symptom.assessment_id, symptom.primary_label, symptom.intake_label
                FROM pcb.rma_item i
                LEFT JOIN LATERAL (
                    SELECT * FROM pcb.symptom_assessment symptom WHERE symptom.rma_item_id = i.rma_item_id
                    ORDER BY %s LIMIT 1
                ) symptom ON TRUE
                WHERE i.rma_id = :rmaId
                ORDER BY symptom.created_at DESC NULLS LAST, i.rma_item_id
                LIMIT 1
                """.formatted(RmaHistoryOrder.SYMPTOM)).param("rmaId", rmaId).query(Current.class).optional();
    }

    public boolean isSelectable(String minorCode) {
        return !NOT_A_SYMPTOM.contains(minorCode) && jdbcClient.sql(
                        "SELECT EXISTS (SELECT 1 FROM pcb.symptom_definition WHERE minor_code = :code)")
                .param("code", minorCode).query(Boolean.class).single();
    }

    public void reclassify(String rmaId, String minorCode, String decidedBy, String pcbTime) {
        // AI는 품목당 분류 행 하나를 읽으므로 행을 늘리지 않고 바꿈. 접수 라벨은 intake_label에 남김
        // 확정 상태로 바꿔 접수 재처리가 자동 분류로 지우지 않게 함
        jdbcClient.sql("""
                UPDATE pcb.symptom_assessment s
                SET intake_label = COALESCE(s.intake_label, s.primary_label), primary_label = d.minor_code,
                    label_version = d.label_version, confirmed_by = :decidedBy, status = 'CONFIRMED',
                    reclassified_at = :pcbTime
                FROM pcb.rma_item i, pcb.symptom_definition d
                WHERE i.rma_item_id = s.rma_item_id AND i.rma_id = :rmaId AND d.minor_code = :minorCode
                """).param("rmaId", rmaId).param("minorCode", minorCode).param("decidedBy", decidedBy)
                .param("pcbTime", pcbTime).update();
    }

    public void insertHistory(String rmaId, String assessmentId, String previousCode, String newCode, String reason,
                              long userId, OffsetDateTime decidedAt) {
        jdbcClient.sql("""
                INSERT INTO app.symptom_reclassification (rma_id, assessment_id, previous_code, new_code, reason,
                    decided_by_user_id, decided_at)
                VALUES (:rmaId, :assessmentId, :previousCode, :newCode, :reason, :userId, :decidedAt)
                """).param("rmaId", rmaId).param("assessmentId", assessmentId).param("previousCode", previousCode)
                .param("newCode", newCode).param("reason", reason).param("userId", userId)
                .param("decidedAt", decidedAt).update();
    }

    public List<History> findHistory(String rmaId) {
        return jdbcClient.sql("""
                SELECT h.previous_code, prev.minor_name AS previous_name, h.new_code, d.minor_name AS new_name,
                       d.major_name AS new_major_name, h.reason, u.name AS decided_by, h.decided_at
                FROM app.symptom_reclassification h
                LEFT JOIN pcb.symptom_definition prev ON prev.minor_code = h.previous_code
                LEFT JOIN pcb.symptom_definition d ON d.minor_code = h.new_code
                LEFT JOIN users u ON u.id = h.decided_by_user_id
                WHERE h.rma_id = :rmaId
                ORDER BY h.decided_at, h.id
                """).param("rmaId", rmaId).query(History.class).list();
    }

    public record Current(String rmaItemId, String assessmentId, String primaryLabel, String intakeLabel) {
    }

    public record History(String previousCode, String previousName, String newCode, String newName,
                          String newMajorName, String reason, String decidedBy, OffsetDateTime decidedAt) {
    }
}
