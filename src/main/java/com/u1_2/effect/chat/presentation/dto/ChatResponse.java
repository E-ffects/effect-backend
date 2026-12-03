package com.u1_2.effect.chat.presentation.dto;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record ChatResponse(
        UUID threadId, String status, String answer, List<Evidence> evidence, List<Suggestion> suggestions,
        OffsetDateTime createdAt, List<Action> actions
) {
    public ChatResponse(UUID threadId, String status, String answer, List<Evidence> evidence,
                        List<Suggestion> suggestions, OffsetDateTime createdAt) {
        this(threadId, status, answer, evidence, suggestions, createdAt, List.of());
    }

    /** 화면을 움직이는 지시. 화면은 허용된 경로·쿼리인지 한 번 더 확인한 뒤 적용함 (auto가 false면 버튼으로 제안) */
    public record Action(String type, String path, java.util.Map<String, String> query, String summary, Boolean auto) {
        public Action(String type, String path, java.util.Map<String, String> query, String summary) {
            this(type, path, query, summary, Boolean.TRUE);
        }
    }

    /** rma_id가 있으면 화면이 그 RMA를 열 수 있음 */
    public record Evidence(String type, String rmaId, String label) {
    }

    public record Suggestion(String task, String label) {
    }
}
