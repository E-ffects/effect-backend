package com.u1_2.effect.recurrence.domain;

import tools.jackson.databind.JsonNode;

/**
 * 저장된 AI 분석 결과의 {@code result.recurrence_check} 중 재발 확정과 기록에 필요한 값만 읽은 것.
 *
 * <p>AI 응답 필드 이름이 바뀌면 이 클래스만 고치면 됨.
 *
 * @param status              AI 재발 검토 상태 (RECURRENCE, PRE_ACTION_PRODUCT, PENDING_CAUSE_REVIEW, NOT_APPLICABLE)
 * @param correctiveActionId  AI가 비교한 과거 대책. 대책을 못 찾았으면 null
 * @param producedAfterAction Lot이 대책 시행 뒤에 생산됐는지 ({@code checks.produced_after_action})
 * @param symptomConfirmed    접수 증상이 확인됐는지 ({@code checks.symptom_confirmed})
 */
public record AiRecurrenceCheck(String status, String correctiveActionId, boolean producedAfterAction,
                                boolean symptomConfirmed) {

    /** 분석 결과(result 객체)에 recurrence_check가 없으면 null을 돌려줌 */
    public static AiRecurrenceCheck from(JsonNode result) {
        JsonNode check = result == null ? null : result.path("recurrence_check");
        if (check == null || !check.isObject()) {
            return null;
        }
        JsonNode checks = check.path("checks");
        return new AiRecurrenceCheck(
                text(check.path("status")),
                text(check.path("corrective_action").path("corrective_action_id")),
                checks.path("produced_after_action").asBoolean(false),
                checks.path("symptom_confirmed").asBoolean(false));
    }

    public boolean hasCorrectiveAction() {
        return correctiveActionId != null;
    }

    private static String text(JsonNode node) {
        String value = node.isString() ? node.asString().strip() : "";
        return value.isEmpty() ? null : value;
    }
}
