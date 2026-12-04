package com.u1_2.effect.rma.application.intake;

import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.concurrent.ThreadPoolExecutor;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * 접수 뒤 AI 분류·QA 판정을 요청 스레드 밖에서 실행함. 접수 API는 RMA 번호를 바로 돌려줌.
 * 테스트처럼 결과를 같은 요청에서 확인해야 하면 app.intake.async=false로 바로 실행함.
 */
@Component
public class IntakeTaskRunner {

    private final ThreadPoolTaskExecutor executor;

    public IntakeTaskRunner(@Value("${app.intake.async:true}") boolean async) {
        if (!async) {
            this.executor = null;
            return;
        }
        var pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix("intake-");
        pool.setCorePoolSize(2);
        pool.setMaxPoolSize(4);
        pool.setQueueCapacity(100);
        // 대기열이 차면 요청 스레드에서 실행해 접수 처리를 버리지 않음
        pool.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        // 종료 중에도 시작한 분류는 끝내서 PROCESSING에 남는 접수를 줄임
        pool.setWaitForTasksToCompleteOnShutdown(true);
        pool.setAwaitTerminationSeconds(20);
        // 로그와 AI 요청 헤더에 접수 요청의 요청 ID가 이어지게 함
        pool.setTaskDecorator(task -> {
            Map<String, String> context = MDC.getCopyOfContextMap();
            return () -> {
                if (context != null) {
                    MDC.setContextMap(context);
                }
                try {
                    task.run();
                } finally {
                    MDC.clear();
                }
            };
        });
        pool.initialize();
        this.executor = pool;
    }

    public void run(Runnable task) {
        if (executor == null) {
            task.run();
            return;
        }
        executor.execute(task);
    }

    @PreDestroy
    public void shutdown() {
        if (executor != null) {
            executor.shutdown();
        }
    }
}
