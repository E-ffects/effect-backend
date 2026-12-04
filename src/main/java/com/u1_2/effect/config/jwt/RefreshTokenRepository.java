package com.u1_2.effect.config.jwt;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

/**
 * Refresh Token 저장소. 로그인 한 번이 세션 하나이고, 계정마다 여러 세션(기기)을 둘 수 있다.
 * <ul>
 *   <li>refresh:{userId}:{sid} = 현재 토큰 SHA-256 해시, TTL = Refresh 만료 시간</li>
 *   <li>refresh:{userId}:{sid}:prev = 직전 토큰 해시, TTL = 재사용 유예 시간</li>
 *   <li>refresh-sessions:{userId} = 세션 ID 집합 (전체 폐기용)</li>
 * </ul>
 */
@Repository
@RequiredArgsConstructor
public class RefreshTokenRepository {

    private static final String KEY_PREFIX = "refresh:";
    private static final String SESSIONS_PREFIX = "refresh-sessions:";

    // 확인과 교체를 한 명령 흐름에서 실행해 동시 재발급이 서로를 덮지 않게 함
    // KEYS: 현재, 직전, 세션 집합 / ARGV: 받은 해시, 새 해시, 만료 ms, 유예 ms
    private static final RedisScript<Long> ROTATE = RedisScript.of("""
            local current = redis.call('GET', KEYS[1])
            if not current then
                return 0
            end
            if current ~= ARGV[1] and redis.call('GET', KEYS[2]) ~= ARGV[1] then
                return -1
            end
            redis.call('SET', KEYS[2], current, 'PX', ARGV[4])
            redis.call('SET', KEYS[1], ARGV[2], 'PX', ARGV[3])
            redis.call('PEXPIRE', KEYS[3], ARGV[3])
            return 1
            """, Long.class);

    // KEYS: 현재, 직전, 세션 집합 / ARGV: 받은 해시, 세션 ID
    private static final RedisScript<Long> DELETE_IF_CURRENT = RedisScript.of("""
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then
                return 0
            end
            redis.call('DEL', KEYS[1], KEYS[2])
            redis.call('SREM', KEYS[3], ARGV[2])
            return 1
            """, Long.class);

    // KEYS: 현재, 세션 집합 / ARGV: 해시, 세션 ID, 만료 ms
    private static final RedisScript<Long> SAVE = RedisScript.of("""
            redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[3])
            redis.call('SADD', KEYS[2], ARGV[2])
            redis.call('PEXPIRE', KEYS[2], ARGV[3])
            return 1
            """, Long.class);

    private final StringRedisTemplate redisTemplate;
    private final JwtProperties properties;

    public void save(Long userId, String sessionId, String refreshToken) {
        redisTemplate.execute(SAVE, List.of(key(userId, sessionId), sessionsKey(userId)),
                hash(refreshToken), sessionId, ttlMillis());
    }

    /**
     * 받은 토큰이 세션의 현재 토큰이거나 유예 시간 안의 직전 토큰이면 새 토큰으로 교체한다.
     */
    public RotateResult rotate(Long userId, String sessionId, String currentToken, String newToken) {
        Long result = redisTemplate.execute(ROTATE,
                List.of(key(userId, sessionId), prevKey(userId, sessionId), sessionsKey(userId)),
                hash(currentToken), hash(newToken), ttlMillis(),
                Long.toString(properties.refreshReuseGrace().toMillis()));
        if (result == null || result == 0) {
            return RotateResult.NO_SESSION;
        }
        return result == 1 ? RotateResult.ROTATED : RotateResult.REUSED;
    }

    public boolean deleteIfCurrent(Long userId, String sessionId, String currentToken) {
        return Long.valueOf(1).equals(redisTemplate.execute(DELETE_IF_CURRENT,
                List.of(key(userId, sessionId), prevKey(userId, sessionId), sessionsKey(userId)),
                hash(currentToken), sessionId));
    }

    /**
     * 계정의 모든 세션을 지운다.
     */
    public void deleteAll(Long userId) {
        Set<String> sessionIds = redisTemplate.opsForSet().members(sessionsKey(userId));
        List<String> keys = new ArrayList<>();
        keys.add(sessionsKey(userId));
        if (sessionIds != null) {
            sessionIds.forEach(sid -> {
                keys.add(key(userId, sid));
                keys.add(prevKey(userId, sid));
            });
        }
        redisTemplate.delete(keys);
    }

    private String ttlMillis() {
        return Long.toString(properties.refreshTokenTtl().toMillis());
    }

    private String key(Long userId, String sessionId) {
        return KEY_PREFIX + userId + ":" + sessionId;
    }

    private String prevKey(Long userId, String sessionId) {
        return key(userId, sessionId) + ":prev";
    }

    private String sessionsKey(Long userId) {
        return SESSIONS_PREFIX + userId;
    }

    private String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", e);
        }
    }

    public enum RotateResult {
        /** 교체됨 (현재 토큰이거나 유예 시간 안의 직전 토큰) */
        ROTATED,
        /** 세션이 없음 (로그아웃·만료·폐기) */
        NO_SESSION,
        /** 세션은 있는데 현재도 직전도 아닌 토큰: 탈취 의심 */
        REUSED
    }
}
