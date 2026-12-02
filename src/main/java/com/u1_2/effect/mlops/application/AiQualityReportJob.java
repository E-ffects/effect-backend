package com.u1_2.effect.mlops.application;

import com.u1_2.effect.global.time.KoreaTime;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.TemporalAdjusters;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * 매주 월요일 지난주 AI 운영 품질 리포트를 S3 {@code mlops/quality/<월요일>/}에 올림 (MLOps B3).
 * S3가 없는 환경(로컬)에서는 리포트를 로그로만 남김. 일별 집계가 끝난 뒤(01:00) 돌도록 07:00에 실행함.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.mlops.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class AiQualityReportJob {

    private final AiQualityReportService reportService;
    private final ObjectProvider<S3Client> s3;
    private final JdbcClient jdbcClient;
    private final Clock appClock;
    @Value("${app.attachments.s3.bucket:}")
    private String bucket;

    @Scheduled(cron = "${app.mlops.quality-report-cron:0 0 7 * * MON}", zone = "Asia/Seoul")
    @Transactional(readOnly = true)
    public void reportLastWeek() {
        // 여러 서버 중 한 곳만 올림. 같은 내용을 두 번 올려도 덮어쓸 뿐이지만 불필요한 호출을 줄임
        if (!jdbcClient.sql("SELECT pg_try_advisory_xact_lock(40215, 3)").query(Boolean.class).single()) {
            return;
        }
        LocalDate monday = KoreaTime.today(appClock).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .minusWeeks(1);
        report(monday);
    }

    /** @return 올린 S3 경로. S3가 없으면 null */
    public String report(LocalDate monday) {
        var report = reportService.build(monday, OffsetDateTime.now(appClock));
        S3Client client = s3.getIfAvailable();
        if (client == null || !StringUtils.hasText(bucket)) {
            log.info("S3가 없어 AI 운영 품질 리포트를 로그로만 남김. week={}\n{}", monday, report.markdown());
            return null;
        }
        String prefix = "mlops/quality/" + monday + "/";
        put(client, prefix + "report.md", report.markdown(), "text/markdown; charset=utf-8");
        put(client, prefix + "summary.json", report.summaryJson(), "application/json");
        log.info("AI 운영 품질 리포트 업로드. s3://{}/{}", bucket, prefix);
        return "s3://" + bucket + "/" + prefix;
    }

    private void put(S3Client client, String key, String body, String contentType) {
        client.putObject(b -> b.bucket(bucket).key(key).contentType(contentType),
                RequestBody.fromString(body, StandardCharsets.UTF_8));
    }
}
