package com.u1_2.effect.recurrence.application;

import com.u1_2.effect.global.time.KoreaTime;
import com.u1_2.effect.recurrence.domain.AiRecurrenceCheck;
import com.u1_2.effect.recurrence.domain.RecurrenceDecision;
import com.u1_2.effect.recurrence.domain.RecurrenceReviewRepository;
import com.u1_2.effect.recurrence.domain.RecurrenceReviewRepository.Review;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * QA가 확정한 재발 여부를 {@code pcb.recurrence_review}에 남김. 규칙은 AI 명세 3-3 "QA 재발 판정의 기록"(2026-12-02 합의).
 *
 * <ul>
 *   <li>AI가 비교할 대책을 못 찾았으면 기록하지 않음 (대책 ID가 필수인 장부라서)</li>
 *   <li>QA가 채택한 원인이 그 대책의 원인과 다르면 AI가 고른 대책이 맞지 않으므로 기록하지 않음</li>
 *   <li>품목마다 한 행. 덮어쓰지 않고 항상 추가함. 판정을 바꾸면 새 값으로 다시 추가함</li>
 * </ul>
 * 호출하는 쪽의 트랜잭션 안에서 실행되어 판정 저장과 함께 커밋·롤백됨.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RecurrenceReviewRecorder {

    private final RecurrenceReviewRepository reviews;

    /**
     * @param adoptedCauseCode QA가 원인 판정에서 채택한 원인 코드
     * @return 추가한 행 수. 기록 조건에 맞지 않으면 0
     */
    public int record(String rmaId, RecurrenceDecision decision, AiRecurrenceCheck check, String adoptedCauseCode,
                      OffsetDateTime decidedAt) {
        if (check == null || !check.hasCorrectiveAction()) {
            return 0;
        }
        String actionCause = reviews.findActionCauseCode(check.correctiveActionId()).orElse(null);
        if (adoptedCauseCode == null || !Objects.equals(adoptedCauseCode, actionCause)) {
            log.info("채택 원인과 대책 원인이 달라 재발 기록을 건너뜁니다. rmaId={}, adopted={}, action={}, actionCause={}",
                    rmaId, adoptedCauseCode, check.correctiveActionId(), actionCause);
            return 0;
        }

        var itemIds = reviews.findItemIds(rmaId);
        for (String itemId : itemIds) {
            String reviewedAt = KoreaTime.formatPcbTime(laterThanPrevious(itemId, check.correctiveActionId(), decidedAt));
            // cause_match는 위에서 채택 원인 = 대책 원인을 확인했으므로 항상 일치
            reviews.insert(new Review(itemId, check.correctiveActionId(), check.producedAfterAction(),
                    check.symptomConfirmed(), true, decision.reviewVerdict(), reviewedAt));
        }
        return itemIds.size();
    }

    /**
     * 읽는 쪽은 (품목, 대책)별 reviewed_at이 가장 늦은 행을 최신 판정으로 봄. 시각은 초 단위로 저장되므로
     * 같은 초 안에 판정을 바꾸면 앞뒤가 섞일 수 있어, 이전 행보다 항상 1초 이상 늦게 남김
     */
    private OffsetDateTime laterThanPrevious(String itemId, String actionId, OffsetDateTime decidedAt) {
        OffsetDateTime candidate = decidedAt.truncatedTo(ChronoUnit.SECONDS);
        return reviews.findLatestReviewedAt(itemId, actionId)
                .filter(previous -> !candidate.isAfter(previous))
                .map(previous -> previous.plusSeconds(1))
                .orElse(candidate);
    }
}
