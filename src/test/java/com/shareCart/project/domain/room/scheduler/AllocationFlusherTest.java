package com.shareCart.project.domain.room.scheduler;

import com.shareCart.project.domain.room.model.mapper.ParticipantItemMapper;
import com.shareCart.project.domain.room.model.vo.ParticipantItemVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@DisplayName("AllocationFlusher")
@ExtendWith(MockitoExtension.class)
class AllocationFlusherTest {

    @Mock StringRedisTemplate redisTemplate;
    @Mock ZSetOperations<String, String> zSetOps;
    @Mock ParticipantItemMapper participantItemMapper;
    @InjectMocks AllocationFlusher flusher;

    private void givenZset(String itemId, Set<TypedTuple<String>> entries) {
        given(redisTemplate.opsForZSet()).willReturn(zSetOps);
        given(zSetOps.rangeWithScores("zset:" + itemId, 0, -1)).willReturn(entries);
    }

    @SuppressWarnings("unchecked")
    private List<ParticipantItemVO> capturedBatch() {
        ArgumentCaptor<List<ParticipantItemVO>> captor = ArgumentCaptor.forClass(List.class);
        verify(participantItemMapper).upsertAllocationBatch(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("itemId가 숫자가 아니면 Redis·DB를 건드리지 않고 처리 완료(true)로 본다")
    void invalidItemId_skipsAndReturnsTrue() {
        assertThat(flusher.flush("abc")).isTrue();

        verifyNoInteractions(redisTemplate, participantItemMapper);
    }

    @Test
    @DisplayName("Redis에 할당 내역이 없으면 DB에 쓰지 않고 true를 반환한다")
    void emptyZset_returnsTrueWithoutDbWrite() {
        givenZset("1", Set.of());

        assertThat(flusher.flush("1")).isTrue();
        verifyNoInteractions(participantItemMapper);
    }

    @Test
    @DisplayName("할당 내역을 참여자별 VO로 변환해 한 번에 upsert한다")
    void validEntries_upsertedAsBatch() {
        Set<TypedTuple<String>> entries = new LinkedHashSet<>(List.of(
                TypedTuple.of("11", 3.0),
                TypedTuple.of("12", 0.0)));
        givenZset("1", entries);

        assertThat(flusher.flush("1")).isTrue();

        assertThat(capturedBatch())
                .extracting(ParticipantItemVO::getParticipantId, ParticipantItemVO::getItemId, ParticipantItemVO::getAllocQuantity)
                .containsExactly(tuple(11L, 1L, 3), tuple(12L, 1L, 0));
    }

    @Test
    @DisplayName("participantId가 잘못된 항목만 건너뛰고 나머지는 upsert한다")
    void invalidEntry_skippedOthersUpserted() {
        Set<TypedTuple<String>> entries = new LinkedHashSet<>(List.of(
                TypedTuple.of("bad", 1.0),
                TypedTuple.of("11", 2.0)));
        givenZset("1", entries);

        assertThat(flusher.flush("1")).isTrue();

        assertThat(capturedBatch())
                .extracting(ParticipantItemVO::getParticipantId)
                .containsExactly(11L);
    }

    @Test
    @DisplayName("DB upsert가 실패하면 false를 반환해 재시도 대상으로 남긴다")
    void dbFailure_returnsFalse() {
        givenZset("1", Set.of(TypedTuple.of("11", 1.0)));
        willThrow(new QueryTimeoutException("db down"))
                .given(participantItemMapper).upsertAllocationBatch(any());

        assertThat(flusher.flush("1")).isFalse();
    }
}
