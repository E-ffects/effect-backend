package com.u1_2.effect.user.application;

import com.u1_2.effect.config.jwt.AccessTokenRevocations;
import com.u1_2.effect.config.jwt.JwtProvider;
import com.u1_2.effect.config.jwt.JwtProvider.TokenClaims;
import com.u1_2.effect.config.jwt.RefreshTokenRepository;
import com.u1_2.effect.config.jwt.TokenType;
import com.u1_2.effect.global.exception.ApiException;
import com.u1_2.effect.global.exception.AuthErrorCode;
import com.u1_2.effect.user.domain.User;
import com.u1_2.effect.user.domain.UserRepository;
import com.u1_2.effect.user.presentation.dto.LoginRequest;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtProvider jwtProvider;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AccessTokenRevocations accessTokenRevocations;

    public User getCurrentUser(Long userId) {
        // 토큰에서 확인한 사용자 번호로 최신 프로필 정보를 조회함
        return userRepository.findByIdOrThrow(userId, AuthErrorCode.INVALID_TOKEN);
    }

    public LoginResult login(LoginRequest request) {
        User user = userRepository.findByUsername(request.username())
                .filter(u -> passwordEncoder.matches(request.password(), u.getPassword()))
                .orElseThrow(() -> new ApiException(AuthErrorCode.INVALID_CREDENTIALS));

        // 로그인마다 새 세션: 다른 기기의 세션은 그대로 둠
        String sessionId = UUID.randomUUID().toString();
        var tokens = createSessionTokens(user, sessionId);
        refreshTokenRepository.save(user.getId(), sessionId, tokens.refreshToken());

        log.info("Login: userId={}", user.getId());
        return new LoginResult(tokens, user);
    }

    /**
     * Refresh Token으로 Access·Refresh Token을 새로 발급한다. 세션은 그대로 두고 토큰만 교체한다.
     * 유예 시간이 지난 이전 토큰이 다시 오면 탈취로 보고 그 사용자의 세션과 Access Token을 모두 무효화한다.
     */
    public SessionTokens reissue(String refreshToken) {
        TokenClaims claims = parseRefreshToken(refreshToken);
        // 권한이 바뀌었을 수 있으므로 DB의 현재 권한으로 토큰을 만든 뒤 기존 세션과 일치할 때만 교체함
        User user = getCurrentUser(claims.userId());
        var tokens = createSessionTokens(user, claims.sessionId());
        switch (refreshTokenRepository.rotate(user.getId(), claims.sessionId(), refreshToken, tokens.refreshToken())) {
            case ROTATED -> {
                log.info("Reissue: userId={}", user.getId());
                return tokens;
            }
            case REUSED -> {
                refreshTokenRepository.deleteAll(user.getId());
                accessTokenRevocations.revokeAll(user.getId());
                log.warn("Refresh token reuse detected, all sessions revoked: userId={}", user.getId());
            }
            case NO_SESSION -> log.warn("Refresh token without session: userId={}", user.getId());
        }
        throw new ApiException(AuthErrorCode.INVALID_TOKEN);
    }

    private SessionTokens createSessionTokens(User user, String sessionId) {
        String accessToken = jwtProvider.createAccessToken(user.getId(), user.getRole());
        String refreshToken = jwtProvider.createRefreshToken(user.getId(), user.getRole(), sessionId);
        return new SessionTokens(accessToken, refreshToken);
    }

    /**
     * 이 세션만 끝낸다. Refresh Token은 저장소에서 지우고, Access Token은 남은 만료 시간 동안 거절한다.
     */
    public void logout(String refreshToken, String accessToken) {
        revokeAccessToken(accessToken);
        if (refreshToken == null || refreshToken.isBlank()) {
            return;
        }
        try {
            TokenClaims claims = jwtProvider.parse(refreshToken);
            // 같은 세션이라도 이미 교체된 이전 토큰이면 지우지 않음
            if (claims.type() == TokenType.REFRESH && claims.sessionId() != null
                    && refreshTokenRepository.deleteIfCurrent(claims.userId(), claims.sessionId(), refreshToken)) {
                log.info("Logout: userId={}", claims.userId());
            }
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("Logout with invalid refresh token: reason={}", e.getClass().getSimpleName());
        }
    }

    private void revokeAccessToken(String accessToken) {
        if (accessToken == null || accessToken.isBlank()) {
            return;
        }
        try {
            TokenClaims claims = jwtProvider.parse(accessToken);
            if (claims.type() == TokenType.ACCESS) {
                accessTokenRevocations.revoke(claims);
            }
        } catch (JwtException | IllegalArgumentException e) {
            // 이미 만료됐거나 잘못된 토큰은 막을 필요가 없음
            log.debug("Logout with invalid access token: reason={}", e.getClass().getSimpleName());
        }
    }

    private TokenClaims parseRefreshToken(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new ApiException(AuthErrorCode.UNAUTHORIZED);
        }
        TokenClaims claims;
        try {
            claims = jwtProvider.parse(refreshToken);
        } catch (ExpiredJwtException e) {
            throw new ApiException(AuthErrorCode.TOKEN_EXPIRED);
        } catch (JwtException | IllegalArgumentException e) {
            throw new ApiException(AuthErrorCode.INVALID_TOKEN);
        }
        // 세션 ID가 없는 이전 형식 토큰은 다시 로그인하게 함
        if (claims.type() != TokenType.REFRESH || claims.sessionId() == null) {
            throw new ApiException(AuthErrorCode.INVALID_TOKEN);
        }
        return claims;
    }

    public record LoginResult(SessionTokens tokens, User user) {
    }

    public record SessionTokens(String accessToken, String refreshToken) {
    }
}
