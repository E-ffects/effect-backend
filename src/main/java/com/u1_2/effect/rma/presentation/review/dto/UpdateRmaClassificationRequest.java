package com.u1_2.effect.rma.presentation.review.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 품질관리자가 고른 상세 불량 유형(소분류 코드)과 바꾸는 이유.
 */
public record UpdateRmaClassificationRequest(@NotBlank String minorCode, @NotBlank @Size(max = 500) String reason) {
}
