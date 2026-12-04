package com.u1_2.effect.config.jwt;

import com.u1_2.effect.config.jwt.JwtProvider.TokenClaims;
import java.time.Clock;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 만료 전에 무효화한 Access Token.
 * key = access-revoked:{jti}, TTL = 토큰의 남은 만료 시간.
 * Redis 장애 때는 통과시킨다(전체 API가 401이 되지 않게). 서명·만료 검증은 그대로 적용된다.
 */
@Slf4j
@Component
public class AccessTokenRevocations {

    private static final String TOKEN_PREFIX = "access-revoked:";

    private final StringRedisTemplate redisTemplate;
    // 토큰 만료와 같은 실제 시각을 씀 (시연용 고정 시계와 무관)
    private final Clock clock = Clock.systemUTC();

    public AccessTokenRevocations(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public void revoke(TokenClaims claims) {
        Duration remaining = Duration.between(clock.instant(), claims.expiresAt());
        if (claims.id() == null || remaining.isNegative() || remaining.isZero()) {
            return;
        }
        redisTemplate.opsForValue().set(TOKEN_PREFIX + claims.id(), "1", remaining);
    }

    public boolean isRevoked(TokenClaims claims) {
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(TOKEN_PREFIX + claims.id()));
        } catch (DataAccessException e) {
            log.warn("Access Token 무효화 여부를 확인하지 못해 통과시킴. cause={}", e.getClass().getSimpleName());
            return false;
        }
    }
}
