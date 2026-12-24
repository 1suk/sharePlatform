package com.shareCart.project.global.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.security.WeakKeyException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("JwtTokenProvider")
class JwtTokenProviderTest {

    private static final String SECRET = "test-secret-key-must-be-at-least-32-bytes!!";
    private static final long ONE_MINUTE = 60_000L;

    private final JwtTokenProvider provider = new JwtTokenProvider(SECRET, ONE_MINUTE, ONE_MINUTE);

    @Test
    @DisplayName("액세스 토큰을 검증하면 이메일·권한·토큰버전이 그대로 나온다")
    void validAccessToken_returnsClaims() {
        String token = provider.generateAccessToken("user@test.com", "ROLE_USER", 3L);

        Claims claims = provider.validateToken(token).orElseThrow();

        assertThat(claims.getSubject()).isEqualTo("user@test.com");
        assertThat(claims.get("role", String.class)).isEqualTo("ROLE_USER");
        assertThat(claims.get("tokenVersion", Long.class)).isEqualTo(3L);
    }

    @Test
    @DisplayName("리프레시 토큰도 같은 키로 검증된다")
    void validRefreshToken_returnsSubject() {
        String token = provider.generateRefreshToken("user@test.com");

        assertThat(provider.validateToken(token))
                .hasValueSatisfying(c -> assertThat(c.getSubject()).isEqualTo("user@test.com"));
    }

    @Test
    @DisplayName("만료된 토큰은 거부된다")
    void expiredToken_isRejected() {
        JwtTokenProvider expired = new JwtTokenProvider(SECRET, -ONE_MINUTE, -ONE_MINUTE);
        String token = expired.generateAccessToken("user@test.com", "ROLE_USER", 0L);

        assertThat(provider.validateToken(token)).isEmpty();
    }

    @Test
    @DisplayName("다른 키로 서명된 토큰은 거부된다")
    void tokenSignedWithOtherKey_isRejected() {
        JwtTokenProvider other = new JwtTokenProvider("another-secret-key-also-at-least-32-bytes!!", ONE_MINUTE, ONE_MINUTE);
        String token = other.generateAccessToken("user@test.com", "ROLE_USER", 0L);

        assertThat(provider.validateToken(token)).isEmpty();
    }

    @Test
    @DisplayName("서명이 변조된 토큰은 거부된다")
    void tamperedToken_isRejected() {
        String token = provider.generateAccessToken("user@test.com", "ROLE_USER", 0L);
        String tampered = token.substring(0, token.length() - 2) + (token.endsWith("AA") ? "BB" : "AA");

        assertThat(provider.validateToken(tampered)).isEmpty();
    }

    @Test
    @DisplayName("형식이 잘못된 토큰(빈 문자열, null 포함)은 거부된다")
    void malformedToken_isRejected() {
        assertThat(provider.validateToken("not-a-jwt")).isEmpty();
        assertThat(provider.validateToken("")).isEmpty();
        assertThat(provider.validateToken(null)).isEmpty();
    }

    @Test
    @DisplayName("시크릿 키가 32바이트 미만이면 생성 시 예외가 발생한다")
    void shortSecret_throwsWeakKeyException() {
        assertThatThrownBy(() -> new JwtTokenProvider("short-key", ONE_MINUTE, ONE_MINUTE))
                .isInstanceOf(WeakKeyException.class);
    }
}
