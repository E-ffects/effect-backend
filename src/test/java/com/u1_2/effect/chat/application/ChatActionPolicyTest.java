package com.u1_2.effect.chat.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.u1_2.effect.config.ai.AiClient.ChatAction;
import com.u1_2.effect.user.domain.Role;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ChatActionPolicyTest {

    @Test
    void auto가_없으면_true로_채우고_false는_그대로_전달한다() {
        var actions = ChatActionPolicy.allowed(List.of(
                new ChatAction("navigate", "/rmas", Map.of("from", "2026-12-01", "severity", "9"), "RMA 조회 열기", false),
                new ChatAction("navigate", "/rmas", Map.of("from", "2026-12-01"), "RMA 조회 이동", null),
                new ChatAction("navigate", "/quality/dashboard", Map.of(), "품질 대시보드", true)
        ), Role.CS);

        assertThat(actions).hasSize(2);
        assertThat(actions.get(0).auto()).isFalse();
        assertThat(actions.get(0).query()).containsOnlyKeys("from");
        assertThat(actions.get(1).auto()).isTrue();
    }
}
