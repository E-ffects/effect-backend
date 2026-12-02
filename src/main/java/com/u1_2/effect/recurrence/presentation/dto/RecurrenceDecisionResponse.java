package com.u1_2.effect.recurrence.presentation.dto;

import com.u1_2.effect.recurrence.domain.RecurrenceDecision;
import java.time.OffsetDateTime;

/**
 * @param reason 저장된 확정의 사유. AI 제안과 같은 결론으로 처음 확정했으면 null
 */
public record RecurrenceDecisionResponse(String rmaId, RecurrenceDecision decision, String decidedBy,
                                         OffsetDateTime decidedAt, String reason) {
}
