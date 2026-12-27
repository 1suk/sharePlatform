package com.shareCart.project.domain.room.scheduler;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.BDDMockito;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@DisplayName("SyncScheduler")
@ExtendWith(MockitoExtension.class)
@SuppressWarnings("unchecked")
class SyncSchedulerTest {

    // 스크립트는 private 상수라 KEYS로 구분한다
    private static final List<String> CLAIM_KEYS = List.of("dirty:items", "processing:items");
    private static final List<String> ACK_KEYS = List.of("processing:items");
    private static final List<String> RECOVER_KEYS = List.of("processing:items", "dirty:items");

    @Mock StringRedisTemplate redisTemplate;
    @Mock ZSetOperations<String, String> zSetOps;
    @Mock AllocationFlusher allocationFlusher;
    @InjectMocks SyncScheduler scheduler;

    @Nested
    @DisplayName("syncToDb")
    class SyncToDb {

        private BDDMockito.BDDMyOngoingStubbing<Object> givenClaim() {
            return given(redisTemplate.execute(any(RedisScript.class), eq(CLAIM_KEYS), eq("100"), anyString()));
        }

        private void verifyAcked(String itemId) {
            verify(redisTemplate).execute(any(RedisScript.class), eq(ACK_KEYS), eq(itemId), anyString());
        }

        private void verifyNotAcked(String itemId) {
            verify(redisTemplate, never()).execute(any(RedisScript.class), eq(ACK_KEYS), eq(itemId), anyString());
        }

        @Test
        @DisplayName("DB 반영에 성공한 품목은 가져올 때와 같은 claimedAt으로 ack한다")
        void flushed_ackedWithSameClaimedAt() {
            givenClaim().willReturn(List.of("1"));
            given(allocationFlusher.flush("1")).willReturn(true);

            scheduler.syncToDb();

            ArgumentCaptor<Object> claimedAt = ArgumentCaptor.forClass(Object.class);
            verify(redisTemplate).execute(any(RedisScript.class), eq(CLAIM_KEYS), eq("100"), claimedAt.capture());
            verify(redisTemplate).execute(any(RedisScript.class), eq(ACK_KEYS), eq("1"), eq(claimedAt.getValue()));
        }

        @Test
        @DisplayName("DB 반영에 실패한 품목은 ack하지 않아 복구 대상으로 남는다")
        void flushFailed_notAcked() {
            givenClaim().willReturn(List.of("1"));
            given(allocationFlusher.flush("1")).willReturn(false);

            scheduler.syncToDb();

            verifyNotAcked("1");
        }

        @Test
        @DisplayName("한 품목에서 예외가 나도 나머지 품목은 계속 처리한다")
        void flushThrows_othersStillProcessed() {
            givenClaim().willReturn(List.of("1", "2"));
            given(allocationFlusher.flush("1")).willThrow(new IllegalStateException("boom"));
            given(allocationFlusher.flush("2")).willReturn(true);

            scheduler.syncToDb();

            verifyNotAcked("1");
            verifyAcked("2");
        }

        @Test
        @DisplayName("가져온 결과가 null이면 아무것도 처리하지 않는다")
        void nullClaim_doesNothing() {
            givenClaim().willReturn(null);

            scheduler.syncToDb();

            verifyNoInteractions(allocationFlusher);
        }

        @Test
        @DisplayName("Redis 장애로 가져오기에 실패해도 예외를 밖으로 던지지 않는다")
        void claimFails_doesNotThrow() {
            givenClaim().willThrow(new RedisConnectionFailureException("down"));

            assertThatCode(scheduler::syncToDb).doesNotThrowAnyException();
            verifyNoInteractions(allocationFlusher);
        }
    }

    @Nested
    @DisplayName("recoverTimedOutItems")
    class RecoverTimedOutItems {

        private BDDMockito.BDDMyOngoingStubbing<Set<String>> givenExpired() {
            given(redisTemplate.opsForZSet()).willReturn(zSetOps);
            return given(zSetOps.rangeByScore(eq("processing:items"), eq(Double.NEGATIVE_INFINITY), anyDouble(), eq(0L), eq(100L)));
        }

        @Test
        @DisplayName("30초 넘게 처리 중인 품목을 조회와 같은 cutoff로 모두 복구한다")
        void expiredItems_recoveredWithSameCutoff() {
            givenExpired().willReturn(new LinkedHashSet<>(List.of("1", "2")));

            long before = System.currentTimeMillis();
            scheduler.recoverTimedOutItems();
            long after = System.currentTimeMillis();

            ArgumentCaptor<Double> captor = ArgumentCaptor.forClass(Double.class);
            verify(zSetOps).rangeByScore(eq("processing:items"), eq(Double.NEGATIVE_INFINITY), captor.capture(), eq(0L), eq(100L));
            long cutoff = captor.getValue().longValue();
            assertThat(cutoff).isBetween(before - 30_000, after - 30_000);
            verify(redisTemplate).execute(any(RedisScript.class), eq(RECOVER_KEYS), eq("1"), eq(String.valueOf(cutoff)));
            verify(redisTemplate).execute(any(RedisScript.class), eq(RECOVER_KEYS), eq("2"), eq(String.valueOf(cutoff)));
        }

        @Test
        @DisplayName("조회 결과가 null이면 복구 스크립트를 실행하지 않는다")
        void nullResult_doesNothing() {
            givenExpired().willReturn(null);

            scheduler.recoverTimedOutItems();

            verify(redisTemplate, never()).execute(any(RedisScript.class), eq(RECOVER_KEYS), anyString(), anyString());
        }

        @Test
        @DisplayName("Redis 장애가 나도 예외를 밖으로 던지지 않는다")
        void redisFailure_doesNotThrow() {
            given(redisTemplate.opsForZSet()).willThrow(new RedisConnectionFailureException("down"));

            assertThatCode(scheduler::recoverTimedOutItems).doesNotThrowAnyException();
        }
    }
}
