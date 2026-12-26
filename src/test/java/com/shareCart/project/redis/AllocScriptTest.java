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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("alloc.lua (Redis 통합)")
@SpringBootTest
class AllocScriptTest {

    private static final String ITEM_ID = "900001";
    private static final String PARTICIPANT = "11";
    private static final String ZSET = "zset:" + ITEM_ID;
    private static final String TOTAL = "total:" + ITEM_ID;
    private static final String DIRTY = "dirty:items";
    private static final String CAP = "10";

    @MockitoBean SyncScheduler syncScheduler;
    @Autowired StringRedisTemplate redis;
    @Autowired DefaultRedisScript<Long> allocScript;

    @AfterEach
    void clean() {
        redis.delete(redis.keys("dedup:test:*"));
        redis.delete(List.of(ZSET, TOTAL, DIRTY));
    }

    private Long alloc(String requestId, int delta) {
        return redis.execute(allocScript, List.of("dedup:test:" + requestId, ZSET, TOTAL, DIRTY),
                requestId, PARTICIPANT, String.valueOf(delta), CAP, ITEM_ID);
    }

    private Double myQty() {
        return redis.opsForZSet().score(ZSET, PARTICIPANT);
    }

    private String total() {
        return redis.opsForValue().get(TOTAL);
    }

    @Test
    @DisplayName("총량 이내 증가는 성공하고 내 수량·총량·dirty set이 반영된다")
    void increase_withinCap_succeeds() {
        assertThat(alloc("r1", 3)).isEqualTo(1L);

        assertThat(myQty()).isEqualTo(3.0);
        assertThat(total()).isEqualTo("3");
        assertThat(redis.opsForSet().isMember(DIRTY, ITEM_ID)).isTrue();
    }

    @Test
    @DisplayName("같은 requestId로 다시 요청하면 -1을 반환하고 값이 바뀌지 않는다")
    void duplicateRequest_returnsMinus1() {
        alloc("r1", 3);

        assertThat(alloc("r1", 3)).isEqualTo(-1L);
        assertThat(myQty()).isEqualTo(3.0);
        assertThat(total()).isEqualTo("3");
    }

    @Test
    @DisplayName("내 수량보다 많이 줄이면 -2를 반환하고 값이 바뀌지 않는다")
    void decreaseBelowZero_returnsMinus2() {
        alloc("r1", 2);

        assertThat(alloc("r2", -3)).isEqualTo(-2L);
        assertThat(myQty()).isEqualTo(2.0);
        assertThat(total()).isEqualTo("2");
    }

    @Test
    @DisplayName("총량을 넘게 늘리면 -3을 반환하고 값이 바뀌지 않는다")
    void increaseOverCap_returnsMinus3() {
        alloc("r1", 8);

        assertThat(alloc("r2", 3)).isEqualTo(-3L);
        assertThat(myQty()).isEqualTo(8.0);
        assertThat(total()).isEqualTo("8");
    }

    @Test
    @DisplayName("총량에 정확히 도달하는 증가는 성공한다")
    void increaseToExactCap_succeeds() {
        alloc("r1", 8);

        assertThat(alloc("r2", 2)).isEqualTo(1L);
        assertThat(total()).isEqualTo("10");
    }

    @Test
    @DisplayName("내 수량 이내 감소는 성공하고 내 수량·총량이 줄어든다")
    void decrease_withinMyQty_succeeds() {
        alloc("r1", 5);

        assertThat(alloc("r2", -2)).isEqualTo(1L);
        assertThat(myQty()).isEqualTo(3.0);
        assertThat(total()).isEqualTo("3");
    }

    @Test
    @DisplayName("할당 키에 TTL이 설정된다 (zset·total 7일, dedup 1일)")
    void keys_haveTtl() {
        alloc("r1", 1);

        assertThat(redis.getExpire(ZSET)).isBetween(1L, 604_800L);
        assertThat(redis.getExpire(TOTAL)).isBetween(1L, 604_800L);
        assertThat(redis.getExpire("dedup:test:r1")).isBetween(1L, 86_400L);
    }
}
