package com.shareCart.project.domain.room.service;

import com.shareCart.project.domain.room.model.mapper.ParticipantItemMapper;
import com.shareCart.project.domain.room.model.mapper.RoomItemMapper;
import com.shareCart.project.domain.room.model.mapper.RoomMapper;
import com.shareCart.project.domain.room.model.vo.ParticipantItemVO;
import com.shareCart.project.domain.room.model.vo.RoomItemVO;
import com.shareCart.project.domain.room.model.mapper.RoomParticipantMapper;
import com.shareCart.project.domain.room.model.vo.RoomParticipantVO;
import com.shareCart.project.domain.room.model.vo.RoomVO;
import com.shareCart.project.domain.user.model.mapper.UserMapper;
import com.shareCart.project.domain.user.model.vo.UserVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.BDDMockito;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@DisplayName("RoomParticipantServiceImpl")
@ExtendWith(MockitoExtension.class)
class RoomParticipantServiceImplTest {

    private static final Long ROOM_ID = 1L;
    private static final Long USER_ID = 10L;
    private static final String EMAIL = "user@test.com";

    @Mock UserMapper userMapper;
    @Mock RoomParticipantMapper roomParticipantMapper;
    @Mock RoomMapper roomMapper;
    @Mock RoomItemMapper roomItemMapper;
    @Mock StringRedisTemplate redisTemplate;
    @Mock DefaultRedisScript<Long> allocScript;
    @Mock DefaultRedisScript<Long> restoreAllocScript;
    @Mock ParticipantItemMapper participantItemMapper;
    @Mock ZSetOperations<String, String> zSetOps;
    RoomParticipantServiceImpl service;

    // 같은 타입의 스크립트가 2개라 @InjectMocks로는 구분해서 주입되지 않는다
    @BeforeEach
    void setUp() {
        service = new RoomParticipantServiceImpl(userMapper, roomParticipantMapper, roomMapper,
                participantItemMapper, roomItemMapper, allocScript, restoreAllocScript, redisTemplate);
    }

    @Nested
    @DisplayName("allocateItem")
    class AllocateItem {

        private static final Long PARTICIPANT_ID = 100L;
        private static final Long ITEM_ID = 7L;
        private static final String REQUEST_ID = "req-1";
        // step 2 × stepQty 3 = delta 6, totalQty 30 → Lua 인자
        private static final int STEP = 2;
        private static final List<String> KEYS = List.of("dedup:7:100:req-1", "zset:7", "total:7", "dirty:items");

        private void givenParticipant() {
            given(userMapper.findByEmail(EMAIL)).willReturn(UserVO.builder().id(USER_ID).email(EMAIL).build());
            given(roomParticipantMapper.findByRoomIdAndUserId(ROOM_ID, USER_ID))
                    .willReturn(RoomParticipantVO.builder().id(PARTICIPANT_ID).build());
        }

        private void givenItemInRoom(Long roomId) {
            givenParticipant();
            given(roomItemMapper.findRoomItemById(ITEM_ID))
                    .willReturn(RoomItemVO.builder().id(ITEM_ID).roomId(roomId).stepQty(3).totalQty(30).build());
        }

        private BDDMockito.BDDMyOngoingStubbing<Long> givenLuaCall() {
            givenItemInRoom(ROOM_ID);
            given(redisTemplate.hasKey("zset:7")).willReturn(true); // 복원 로직 건너뜀
            return given(redisTemplate.execute(allocScript, KEYS, REQUEST_ID, "100", "6", "30", "7"));
        }

        private void allocate() {
            service.allocateItem(ROOM_ID, EMAIL, ITEM_ID, REQUEST_ID, STEP);
        }

        @Test
        @DisplayName("Lua가 성공(1)하면 예외 없이 끝나고, delta는 step × stepQty로 전달된다")
        void success_passesDeltaToLua() {
            givenLuaCall().willReturn(1L);

            assertThatCode(this::allocate).doesNotThrowAnyException();
            verify(redisTemplate).execute(allocScript, KEYS, REQUEST_ID, "100", "6", "30", "7");
        }

        @Test
        @DisplayName("중복 요청(-1)이면 예외 없이 무시한다 (멱등)")
        void duplicateRequest_isIgnored() {
            givenLuaCall().willReturn(-1L);

            assertThatCode(this::allocate).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("본인 수량 부족(-2)이면 예외가 발생한다")
        void notEnoughQty_throws() {
            givenLuaCall().willReturn(-2L);

            assertThatThrownBy(this::allocate)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("본인 할당 수량이 부족합니다.");
        }

        @Test
        @DisplayName("총량 초과(-3)면 예외가 발생한다")
        void overCap_throws() {
            givenLuaCall().willReturn(-3L);

            assertThatThrownBy(this::allocate)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("남은 수량을 초과했습니다.");
        }

        @Test
        @DisplayName("Lua 결과가 null이면 처리 오류 예외가 발생한다")
        void nullResult_throws() {
            givenLuaCall().willReturn(null);

            assertThatThrownBy(this::allocate)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("할당 처리 중 오류가 발생했습니다.");
        }

        @Test
        @DisplayName("Redis 연결 실패는 사용자용 '일시적 장애' 메시지로 바꾼다")
        void redisConnectionFailure_throwsFriendlyMessage() {
            givenLuaCall().willThrow(new RedisConnectionFailureException("down"));

            assertThatThrownBy(this::allocate)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageStartingWith("일시적으로 서비스를 이용할 수 없습니다.");
        }

        @Test
        @DisplayName("복원 단계에서 Redis 연결이 실패해도 '일시적 장애' 메시지로 바꾼다")
        void redisDownDuringRestore_throwsFriendlyMessage() {
            givenItemInRoom(ROOM_ID);
            given(redisTemplate.hasKey("zset:7")).willThrow(new RedisConnectionFailureException("down"));

            assertThatThrownBy(this::allocate)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageStartingWith("일시적으로 서비스를 이용할 수 없습니다.");
        }

        @Test
        @DisplayName("Redis에 할당 데이터가 없으면 DB 값과 합계로 복원한 뒤 할당한다")
        void missingZset_restoredFromDbBeforeAllocation() {
            givenLuaCall().willReturn(1L);
            given(redisTemplate.hasKey("zset:7")).willReturn(false);
            given(participantItemMapper.findByItemId(ITEM_ID)).willReturn(List.of(
                    ParticipantItemVO.builder().participantId(100L).allocQuantity(3).build(),
                    ParticipantItemVO.builder().participantId(101L).allocQuantity(6).build()));
            given(redisTemplate.opsForZSet()).willReturn(zSetOps);
            given(redisTemplate.execute(eq(restoreAllocScript), any(), eq("9"))).willReturn(1L);

            allocate();

            ArgumentCaptor<String> tempKey = ArgumentCaptor.forClass(String.class);
            verify(zSetOps).add(tempKey.capture(), eq("100"), eq(3.0));
            String temp = tempKey.getValue();
            assertThat(temp).startsWith("zset:7:restoring:");
            verify(zSetOps).add(temp, "101", 6.0);
            verify(redisTemplate).expire(temp, Duration.ofMinutes(5));
            InOrder order = inOrder(redisTemplate);
            order.verify(redisTemplate).execute(restoreAllocScript, List.of(temp, "zset:7", "total:7"), "9");
            order.verify(redisTemplate).execute(allocScript, KEYS, REQUEST_ID, "100", "6", "30", "7");
        }

        @Test
        @DisplayName("DB에도 할당 내역이 없으면 복원하지 않고 할당한다")
        void missingZsetAndEmptyDb_skipsRestore() {
            givenLuaCall().willReturn(1L);
            given(redisTemplate.hasKey("zset:7")).willReturn(false);
            given(participantItemMapper.findByItemId(ITEM_ID)).willReturn(List.of());

            allocate();

            verify(redisTemplate, never()).execute(eq(restoreAllocScript), any(), anyString());
            verify(redisTemplate).execute(allocScript, KEYS, REQUEST_ID, "100", "6", "30", "7");
        }

        @Test
        @DisplayName("락을 얻은 뒤 다른 요청이 이미 복원했으면 DB를 조회하지 않는다")
        void restoredWhileWaitingForLock_skipsRestore() {
            givenLuaCall().willReturn(1L);
            given(redisTemplate.hasKey("zset:7")).willReturn(false, true);

            allocate();

            verifyNoInteractions(participantItemMapper);
        }

        @Test
        @DisplayName("Redis OOM 오류는 사용자용 '요청 과다' 메시지로 바꾼다")
        void redisOom_throwsFriendlyMessage() {
            givenLuaCall().willThrow(new RedisSystemException("OOM command not allowed", null));

            assertThatThrownBy(this::allocate)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageStartingWith("일시적으로 요청이 많아 처리할 수 없습니다.");
        }

        @Test
        @DisplayName("존재하지 않는 사용자면 예외가 발생한다")
        void unknownUser_throws() {
            given(userMapper.findByEmail(EMAIL)).willReturn(null);

            assertThatThrownBy(this::allocate)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("존재하지 않는 사용자입니다.");
        }

        @Test
        @DisplayName("방에 참여하지 않은 사용자면 예외가 발생하고 Lua를 실행하지 않는다")
        void notParticipant_throws() {
            given(userMapper.findByEmail(EMAIL)).willReturn(UserVO.builder().id(USER_ID).email(EMAIL).build());
            given(roomParticipantMapper.findByRoomIdAndUserId(ROOM_ID, USER_ID)).willReturn(null);

            assertThatThrownBy(this::allocate)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("이 방에 참여하지 않은 사용자입니다.");
            verifyNoInteractions(redisTemplate);
        }

        @Test
        @DisplayName("다른 방의 품목이면 예외가 발생하고 Lua를 실행하지 않는다")
        void itemOfOtherRoom_throws() {
            givenItemInRoom(999L);

            assertThatThrownBy(this::allocate)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("존재하지 않는 품목입니다");
            verifyNoInteractions(redisTemplate);
        }

        @Test
        @DisplayName("존재하지 않는 품목이면 예외가 발생한다")
        void unknownItem_throws() {
            givenParticipant();
            given(roomItemMapper.findRoomItemById(ITEM_ID)).willReturn(null);

            assertThatThrownBy(this::allocate)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("존재하지 않는 품목입니다");
        }
    }

    @Nested
    @DisplayName("joinRoom")
    class JoinRoom {

        private void givenUser() {
            given(userMapper.findByEmail(EMAIL)).willReturn(UserVO.builder().id(USER_ID).email(EMAIL).build());
        }

        private void givenRoomJoinable() {
            givenUser();
            given(roomParticipantMapper.findByRoomIdAndUserId(ROOM_ID, USER_ID)).willReturn(null);
            given(roomMapper.findRoomById(ROOM_ID)).willReturn(RoomVO.builder().id(ROOM_ID).build());
        }

        @Test
        @DisplayName("정상 참여 시 인원을 늘리고 MEMBER로 참여자를 등록한다")
        void success_insertsMember() {
            givenRoomJoinable();
            given(roomMapper.increaseParticipants(ROOM_ID)).willReturn(1);

            service.joinRoom(ROOM_ID, EMAIL);

            ArgumentCaptor<RoomParticipantVO> captor = ArgumentCaptor.forClass(RoomParticipantVO.class);
            verify(roomParticipantMapper).insertParticipant(captor.capture());
            assertThat(captor.getValue())
                    .extracting(RoomParticipantVO::getRoomId, RoomParticipantVO::getUserId, RoomParticipantVO::getRole)
                    .containsExactly(ROOM_ID, USER_ID, "MEMBER");
        }

        @Test
        @DisplayName("존재하지 않는 사용자면 예외가 발생하고 방을 조회하지 않는다")
        void unknownUser_throws() {
            given(userMapper.findByEmail(EMAIL)).willReturn(null);

            assertThatThrownBy(() -> service.joinRoom(ROOM_ID, EMAIL))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("존재하지 않는 사용자입니다.");
            verify(roomMapper, never()).increaseParticipants(anyLong());
        }

        @Test
        @DisplayName("이미 참여한 방이면 예외가 발생하고 인원을 늘리지 않는다")
        void alreadyJoined_throws() {
            givenUser();
            given(roomParticipantMapper.findByRoomIdAndUserId(ROOM_ID, USER_ID))
                    .willReturn(RoomParticipantVO.builder().id(99L).build());

            assertThatThrownBy(() -> service.joinRoom(ROOM_ID, EMAIL))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("이미 참여한 방입니다.");
            verify(roomMapper, never()).increaseParticipants(anyLong());
        }

        @Test
        @DisplayName("존재하지 않는 방이면 예외가 발생하고 인원을 늘리지 않는다")
        void unknownRoom_throws() {
            givenUser();
            given(roomParticipantMapper.findByRoomIdAndUserId(ROOM_ID, USER_ID)).willReturn(null);
            given(roomMapper.findRoomById(ROOM_ID)).willReturn(null);

            assertThatThrownBy(() -> service.joinRoom(ROOM_ID, EMAIL))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("존재하지 않는 방입니다.");
            verify(roomMapper, never()).increaseParticipants(anyLong());
        }

        @Test
        @DisplayName("정원이 가득 차 인원 증가가 0건이면 예외가 발생하고 참여자를 등록하지 않는다")
        void roomFull_throws() {
            givenRoomJoinable();
            given(roomMapper.increaseParticipants(ROOM_ID)).willReturn(0);

            assertThatThrownBy(() -> service.joinRoom(ROOM_ID, EMAIL))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("정원이 가득찬 방입니다");
            verify(roomParticipantMapper, never()).insertParticipant(any());
        }

        @Test
        @DisplayName("동시 요청으로 참여자 등록이 중복 키 위반이면 '이미 참여한 방' 예외로 바꾼다")
        void concurrentDuplicateInsert_throwsAlreadyJoined() {
            givenRoomJoinable();
            given(roomMapper.increaseParticipants(ROOM_ID)).willReturn(1);
            willThrow(new DataIntegrityViolationException("duplicate"))
                    .given(roomParticipantMapper).insertParticipant(any());

            assertThatThrownBy(() -> service.joinRoom(ROOM_ID, EMAIL))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("이미 참여한 방입니다.");
        }
    }
}
