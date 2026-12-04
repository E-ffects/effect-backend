package com.u1_2.effect.config.jwt;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param secret          HS256 서명 키
 * @param accessTokenTtl  Access Token 만료 시간
 * @param refreshTokenTtl Refresh Token 만료 시간
 * @param cookieSecure    Refresh 쿠키 Secure 여부
 * @param refreshReuseGrace 교체된 직전 Refresh Token을 받아 주는 시간. 여러 탭이 동시에 재발급할 때를 위한 유예
 */
@Validated
@ConfigurationProperties(prefix = "jwt")
public record JwtProperties(
        @NotBlank @Size(min = 32) String secret,
        @NotNull Duration accessTokenTtl,
        @NotNull Duration refreshTokenTtl,
        boolean cookieSecure,
        Duration refreshReuseGrace
) {

    public JwtProperties {
        if (refreshReuseGrace == null) {
            refreshReuseGrace = Duration.ofSeconds(10);
        }
    }
}
