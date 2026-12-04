package com.u1_2.effect.rma.presentation.review.dto;

import com.u1_2.effect.rma.presentation.analysis.dto.RmaAnalysisRegistrationResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 현재 소분류, 접수 때 분류, 재분류 이력. 재분류 직후에는 새로 등록한 재분석을 함께 돌려줌.
 */
public record RmaClassificationResponse(
        String rmaId, String primaryLabel, String intakeLabel, List<History> history,
        @JsonInclude(JsonInclude.Include.NON_NULL) RmaAnalysisRegistrationResponse analysis
) {
    public record History(String previousCode, String previousName, String minorCode, String minorName,
                          String majorName, String reason, String decidedBy, OffsetDateTime decidedAt) {
    }
}
