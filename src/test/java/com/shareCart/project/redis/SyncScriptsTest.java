package com.shareCart.project.redis;

import com.shareCart.project.domain.room.scheduler.SyncScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("동기화 Lua 스크립트 (Redis 통합)")
@SpringBootTest
class SyncScriptsTest {

    private static final String DIRTY = "dirty:items";
    private static final String PROCESSING = "processing:items";

    private static final DefaultRedisScript<List> CLAIM = script("scripts/claimDirtyItems.lua", List.class);
    private static final DefaultRedisScript<Long> ACK = script("scripts/ackProcessingItem.lua", Long.class);
    private static final DefaultRedisScript<Long> RECOVER = script("scripts/recoverProcessingItems.lua", Long.class);

    @MockitoBean SyncScheduler syncScheduler;
    @Autowired StringRedisTemplate redis;

    @AfterEach
    void clean() {
        redis.delete(List.of(DIRTY, PROCESSING));
    }

    private static <T> DefaultRedisScript<T> script(String path, Class<T> type) {
        DefaultRedisScript<T> s = new DefaultRedisScript<>();
        s.setLocation(new ClassPathResource(path));
        s.setResultType(type);
        return s;
    }

    private List<?> claim(int limit, long now) {
        return redis.execute(CLAIM, List.of(DIRTY, PROCESSING), String.valueOf(limit), String.valueOf(now));
    }

    @Test
    @DisplayName("claim: dirty에서 limit개만 꺼내 claimedAt 점수로 processing에 등록한다")
    void claim_movesUpToLimit() {
        redis.opsForSet().add(DIRTY, "1", "2", "3");

        List<?> claimed = claim(2, 1000L);

        assertThat(claimed).hasSize(2);
        assertThat(redis.opsForSet().size(DIRTY)).isEqualTo(1L);
        for (Object id : claimed) {
            assertThat(redis.opsForZSet().score(PROCESSING, id.toString())).isEqualTo(1000.0);
        }
    }

    @Test
    @DisplayName("claim: 다른 인스턴스가 처리 중인 항목은 가져가지 않고 dirty에 되돌린다")
    void claim_skipsItemAlreadyProcessing() {
        redis.opsForZSet().add(PROCESSING, "1", 500);
        redis.opsForSet().add(DIRTY, "1");

        assertThat(claim(10, 1000L)).isEmpty();
        assertThat(redis.opsForSet().isMember(DIRTY, "1")).isTrue();
        assertThat(redis.opsForZSet().score(PROCESSING, "1")).isEqualTo(500.0);
    }

    @Test
    @DisplayName("ack: claimedAt이 일치하면 processing에서 제거한다")
    void ack_matchingClaimedAt_removes() {
        redis.opsForZSet().add(PROCESSING, "1", 1000);

        assertThat(redis.execute(ACK, List.of(PROCESSING), "1", "1000")).isEqualTo(1L);
        assertThat(redis.opsForZSet().score(PROCESSING, "1")).isNull();
    }

    @Test
    @DisplayName("ack: 다른 인스턴스가 다시 가져간 항목(claimedAt 불일치)은 제거하지 않는다")
    void ack_staleClaimedAt_keeps() {
        redis.opsForZSet().add(PROCESSING, "1", 2000);

        assertThat(redis.execute(ACK, List.of(PROCESSING), "1", "1000")).isEqualTo(0L);
        assertThat(redis.opsForZSet().score(PROCESSING, "1")).isEqualTo(2000.0);
    }

    @Test
    @DisplayName("recover: cutoff 이전에 가져간 항목은 dirty로 되돌린다")
    void recover_expired_movesBackToDirty() {
        redis.opsForZSet().add(PROCESSING, "1", 1000);

        assertThat(redis.execute(RECOVER, List.of(PROCESSING, DIRTY), "1", "1000")).isEqualTo(1L);
        assertThat(redis.opsForZSet().score(PROCESSING, "1")).isNull();
        assertThat(redis.opsForSet().isMember(DIRTY, "1")).isTrue();
    }

    @Test
    @DisplayName("recover: cutoff 이후에 가져간 항목은 그대로 둔다")
    void recover_notExpired_keeps() {
        redis.opsForZSet().add(PROCESSING, "1", 2000);

        assertThat(redis.execute(RECOVER, List.of(PROCESSING, DIRTY), "1", "1000")).isEqualTo(0L);
        assertThat(redis.opsForZSet().score(PROCESSING, "1")).isEqualTo(2000.0);
        assertThat(redis.opsForSet().isMember(DIRTY, "1")).isFalse();
    }
}
