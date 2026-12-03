package com.u1_2.effect.mlops.application;

import com.u1_2.effect.mlops.domain.AiQualityRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 매일 새벽 AI 운영 품질 일별 집계를 다시 계산함 (MLOps B2). 결과는 주간 리포트와 Grafana가 읽음 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.mlops.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class AiQualityDailyJob {

    private final AiQualityRepository repository;
    private final Clock appClock;

    @Scheduled(cron = "${app.mlops.quality-cron:0 0 1 * * *}", zone = "Asia/Seoul")
    @Transactional
    public void recompute() {
        if (!repository.tryLock()) {
            return;
        }
        int rows = repository.recompute(OffsetDateTime.now(appClock));
        log.info("AI 운영 품질 일별 집계 완료. rows={}", rows);
    }
}
