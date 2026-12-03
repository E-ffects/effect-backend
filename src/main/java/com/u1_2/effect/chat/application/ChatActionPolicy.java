package com.u1_2.effect.chat.application;

import com.u1_2.effect.chat.presentation.dto.ChatResponse.Action;
import com.u1_2.effect.config.ai.AiClient.ChatAction;
import com.u1_2.effect.user.domain.Role;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * AI가 보낸 화면 조작 중 이 사용자가 쓸 수 있는 것만 화면에 내려보냄.
 * AI도 역할을 보고 만들지만 여기서 한 번 더 막음: 경로와 쿼리 키는 아래 표에 있는 것만, CS에는 품질 전용 화면·키를 주지 않음.
 */
final class ChatActionPolicy {

    private static final String NAVIGATE = "navigate";
    private static final Set<String> QUALITY_ONLY_KEYS = Set.of("severity", "recurrence");
    private static final Pattern RMA_CASE_PATH = Pattern.compile("^/rmas/RMA-\\d{4,6}/case$");

    /** 경로 → 그 화면이 URL에서 읽는 키. 화면 코드(frontend views)와 같은 목록 */
    private static final Map<String, Set<String>> PATHS = Map.of(
            "/quality/dashboard", Set.of("from", "to"),
            "/cs/dashboard", Set.of("from", "to"),
            "/cs/intake", Set.of(),
            "/quality/approvals", Set.of(),
            "/rmas", Set.of("q", "product", "defectType", "classification", "status", "severity", "recurrence",
                    "from", "to", "overDays"),
            "/quality/patterns", Set.of("from", "to", "product"),
            "/quality/recurrence", Set.of("tab"),
            "/quality/reports", Set.of("mode"));

    private ChatActionPolicy() {
    }

    static List<Action> allowed(List<ChatAction> actions, Role role) {
        if (actions == null) {
            return List.of();
        }
        return actions.stream().filter(Objects::nonNull)
                .filter(a -> NAVIGATE.equals(a.type()) && a.path() != null
                        && (PATHS.containsKey(a.path()) || RMA_CASE_PATH.matcher(a.path()).matches()))
                .filter(a -> role == Role.QUALITY ? !a.path().startsWith("/cs/")
                        : !a.path().startsWith("/quality/"))
                .map(a -> new Action(NAVIGATE, a.path(), query(a, role), a.summary(),
                        a.auto() == null ? Boolean.TRUE : a.auto()))
                .limit(3).toList();
    }

    private static Map<String, String> query(ChatAction action, Role role) {
        Map<String, String> kept = new LinkedHashMap<>();
        var keys = PATHS.getOrDefault(action.path(), Set.of());
        if (action.query() != null) {
            action.query().forEach((k, v) -> {
                boolean allowed = k != null && v != null && keys.contains(k) && v.length() <= 64
                        && (role == Role.QUALITY || !QUALITY_ONLY_KEYS.contains(k));
                if (allowed) {
                    kept.put(k, v);
                }
            });
        }
        return kept;
    }
}
