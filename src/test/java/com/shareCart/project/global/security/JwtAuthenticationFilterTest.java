package com.shareCart.project.global.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("JwtAuthenticationFilter")
class JwtAuthenticationFilterTest {

    private static final String EMAIL = "user@test.com";
    private static final long ONE_MINUTE = 60_000L;

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    private final JwtTokenProvider provider =
            new JwtTokenProvider("test-secret-key-must-be-at-least-32-bytes!!", ONE_MINUTE, ONE_MINUTE);
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/rooms");
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final MockFilterChain chain = new MockFilterChain();

    private JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        filter = new JwtAuthenticationFilter(provider, redisTemplate);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("토큰 버전이 Redis와 같으면 이메일과 권한으로 인증하고 다음 필터로 넘긴다")
    void currentVersion_authenticates() throws Exception {
        givenStoredVersion("3");
        bearer(provider.generateAccessToken(EMAIL, "USER", 3L));

        filter.doFilter(request, response, chain);

        assertAuthenticated();
    }

    @Test
    @DisplayName("Redis에 버전이 없으면 0으로 보고 버전 0 토큰을 인증한다")
    void noStoredVersion_treatedAsZero() throws Exception {
        givenStoredVersion(null);
        bearer(provider.generateAccessToken(EMAIL, "USER", 0L));

        filter.doFilter(request, response, chain);

        assertAuthenticated();
    }

    @Test
    @DisplayName("로그아웃으로 버전이 올라가면 이전 액세스 토큰은 401로 거부된다")
    void oldVersionAfterLogout_isRejected() throws Exception {
        givenStoredVersion("1");
        bearer(provider.generateAccessToken(EMAIL, "USER", 0L));

        filter.doFilter(request, response, chain);

        assertRejected("TOKEN_INVALIDATED");
    }

    @Test
    @DisplayName("유효하지 않은 토큰은 Redis를 조회하지 않고 401로 거부된다")
    void invalidToken_isRejected() throws Exception {
        bearer("not-a-jwt");

        filter.doFilter(request, response, chain);

        assertRejected("INVALID_TOKEN");
        verifyNoInteractions(redisTemplate);
    }

    @Test
    @DisplayName("리프레시 토큰을 액세스 토큰 자리에 쓰면 401로 거부된다")
    void refreshTokenAsAccessToken_isRejected() throws Exception {
        bearer(provider.generateRefreshToken(EMAIL));

        filter.doFilter(request, response, chain);

        assertRejected("AUTH_ERROR");
    }

    @Test
    @DisplayName("Redis 조회가 실패하면 통과시키지 않고 401로 거부한다")
    void redisFailure_isRejected() throws Exception {
        when(redisTemplate.opsForValue()).thenThrow(new RedisConnectionFailureException("down"));
        bearer(provider.generateAccessToken(EMAIL, "USER", 0L));

        filter.doFilter(request, response, chain);

        assertRejected("AUTH_ERROR");
    }

    @Test
    @DisplayName("Bearer 토큰이 없으면 인증 없이 다음 필터로 넘긴다")
    void noBearerToken_passesUnauthenticated() throws Exception {
        request.addHeader("Authorization", "Basic abc");

        filter.doFilter(request, response, chain);

        assertPassedUnauthenticated();
    }

    @Test
    @DisplayName("OPTIONS 요청은 토큰을 검사하지 않고 다음 필터로 넘긴다")
    void optionsRequest_skipsTokenCheck() throws Exception {
        request.setMethod("OPTIONS");
        bearer("not-a-jwt");

        filter.doFilter(request, response, chain);

        assertPassedUnauthenticated();
    }

    private void givenStoredVersion(String version) {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("TV:" + EMAIL)).thenReturn(version);
    }

    private void bearer(String token) {
        request.addHeader("Authorization", "Bearer " + token);
    }

    private void assertAuthenticated() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.getName()).isEqualTo(EMAIL);
        assertThat(auth.getAuthorities()).extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_USER");
        assertThat(chain.getRequest()).isNotNull();
    }

    private void assertPassedUnauthenticated() {
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    private void assertRejected(String code) throws Exception {
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("\"" + code + "\"");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(chain.getRequest()).isNull();
    }
}
