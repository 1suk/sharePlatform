package com.shareCart.project.domain.auth.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.TimeUnit;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

@DisplayName("RefreshTokenService")
@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceTest {

    private static final long SEVEN_DAYS_MS = 604_800_000L;

    @Mock StringRedisTemplate redisTemplate;
    @Mock ValueOperations<String, String> valueOps;
    @InjectMocks RefreshTokenService refreshTokenService;

    @Test
    @DisplayName("리프레시 토큰은 설정값(ms) 그대로 밀리초 단위 TTL로 저장된다")
    void save_usesMillisecondTtl() {
        ReflectionTestUtils.setField(refreshTokenService, "refreshTokenExpiration", SEVEN_DAYS_MS);
        given(redisTemplate.opsForValue()).willReturn(valueOps);

        refreshTokenService.save("user@test.com", "token");

        verify(valueOps).set("RT:user@test.com", "token", SEVEN_DAYS_MS, TimeUnit.MILLISECONDS);
    }
}
