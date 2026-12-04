package com.u1_2.effect.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.u1_2.effect.TestcontainersConfiguration;
import com.u1_2.effect.config.jwt.JwtProperties;
import com.u1_2.effect.config.jwt.JwtProvider;
import com.u1_2.effect.config.jwt.RefreshTokenCookie;
import com.u1_2.effect.config.jwt.RefreshTokenRepository;
import com.u1_2.effect.config.jwt.RefreshTokenRepository.RotateResult;
import com.u1_2.effect.user.domain.Role;
import com.u1_2.effect.user.domain.User;
import com.u1_2.effect.user.domain.UserRepository;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class AuthIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired StringRedisTemplate redisTemplate;
    @Autowired JwtProvider jwtProvider;
    @Autowired JwtProperties jwtProperties;
    @Autowired RefreshTokenRepository refreshTokens;

    @BeforeEach
    void clean() {
        userRepository.deleteAll();
    }

    @Test
    void 같은_세션을_여러_탭이_동시에_교체해도_모두_성공하고_이전_토큰은_현재_세션을_삭제하지_않는다() throws Exception {
        long accountId = Long.MAX_VALUE;
        refreshTokens.save(accountId, "s1", "original");
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await();
                return refreshTokens.rotate(accountId, "s1", "original", "first");
            });
            var second = executor.submit(() -> {
                start.await();
                return refreshTokens.rotate(accountId, "s1", "original", "second");
            });
            start.countDown();
            // 늦게 온 쪽은 유예 시간 안의 직전 토큰으로 받아 줌
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(RotateResult.ROTATED);
            assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(RotateResult.ROTATED);
            assertThat(refreshTokens.deleteIfCurrent(accountId, "s1", "original")).isFalse();
            assertThat(refreshTokens.deleteIfCurrent(accountId, "s1", "first")
                    || refreshTokens.deleteIfCurrent(accountId, "s1", "second")).isTrue();
        } finally {
            refreshTokens.deleteAll(accountId);
        }
    }

    @Test
    void 유예_시간이_지난_이전_토큰은_재사용으로_판정한다() {
        long accountId = Long.MAX_VALUE - 1;
        refreshTokens.save(accountId, "s1", "t1");
        try {
            assertThat(refreshTokens.rotate(accountId, "s1", "t1", "t2")).isEqualTo(RotateResult.ROTATED);
            redisTemplate.delete("refresh:" + accountId + ":s1:prev");
            assertThat(refreshTokens.rotate(accountId, "s1", "t1", "t3")).isEqualTo(RotateResult.REUSED);
            assertThat(refreshTokens.rotate(accountId, "missing", "t1", "t3")).isEqualTo(RotateResult.NO_SESSION);
        } finally {
            refreshTokens.deleteAll(accountId);
        }
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void 미리_등록한_계정은_로그인하면_토큰과_역할_그리고_Refresh_쿠키를_받는다(Role role) throws Exception {
        var user = saveAccount(role);

        ResultActions loggedIn = login("hong", "Passw0rd!");
        String body = loggedIn
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.content.token").isNotEmpty())
                .andExpect(jsonPath("$.content.user.name").value("홍길동"))
                .andExpect(jsonPath("$.content.user.role").value(role.name()))
                .andExpect(jsonPath("$.content.user.role_label").value(role.getLabel()))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, Matchers.allOf(
                        Matchers.startsWith("refresh_token="),
                        Matchers.containsString("Path=/api/auth"),
                        Matchers.containsString("HttpOnly"),
                        Matchers.containsString("SameSite=Strict"))))
                .andReturn().getResponse().getContentAsString();

        // Refresh Token은 세션별 키에 해시로, TTL과 함께 저장
        String key = sessionKey(refreshCookie(loggedIn));
        assertThat(redisTemplate.opsForValue().get(key)).hasSize(64);
        assertThat(redisTemplate.getExpire(key)).isPositive();

        // 발급된 Access Token으로 인증 통과
        String token = JsonPath.read(body, "$.content.token");
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.role").value(role.name()));
    }

    @Test
    void 회원가입과_아이디_중복_확인_API는_제공하지_않는다() throws Exception {
        var signup = post("/api/auth/signup").contextPath("/api").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"가입요청","username":"new-user","password":"Passw0rd!","role":"QUALITY"}
                        """);
        var checkUsername = get("/api/auth/check-username").contextPath("/api").param("username", "new-user");

        mockMvc.perform(signup).andExpect(status().isUnauthorized());
        mockMvc.perform(checkUsername).andExpect(status().isUnauthorized());

        var user = saveAccount(Role.QUALITY);
        String authorization = "Bearer " + jwtProvider.createAccessToken(user.getId(), user.getRole());
        mockMvc.perform(signup.header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isNotFound());
        mockMvc.perform(checkUsername.header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isNotFound());
        assertThat(userRepository.findByUsername("new-user")).isEmpty();
    }

    @Test
    void 로그인한_사용자의_정보를_조회한다() throws Exception {
        saveAccount(Role.QUALITY);
        String body = login("hong", "Passw0rd!").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String accessToken = JsonPath.read(body, "$.content.token");
        Long userId = userRepository.findByUsername("hong").orElseThrow().getId();

        mockMvc.perform(get("/api/auth/me").contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.content.id").value(Matchers.is(userId), Long.class))
                .andExpect(jsonPath("$.content.username").value("hong"))
                .andExpect(jsonPath("$.content.name").value("홍길동"))
                .andExpect(jsonPath("$.content.role").value("QUALITY"))
                .andExpect(jsonPath("$.content.role_label").value("품질관리자"))
                .andExpect(jsonPath("$.content.password").doesNotExist());
    }

    @Test
    void 현재_사용자_조회에는_Access_Token이_필요하다() throws Exception {
        mockMvc.perform(get("/api/auth/me").contextPath("/api"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        String refreshToken = jwtProvider.createRefreshToken(1L, Role.CS, "s1");
        mockMvc.perform(get("/api/auth/me").contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + refreshToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void 비밀번호가_틀리거나_아이디가_없으면_같은_401() throws Exception {
        saveAccount(Role.QUALITY);
        login("hong", "Wrong0000!").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        login("nobody", "Passw0rd!").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void 토큰_없이_보호된_경로에_접근하면_401_UNAUTHORIZED() throws Exception {
        mockMvc.perform(get("/rmas"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void 위조된_토큰은_401_INVALID_TOKEN() throws Exception {
        mockMvc.perform(get("/rmas").header(HttpHeaders.AUTHORIZATION, "Bearer not.a.jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void Refresh_Token을_Access_Token처럼_쓰면_401_INVALID_TOKEN() throws Exception {
        String refresh = jwtProvider.createRefreshToken(1L, Role.CS, "s1");
        mockMvc.perform(get("/rmas").header(HttpHeaders.AUTHORIZATION, "Bearer " + refresh))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void 재발급하면_새_Access_Token과_새_Refresh_쿠키를_받고_이전_Refresh는_무효() throws Exception {
        saveAccount(Role.QUALITY);
        String oldRefresh = refreshCookie(login("hong", "Passw0rd!"));

        ResultActions reissued = reissue(oldRefresh)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.token").isNotEmpty());
        String newRefresh = refreshCookie(reissued);
        assertThat(newRefresh).isNotEqualTo(oldRefresh);

        // 새 Access Token으로 인증 통과
        String token = JsonPath.read(reissued.andReturn().getResponse().getContentAsString(), "$.content.token");
        mockMvc.perform(get("/nothing").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound());

        // 다른 탭의 동시 재발급처럼 유예 시간 안에 이전 Refresh가 오면 받아 줌
        String racedRefresh = refreshCookie(reissue(oldRefresh).andExpect(status().isOk()));
        reissue(racedRefresh).andExpect(status().isOk());
    }

    @Test
    void 유예_시간이_지나_이전_Refresh가_다시_오면_그_사용자의_세션과_Access_Token을_모두_무효화한다() throws Exception {
        saveAccount(Role.QUALITY);
        String stolen = refreshCookie(login("hong", "Passw0rd!"));
        ResultActions otherDevice = login("hong", "Passw0rd!");
        String otherRefresh = refreshCookie(otherDevice);
        String otherAccess = JsonPath.read(otherDevice.andReturn().getResponse().getContentAsString(), "$.content.token");

        ResultActions reissued = reissue(stolen).andExpect(status().isOk());
        String legitRefresh = refreshCookie(reissued);
        String legitAccess = JsonPath.read(reissued.andReturn().getResponse().getContentAsString(), "$.content.token");
        redisTemplate.delete(sessionKey(stolen) + ":prev");

        reissue(stolen).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));

        reissue(legitRefresh).andExpect(status().isUnauthorized());
        reissue(otherRefresh).andExpect(status().isUnauthorized());
        me(legitAccess).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        me(otherAccess).andExpect(status().isUnauthorized());

        // 다시 로그인하면 정상 사용
        Thread.sleep(1100);
        String fresh = JsonPath.read(login("hong", "Passw0rd!").andReturn().getResponse().getContentAsString(), "$.content.token");
        me(fresh).andExpect(status().isOk());
    }

    @Test
    void 여러_기기에서_로그인해도_각_세션을_따로_유지한다() throws Exception {
        saveAccount(Role.QUALITY);
        String pc = refreshCookie(login("hong", "Passw0rd!"));
        String mobile = refreshCookie(login("hong", "Passw0rd!"));

        reissue(pc).andExpect(status().isOk());
        reissue(mobile).andExpect(status().isOk());
    }

    @Test
    void 세션_ID가_없는_이전_형식_Refresh는_401_INVALID_TOKEN() throws Exception {
        var user = saveAccount(Role.QUALITY);
        reissue(jwtProvider.createRefreshToken(user.getId(), user.getRole(), null))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void 만료된_Access_Token이_헤더에_있어도_재발급된다() throws Exception {
        saveAccount(Role.QUALITY);
        String refresh = refreshCookie(login("hong", "Passw0rd!"));

        mockMvc.perform(post("/auth/reissue")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredAccessToken())
                        .cookie(new Cookie(RefreshTokenCookie.NAME, refresh)))
                .andExpect(status().isOk());
    }

    @Test
    void Refresh_쿠키_없이_재발급하면_401_UNAUTHORIZED() throws Exception {
        mockMvc.perform(post("/auth/reissue"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void Access_Token으로_재발급하면_401_INVALID_TOKEN() throws Exception {
        String access = jwtProvider.createAccessToken(1L, Role.CS);
        reissue(access).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void 로그아웃하면_Redis에서_삭제되고_쿠키가_만료되며_재발급할_수_없고_Access_Token도_거절된다() throws Exception {
        saveAccount(Role.QUALITY);
        ResultActions loggedIn = login("hong", "Passw0rd!");
        String refresh = refreshCookie(loggedIn);
        String access = JsonPath.read(loggedIn.andReturn().getResponse().getContentAsString(), "$.content.token");
        me(access).andExpect(status().isOk());

        mockMvc.perform(post("/auth/logout").cookie(new Cookie(RefreshTokenCookie.NAME, refresh))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, Matchers.allOf(
                        Matchers.startsWith("refresh_token=;"),
                        Matchers.containsString("Max-Age=0"))));

        assertThat(redisTemplate.hasKey(sessionKey(refresh))).isFalse();
        reissue(refresh).andExpect(status().isUnauthorized());
        me(access).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void 만료된_Access_Token을_헤더에_실어_로그아웃해도_200() throws Exception {
        mockMvc.perform(post("/auth/logout").header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredAccessToken()))
                .andExpect(status().isOk());
    }

    @Test
    void 쿠키_없이_로그아웃해도_200() throws Exception {
        mockMvc.perform(post("/auth/logout"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, Matchers.containsString("Max-Age=0")));
    }

    @Test
    void 한_기기에서_로그아웃해도_다른_기기_세션은_유지된다() throws Exception {
        saveAccount(Role.QUALITY);
        String pc = refreshCookie(login("hong", "Passw0rd!"));
        String mobile = refreshCookie(login("hong", "Passw0rd!"));

        mockMvc.perform(post("/auth/logout").cookie(new Cookie(RefreshTokenCookie.NAME, pc)))
                .andExpect(status().isOk());
        reissue(pc).andExpect(status().isUnauthorized());
        reissue(mobile).andExpect(status().isOk());
    }

    @Test
    void 교체된_이전_Refresh로_로그아웃하면_세션은_지우지_않는다() throws Exception {
        saveAccount(Role.QUALITY);
        String oldRefresh = refreshCookie(login("hong", "Passw0rd!"));
        String newRefresh = refreshCookie(reissue(oldRefresh).andExpect(status().isOk()));

        mockMvc.perform(post("/auth/logout").cookie(new Cookie(RefreshTokenCookie.NAME, oldRefresh)))
                .andExpect(status().isOk());
        reissue(newRefresh).andExpect(status().isOk());
    }

    private ResultActions me(String accessToken) throws Exception {
        return mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    private String sessionKey(String refreshToken) {
        var claims = jwtProvider.parse(refreshToken);
        return "refresh:" + claims.userId() + ":" + claims.sessionId();
    }

    private ResultActions reissue(String refreshToken) throws Exception {
        return mockMvc.perform(post("/auth/reissue").cookie(new Cookie(RefreshTokenCookie.NAME, refreshToken)));
    }

    private String refreshCookie(ResultActions result) {
        Cookie cookie = result.andReturn().getResponse().getCookie(RefreshTokenCookie.NAME);
        assertThat(cookie).isNotNull();
        return cookie.getValue();
    }

    private String expiredAccessToken() {
        JwtProperties expired = new JwtProperties(
                jwtProperties.secret(), Duration.ofSeconds(-1), jwtProperties.refreshTokenTtl(), false, null);
        return new JwtProvider(expired).createAccessToken(1L, Role.CS);
    }

    private User saveAccount(Role role) {
        // 운영에서 사전 발급한 계정과 같은 형태로 비밀번호 해시를 저장함
        return userRepository.saveAndFlush(User.create("hong", passwordEncoder.encode("Passw0rd!"), "홍길동", role));
    }

    private ResultActions login(String username, String password) throws Exception {
        return mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password)));
    }
}
