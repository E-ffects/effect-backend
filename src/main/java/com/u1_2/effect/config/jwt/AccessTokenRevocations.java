package com.u1_2.effect.config.jwt;

import com.u1_2.effect.config.jwt.JwtProvider.TokenClaims;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 만료 전에 무효화한 Access Token.
 * <ul>
 *   <li>access-revoked:{jti} = 로그아웃한 토큰, TTL = 토큰의 남은 만료 시간</li>
 *   <li>access-revoked-before:{userId} = 이 시각(초)까지 발급된 그 사용자의 토큰은 모두 무효, TTL = Access 만료 시간</li>
 * </ul>
 * Redis 장애 때는 통과시킨다(전체 API가 401이 되지 않게). 서명·만료 검증은 그대로 적용된다.
 */
@Slf4j
@Component
public class AccessTokenRevocations {

    private static final String TOKEN_PREFIX = "access-revoked:";
    private static final String USER_PREFIX = "access-revoked-before:";

    private final StringRedisTemplate redisTemplate;
    private final JwtProperties properties;
    // 토큰 만료와 같은 실제 시각을 씀 (시연용 고정 시계와 무관)
    private final Clock clock = Clock.systemUTC();

    public AccessTokenRevocations(StringRedisTemplate redisTemplate, JwtProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    public void revoke(TokenClaims claims) {
        Duration remaining = Duration.between(clock.instant(), claims.expiresAt());
        if (claims.id() == null || remaining.isNegative() || remaining.isZero()) {
            return;
        }
        redisTemplate.opsForValue().set(TOKEN_PREFIX + claims.id(), "1", remaining);
    }

    public void revokeAll(Long userId) {
        redisTemplate.opsForValue().set(USER_PREFIX + userId,
                Long.toString(clock.instant().getEpochSecond()), properties.accessTokenTtl());
    }

    public boolean isRevoked(TokenClaims claims) {
        try {
            List<String> values = redisTemplate.opsForValue()
                    .multiGet(List.of(TOKEN_PREFIX + claims.id(), USER_PREFIX + claims.userId()));
            if (values == null) {
                return false;
            }
            if (values.get(0) != null) {
                return true;
            }
            // iat는 초 단위라 무효화한 그 초에 발급된 토큰까지 거절함
            return values.get(1) != null && claims.issuedAt().getEpochSecond() <= Long.parseLong(values.get(1));
        } catch (DataAccessException e) {
            log.warn("Access Token 무효화 여부를 확인하지 못해 통과시킴. cause={}", e.getClass().getSimpleName());
            return false;
        }
    }
}
