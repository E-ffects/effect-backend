package com.u1_2.effect.rma.presentation.review.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * @param keptDefault 화면이 미리 채택으로 골라 둔 AI 1순위를 바꾸지 않고 판정했는지. 보내지 않으면 알 수 없음(null).
 *                    운영 품질 지표에서 그대로 승인한 건과 QA가 직접 고른 건을 나눌 때 씀(MLOps)
 */
public record DecideRmaCauseRequest(
        @NotBlank String analysisId, @NotNull Outcome decision,
        @NotNull List<@NotNull @Valid Candidate> candidates, String comment, Boolean keptDefault
) {
    public enum Outcome {
        APPROVED, REJECTED, CONFIRMED
    }

    public enum CandidateStatus {
        ADOPTED, REJECTED
    }

    public record Candidate(@NotBlank String causeCode, @NotNull CandidateStatus status) {
    }
}
