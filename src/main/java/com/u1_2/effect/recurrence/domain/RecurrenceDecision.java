package com.u1_2.effect.recurrence.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.u1_2.effect.global.exception.ApiException;
import com.u1_2.effect.global.exception.CommonErrorCode;

/**
 * 품질 담당자가 확정하는 재발 여부.
 *
 * <p>값마다 세 가지 이름을 함께 둠. 판정을 추가할 때는 여기 한 줄만 늘리면 저장·기록·비교가 같이 맞춰짐.
 * <ul>
 *   <li>{@code label}: 화면과 API 응답에 보이는 한글 이름</li>
 *   <li>{@code reviewVerdict}: {@code pcb.recurrence_review.verdict}에 남기는 값 (AI 명세 3-3 "QA 재발 판정의 기록")</li>
 *   <li>{@code aiStatus}: 같은 결론을 뜻하는 AI {@code recurrence_check.status}. AI 제안과 다르게 확정했는지 비교할 때 씀</li>
 * </ul>
 */
public enum RecurrenceDecision {

    RECURRENCE("재발", "RECURRENCE", "RECURRENCE"),
    // 범위 밖 여부는 대책 범위와 Lot 이력으로 다시 계산할 수 있어 기록은 재발과 같은 값으로 남김
    SPREAD_RECURRENCE("확산형 재발", "RECURRENCE", "RECURRENCE"),
    PRE_ACTION_PRODUCT("조치 전 생산품", "PRE_ACTION_PRODUCT", "PRE_ACTION_PRODUCT"),
    NEW("신규", "NOT_RECURRENCE", "NOT_APPLICABLE");

    private final String label;
    private final String reviewVerdict;
    private final String aiStatus;

    RecurrenceDecision(String label, String reviewVerdict, String aiStatus) {
        this.label = label;
        this.reviewVerdict = reviewVerdict;
        this.aiStatus = aiStatus;
    }

    @JsonValue
    public String label() {
        return label;
    }

    public String reviewVerdict() {
        return reviewVerdict;
    }

    /** AI 재발 검토 상태와 같은 결론이면 true. AI 상태가 없으면 비교할 제안이 없으므로 false */
    public boolean agreesWith(String aiRecurrenceStatus) {
        return aiStatus.equals(aiRecurrenceStatus);
    }

    // 화면의 한글 선택값과 저장에 쓰는 고정 코드가 같은 판정을 가리킴
    @JsonCreator
    public static RecurrenceDecision fromWire(String value) {
        for (var decision : values()) {
            if (decision.label.equals(value) || decision.name().equals(value)) {
                return decision;
            }
        }
        throw new ApiException(CommonErrorCode.INVALID_INPUT);
    }
}
