package com.u1_2.effect.recurrence.domain;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * {@code pcb.recurrence_review} 쓰기. 대책별 재발 건수·재발률·효과율과 AI의 '동일 Lot 후속 반품'이 이 장부를 읽음.
 *
 * <p>판정이 바뀌어도 덮어쓰지 않고 새 행을 추가함. 읽는 쪽은 (품목, 대책)마다 가장 최근 행을 씀.
 */
@Repository
@RequiredArgsConstructor
public class RecurrenceReviewRepository {

    private final JdbcClient jdbcClient;

    public Optional<String> findActionCauseCode(String correctiveActionId) {
        return jdbcClient.sql("SELECT cause_code FROM pcb.corrective_action WHERE corrective_action_id = :id")
                .param("id", correctiveActionId).query(String.class).optional();
    }

    public List<String> findItemIds(String rmaId) {
        return jdbcClient.sql("SELECT rma_item_id FROM pcb.rma_item WHERE rma_id = :rmaId ORDER BY rma_item_id")
                .param("rmaId", rmaId).query(String.class).list();
    }

    /** 같은 (품목, 대책)에 남은 가장 늦은 판정 시각. 번복 기록이 항상 그 뒤에 오게 할 때 씀 */
    public Optional<OffsetDateTime> findLatestReviewedAt(String rmaItemId, String correctiveActionId) {
        return jdbcClient.sql("""
                SELECT reviewed_at::timestamptz FROM pcb.recurrence_review
                WHERE rma_item_id = :itemId AND corrective_action_id = :actionId
                ORDER BY reviewed_at::timestamptz DESC LIMIT 1
                """).param("itemId", rmaItemId).param("actionId", correctiveActionId)
                .query(OffsetDateTime.class).optional();
    }

    public void insert(Review review) {
        // pcb 원천 데이터와 같은 형식: 플래그는 0·1, 시각은 +09:00 문자열
        jdbcClient.sql("""
                INSERT INTO pcb.recurrence_review (review_id, rma_item_id, corrective_action_id,
                    lot_produced_after_action, symptom_match, cause_match, verdict, reviewed_at)
                VALUES (:reviewId, :rmaItemId, :correctiveActionId,
                    :lotProducedAfterAction, :symptomMatch, :causeMatch, :verdict, :reviewedAt)
                """)
                .param("reviewId", "REV-" + UUID.randomUUID())
                .param("rmaItemId", review.rmaItemId())
                .param("correctiveActionId", review.correctiveActionId())
                .param("lotProducedAfterAction", flag(review.lotProducedAfterAction()))
                .param("symptomMatch", flag(review.symptomMatch()))
                .param("causeMatch", flag(review.causeMatch()))
                .param("verdict", review.verdict())
                .param("reviewedAt", review.reviewedAt())
                .update();
    }

    private static int flag(boolean value) {
        return value ? 1 : 0;
    }

    /** reviewedAt은 {@code KoreaTime.formatPcbTime}으로 만든 +09:00 문자열 */
    public record Review(String rmaItemId, String correctiveActionId, boolean lotProducedAfterAction,
                         boolean symptomMatch, boolean causeMatch, String verdict, String reviewedAt) {
    }
}
