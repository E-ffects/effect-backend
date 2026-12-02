package com.u1_2.effect.recurrence.presentation.dto;

import com.u1_2.effect.recurrence.domain.RecurrenceDecision;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * @param decision 재발 여부. 한글 이름(재발 등)과 코드(RECURRENCE 등) 모두 받음
 * @param reason   AI 제안과 다르게 확정하거나 이미 확정한 값을 바꿀 때 필수인 사유. 그 밖에는 생략 가능
 */
public record DecideRecurrenceRequest(@NotNull RecurrenceDecision decision, @Size(max = 500) String reason) {
}
