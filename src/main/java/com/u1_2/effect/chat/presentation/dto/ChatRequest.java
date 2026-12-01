package com.u1_2.effect.chat.presentation.dto;

import com.u1_2.effect.chat.domain.ChatScope;
import com.u1_2.effect.chat.domain.ChatScopeType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;

/** thread_id가 없으면 새 대화로 보고, 응답의 thread_id를 다음 질문에 보냄 */
public record ChatRequest(
        @NotBlank @Size(max = 1000) String message,
        @NotNull @Valid Scope scope,
        UUID threadId,
        /** 지금 보는 화면 경로(예: /rmas). GENERAL 질문이 화면 조작일 때 어디에 적용할지 정함 */
        @Size(max = 64) String page,
        /** 화면의 오늘 날짜. "지난달", "최근 2주" 같은 상대 기간을 계산하는 기준 */
        LocalDate today
) {
    public ChatRequest(String message, Scope scope, UUID threadId) {
        this(message, scope, threadId, null, null);
    }

    /** id는 RMA·PATTERN에서만 필수. GENERAL은 보내도 쓰지 않음 */
    public record Scope(@NotNull ChatScopeType type, @Size(max = 64) String id, LocalDate from, LocalDate to) {

        @AssertTrue
        public boolean isIdPresent() {
            return type == null || !type.requiresId() || (id != null && !id.isBlank());
        }

        public ChatScope toScope() {
            return ChatScope.of(type, id, from, to);
        }
    }
}
