package com.shareCart.project.domain.room.service;

import com.shareCart.project.domain.room.model.dto.RoomDto;
import com.shareCart.project.domain.room.model.mapper.RoomItemMapper;
import com.shareCart.project.domain.room.model.mapper.RoomMapper;
import com.shareCart.project.domain.room.model.mapper.RoomParticipantMapper;
import com.shareCart.project.domain.room.model.vo.RoomList;
import com.shareCart.project.domain.room.model.vo.RoomParticipantVO;
import com.shareCart.project.domain.room.model.vo.RoomVO;
import com.shareCart.project.domain.user.model.mapper.UserMapper;
import com.shareCart.project.domain.user.model.vo.UserVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@DisplayName("RoomServiceImpl")
@ExtendWith(MockitoExtension.class)
class RoomServiceImplTest {

    private static final Long USER_ID = 10L;
    private static final Long TOWN_ID = 5L;
    private static final String EMAIL = "user@test.com";

    @Mock RoomMapper roomMapper;
    @Mock UserMapper userMapper;
    @Mock RoomParticipantMapper roomParticipantMapper;
    @Mock RoomItemMapper roomItemMapper;
    @InjectMocks RoomServiceImpl service;

    private void givenUser() {
        given(userMapper.findByEmail(EMAIL))
                .willReturn(UserVO.builder().id(USER_ID).townId(TOWN_ID).email(EMAIL).build());
    }

    @Nested
    @DisplayName("createRoom")
    class CreateRoom {

        private static final Long ROOM_ID = 1L;
        private static final LocalDateTime MEET_AT = LocalDateTime.of(2030, 1, 1, 12, 0);

        private RoomDto.Create request(List<RoomDto.Item> items) {
            return new RoomDto.Create(null, TOWN_ID, "마트", "정문", MEET_AT, items);
        }

        private void givenGeneratedRoomId() {
            willAnswer(inv -> {
                inv.<RoomVO>getArgument(0).setId(ROOM_ID);
                return null;
            }).given(roomMapper).insertRoom(any());
        }

        private void verifyHostRegistered() {
            ArgumentCaptor<RoomParticipantVO> captor = ArgumentCaptor.forClass(RoomParticipantVO.class);
            verify(roomParticipantMapper).insertParticipant(captor.capture());
            assertThat(captor.getValue())
                    .extracting(RoomParticipantVO::getRoomId, RoomParticipantVO::getUserId, RoomParticipantVO::getRole)
                    .containsExactly(ROOM_ID, USER_ID, "HOST");
        }

        @Test
        @DisplayName("방과 품목을 저장하고 생성자를 HOST로 등록한다")
        void success_insertsRoomItemsAndHost() {
            givenUser();
            givenGeneratedRoomId();
            List<RoomDto.Item> items = List.of(new RoomDto.Item("우유"));

            service.createRoom(EMAIL, request(items));

            ArgumentCaptor<RoomVO> captor = ArgumentCaptor.forClass(RoomVO.class);
            verify(roomMapper).insertRoom(captor.capture());
            assertThat(captor.getValue())
                    .extracting(RoomVO::getTownId, RoomVO::getHostId, RoomVO::getMarketName, RoomVO::getMeetPlace, RoomVO::getMeetAt)
                    .containsExactly(TOWN_ID, USER_ID, "마트", "정문", MEET_AT);
            verify(roomMapper).insertRoomItems(ROOM_ID, items);
            verifyHostRegistered();
        }

        @ParameterizedTest
        @NullAndEmptySource
        @DisplayName("품목이 없으면 품목 저장을 건너뛰고 HOST는 등록한다")
        void noItems_skipsItemInsert(List<RoomDto.Item> items) {
            givenUser();
            givenGeneratedRoomId();

            service.createRoom(EMAIL, request(items));

            verify(roomMapper, never()).insertRoomItems(any(), any());
            verifyHostRegistered();
        }

        @Test
        @DisplayName("존재하지 않는 사용자면 예외가 발생하고 아무것도 저장하지 않는다")
        void unknownUser_throws() {
            assertThatThrownBy(() -> service.createRoom(EMAIL, request(null)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("존재하지 않는 사용자입니다.");

            verifyNoInteractions(roomMapper, roomParticipantMapper);
        }
    }

    @Nested
    @DisplayName("getRoomList")
    class GetRoomList {

        private RoomList room(Long id, LocalDateTime meetAt, int current, int max) {
            return RoomList.builder().id(id).marketName("마트" + id).meetPlace("정문").meetAt(meetAt)
                    .currentParticipants(current).maxParticipants(max).build();
        }

        @Test
        @DisplayName("존재하지 않는 사용자면 예외가 발생하고 방을 조회하지 않는다")
        void unknownUser_throws() {
            assertThatThrownBy(() -> service.getRoomList(EMAIL))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("존재하지 않는 사용자입니다.");

            verifyNoInteractions(roomMapper);
        }

        @Test
        @DisplayName("동네에 방이 없으면 품목을 조회하지 않고 빈 목록을 반환한다")
        void noRooms_returnsEmpty() {
            givenUser();
            given(roomMapper.findRoomsByTownId(TOWN_ID)).willReturn(List.of());

            assertThat(service.getRoomList(EMAIL)).isEmpty();
            verifyNoInteractions(roomItemMapper);
        }

        @Test
        @DisplayName("품목을 방별로 묶어 앞에서 3개까지만 보여주고, 품목이 없는 방은 빈 목록이다")
        void items_groupedByRoomAndLimitedToThree() {
            LocalDateTime meetAt = LocalDateTime.now().plusHours(2);
            givenUser();
            given(roomMapper.findRoomsByTownId(TOWN_ID))
                    .willReturn(List.of(room(1L, meetAt, 1, 4), room(2L, meetAt, 2, 5), room(3L, meetAt, 1, 4)));
            given(roomItemMapper.findItemNamesByRoomIds(List.of(1L, 2L, 3L))).willReturn(List.of(
                    new RoomDto.ItemSummary(1L, "우유"),
                    new RoomDto.ItemSummary(2L, "사과"),
                    new RoomDto.ItemSummary(1L, "계란"),
                    new RoomDto.ItemSummary(1L, "빵"),
                    new RoomDto.ItemSummary(1L, "물")));

            List<RoomDto.Summary> result = service.getRoomList(EMAIL);

            assertThat(result)
                    .extracting(RoomDto.Summary::getRoomId, RoomDto.Summary::getItemNames)
                    .containsExactly(
                            tuple(1L, List.of("우유", "계란", "빵")),
                            tuple(2L, List.of("사과")),
                            tuple(3L, List.of()));
            assertThat(result.get(1))
                    .extracting(RoomDto.Summary::getMarketName, RoomDto.Summary::getMeetPlace, RoomDto.Summary::getMeetAt,
                            RoomDto.Summary::getCurrentParticipants, RoomDto.Summary::getMaxParticipants)
                    .containsExactly("마트2", "정문", meetAt, 2, 5);
        }

        @ParameterizedTest(name = "{0}분 뒤, {1}/{2}명 → {3}")
        @CsvSource({
                "-60, 1, 4, 마감",
                "-60, 4, 4, 마감",
                "10, 4, 4, 모집완료",
                "10, 1, 4, 마감임박",
                "120, 1, 4, 모집중"
        })
        @DisplayName("상태는 마감 > 모집완료 > 마감임박(30분 이내) > 모집중 순으로 정해진다")
        void status_byMeetTimeAndCapacity(long minutesFromNow, int current, int max, String expected) {
            givenUser();
            given(roomMapper.findRoomsByTownId(TOWN_ID))
                    .willReturn(List.of(room(1L, LocalDateTime.now().plusMinutes(minutesFromNow), current, max)));
            given(roomItemMapper.findItemNamesByRoomIds(List.of(1L))).willReturn(List.of());

            assertThat(service.getRoomList(EMAIL)).extracting(RoomDto.Summary::getStatus).containsExactly(expected);
        }
    }
}
