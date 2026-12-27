package com.shareCart.project.redis;

import com.shareCart.project.domain.room.scheduler.SyncScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("restoreAlloc.lua (Redis 통합)")
@SpringBootTest
class RestoreAllocScriptTest {

    private static final String ZSET = "zset:900002";
    private static final String TOTAL = "total:900002";
    private static final String TEMP = ZSET + ":restoring:test";
    private static final long FIVE_MINUTES = 300L;

    @MockitoBean SyncScheduler syncScheduler;
    @Autowired StringRedisTemplate redis;
    @Autowired DefaultRedisScript<Long> restoreAllocScript;

    @AfterEach
    void clean() {
        redis.delete(List.of(ZSET, TOTAL, TEMP));
    }

    private Long restore(String total) {
        return redis.execute(restoreAllocScript, List.of(TEMP, ZSET, TOTAL), total);
    }

    @Test
    @DisplayName("zset이 없으면 수량과 합계를 복원하고 둘 다 7일 TTL을 건다")
    void missingZset_restoredWithTtl() {
        redis.opsForZSet().add(TEMP, "11", 3);
        redis.expire(TEMP, Duration.ofSeconds(FIVE_MINUTES));

        assertThat(restore("3")).isEqualTo(1L);

        assertThat(redis.opsForZSet().score(ZSET, "11")).isEqualTo(3.0);
        assertThat(redis.opsForValue().get(TOTAL)).isEqualTo("3");
        assertThat(redis.hasKey(TEMP)).isFalse();
        assertThat(redis.getExpire(ZSET)).isGreaterThan(FIVE_MINUTES);
        assertThat(redis.getExpire(TOTAL)).isGreaterThan(FIVE_MINUTES);
    }

    @Test
    @DisplayName("다른 서버가 이미 복원했으면 최신 값을 덮어쓰지 않고 임시 키만 지운다")
    void existingZset_notOverwritten() {
        redis.opsForZSet().add(ZSET, "11", 5);
        redis.opsForValue().set(TOTAL, "5");
        redis.opsForZSet().add(TEMP, "11", 3);

        assertThat(restore("3")).isEqualTo(0L);

        assertThat(redis.opsForZSet().score(ZSET, "11")).isEqualTo(5.0);
        assertThat(redis.opsForValue().get(TOTAL)).isEqualTo("5");
        assertThat(redis.hasKey(TEMP)).isFalse();
    }
}
