package com.u1_2.effect.mlops.application;

import com.u1_2.effect.mlops.application.LangSmithClient.LangSmithException;
import com.u1_2.effect.mlops.domain.LangSmithOutboxRepository;
import com.u1_2.effect.mlops.domain.LangSmithOutboxRepository.Item;
import com.u1_2.effect.mlops.domain.LangSmithOutboxRepository.Kind;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 커밋된 LangSmith 대기 기록을 보냄. 실패하면 간격을 늘려 다시 보내고, 고칠 수 없는 오류는 FAILED로 끝냄.
 * API 키가 없으면 보내지 않고 기다림(키를 넣으면 쌓인 것부터 보냄).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.mlops.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class LangSmithSenderJob {

    static final int MAX_ATTEMPTS = 10;
    private static final int LEASE_SECONDS = 60;
    // effect-ai docs/mlops.md 6장: feedback_id = uuid5(NAMESPACE_URL, "{run_id}:{key}")
    private static final UUID NAMESPACE_URL = UUID.fromString("6ba7b811-9dad-11d1-80b4-00c04fd430c8");

    private final LangSmithOutboxRepository repository;
    private final LangSmithClient client;
    private final JsonMapper jsonMapper;

    @Scheduled(initialDelay = 5000, fixedDelay = 5000)
    public void sendDue() {
        if (!client.configured()) {
            return;
        }
        for (Item item : repository.claimDue(20, LEASE_SECONDS)) {
            send(item);
        }
    }

    void send(Item item) {
        int attempts = item.attempts() + 1;
        try {
            JsonNode payload = jsonMapper.readTree(item.payload());
            if (Kind.valueOf(item.kind()) == Kind.FEEDBACK) {
                client.upsertFeedback(uuid5(item.runId() + ":" + item.itemKey()), item.runId(), item.itemKey(),
                        payload.path("score").asInt(), payload.path("comment").asString(null));
            } else {
                client.addExample(item.itemKey(), uuid5(item.runId() + ":example:" + item.itemKey()),
                        payload.path("inputs"), payload.path("outputs"), payload.path("metadata"));
            }
            repository.finish(item, "SENT", attempts, null, null);
        } catch (LangSmithException e) {
            boolean retry = e.retryable() && attempts < MAX_ATTEMPTS;
            // 1, 2, 4 … 분, 최대 1시간
            OffsetDateTime next = retry
                    ? OffsetDateTime.now().plus(Duration.ofMinutes(Math.min(60, 1L << (attempts - 1)))) : null;
            repository.finish(item, retry ? "PENDING" : "FAILED", attempts, next, e.getMessage());
            log.warn("LangSmith 전송 실패. id={}, kind={}, key={}, attempts={}, retry={}: {}",
                    item.id(), item.kind(), item.itemKey(), attempts, retry, e.getMessage());
        }
    }

    static UUID uuid5(String name) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            sha1.update(toBytes(NAMESPACE_URL));
            byte[] hash = sha1.digest(name.getBytes(StandardCharsets.UTF_8));
            hash[6] = (byte) ((hash[6] & 0x0f) | 0x50);
            hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
            long msb = 0;
            long lsb = 0;
            for (int i = 0; i < 8; i++) {
                msb = (msb << 8) | (hash[i] & 0xff);
                lsb = (lsb << 8) | (hash[i + 8] & 0xff);
            }
            return new UUID(msb, lsb);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] toBytes(UUID uuid) {
        byte[] bytes = new byte[16];
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) {
            bytes[i] = (byte) (msb >>> (8 * (7 - i)));
            bytes[i + 8] = (byte) (lsb >>> (8 * (7 - i)));
        }
        return bytes;
    }
}
