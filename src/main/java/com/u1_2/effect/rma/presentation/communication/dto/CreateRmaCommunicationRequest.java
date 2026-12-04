package com.u1_2.effect.rma.presentation.communication.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * stage는 회신 단계. 보내지 않으면 비워 두고 화면이 예전처럼 기록 순서로 단계를 추정함.
 */
public record CreateRmaCommunicationRequest(@NotBlank String messageText, @NotNull Source source, String analysisId,
                                            Stage stage) {

    public enum Source {
        AI_DRAFT, AI_DRAFT_EDITED, MANUAL
    }

    public enum Stage {
        FIRST_REPLY, REQUERY, FOLLOW_UP
    }
}
