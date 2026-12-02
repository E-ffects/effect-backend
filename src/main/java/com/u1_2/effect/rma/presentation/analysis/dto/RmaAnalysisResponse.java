package com.u1_2.effect.rma.presentation.analysis.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.OffsetDateTime;
import tools.jackson.databind.JsonNode;

public record RmaAnalysisResponse(
        String rmaId, String analysisId, String analysisState, OffsetDateTime asOf, String mode,
        JsonNode progress, JsonNode result,
        @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode trace,
        JsonNode warnings, JsonNode error, OffsetDateTime updatedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) String langsmithRunId,
        // 품질 화면 전용. 분석에 쓴 LLM·에이전트(prompt)·규칙·재정렬 모델 버전. 버전 기록 전 분석이면 생략
        @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode modelVersions,
        @JsonInclude(JsonInclude.Include.NON_NULL) CauseDecision causeDecision
) {
    public record CauseDecision(String approvalStatus, @JsonInclude(JsonInclude.Include.NON_NULL) String adoptedCauseCode) {
    }
}
