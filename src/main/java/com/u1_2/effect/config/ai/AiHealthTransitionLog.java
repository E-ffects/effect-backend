package com.u1_2.effect.config.ai;

import com.u1_2.effect.config.ai.AiClient.Health;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * AI 상태가 바뀔 때만 로그를 한 줄 남김.
 *
 * <ul>
 *   <li>화면 배너가 60초마다 상태를 묻지만 AI 접속 로그는 성공한 상태 확인을 남기지 않으므로, 장애 시점은 여기서 확인함</li>
 *   <li>pod마다 따로 기억하므로 backend pod가 여러 개면 pod마다 한 번씩 남음</li>
 *   <li>상태 확인은 화면을 연 사용자가 있을 때만 일어나므로, 아무도 없던 동안의 변화는 다음 확인 때 한 번에 남음</li>
 * </ul>
 */
@Slf4j
@Component
public class AiHealthTransitionLog {

    private final AtomicReference<String> last = new AtomicReference<>();

    /** 직전 확인 결과와 다르면 로그를 남기고 true를 돌려줌 */
    public boolean record(Health health) {
        String state = state(health);
        String previous = last.getAndSet(state);
        if (state.equals(previous)) {
            return false;
        }
        String from = previous == null ? "확인 전" : previous;
        if (health.available()) {
            log.info("AI 상태 변경: {} -> {}", from, state);
        } else {
            log.warn("AI 상태 변경: {} -> {}", from, state);
        }
        return true;
    }

    private static String state(Health health) {
        return "%s(status=%s, db=%s, llm=%s)".formatted(health.available() ? "정상" : "불가", health.status(),
                health.db(), health.llm());
    }
}
