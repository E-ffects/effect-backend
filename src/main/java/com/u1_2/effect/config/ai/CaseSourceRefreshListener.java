package com.u1_2.effect.config.ai;

import com.u1_2.effect.config.ai.AiClient.CaseRefreshRequest;
import com.u1_2.effect.global.logging.RequestId;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * {@link CaseSourceChanged}가 커밋되면 AI 사례 갱신({@code POST /cases/refresh})을 호출함.
 *
 * <ul>
 *   <li>커밋 뒤에 별도 스레드에서 호출해 사용자 응답을 AI 응답(최대 5초) 때문에 늦추지 않음</li>
 *   <li>AI는 요청 값과 상관없이 전체를 다시 읽으므로, 대기 중인 호출이 있으면 새 이벤트는 합쳐서 한 번만 호출함</li>
 *   <li>실패해도 저장은 되돌리지 않음. AI가 5분마다 원천 테이블 변경을 확인하므로 늦어도 그때 반영됨</li>
 * </ul>
 */
@Slf4j
@Component
public class CaseSourceRefreshListener {

    private final ObjectProvider<AiClient> aiClient;
    private final AtomicBoolean queued = new AtomicBoolean();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "ai-case-refresh");
        thread.setDaemon(true);
        return thread;
    });

    public CaseSourceRefreshListener(ObjectProvider<AiClient> aiClient) {
        this.aiClient = aiClient;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onChanged(CaseSourceChanged event) {
        if (queued.compareAndSet(false, true)) {
            executor.execute(RequestId.carry(() -> refresh(event.reason())));
        }
    }

    private void refresh(String reason) {
        // 호출을 시작한 뒤 들어온 변경은 이번 호출에 담기지 않을 수 있으므로 다음 호출을 다시 받게 함
        queued.set(false);
        AiClient client = aiClient.getIfAvailable();
        if (client == null) {
            return;
        }
        try {
            client.refreshCase(new CaseRefreshRequest(null, null, reason, null));
        } catch (RuntimeException e) {
            log.warn("AI 사례 갱신 호출 실패. 주기 확인으로 반영됩니다. reason={}, cause={}", reason,
                    e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }
}
