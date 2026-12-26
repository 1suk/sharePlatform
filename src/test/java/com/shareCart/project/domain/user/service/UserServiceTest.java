package com.shareCart.project.domain.user.service;

import com.shareCart.project.domain.town.model.dto.TownDto;
import com.shareCart.project.domain.town.model.mapper.TownMapper;
import com.shareCart.project.domain.town.model.vo.TownVO;
import com.shareCart.project.domain.user.model.dto.SignupDto;
import com.shareCart.project.domain.user.model.mapper.UserMapper;
import com.shareCart.project.domain.user.model.vo.UserVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@DisplayName("UserService")
@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    private static final String EMAIL = "user@test.com";
    private static final String REGION_ID = "1168010100";

    @Mock UserMapper userMapper;
    @Mock TownMapper townMapper;
    @Mock PasswordEncoder passwordEncoder;
    @InjectMocks UserService userService;

    private SignupDto.Request request;

    @BeforeEach
    void setUp() {
        TownDto town = BeanUtils.instantiateClass(TownDto.class);
        ReflectionTestUtils.setField(town, "regionId", REGION_ID);
        ReflectionTestUtils.setField(town, "townName", "역삼동");

        request = BeanUtils.instantiateClass(SignupDto.Request.class);
        ReflectionTestUtils.setField(request, "email", EMAIL);
        ReflectionTestUtils.setField(request, "password", "raw-pw");
        ReflectionTestUtils.setField(request, "name", "홍길동");
        ReflectionTestUtils.setField(request, "town", town);
    }

    private UserVO insertedUser() {
        ArgumentCaptor<UserVO> captor = ArgumentCaptor.forClass(UserVO.class);
        verify(userMapper).insertUser(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("이미 가입된 이메일이면 예외가 발생하고 사용자를 등록하지 않는다")
    void duplicateEmail_throws() {
        given(userMapper.findByEmail(EMAIL)).willReturn(UserVO.builder().id(1L).build());

        assertThatThrownBy(() -> userService.signup(request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("이미 가입된 이메일입니다");
        verify(userMapper, never()).insertUser(any());
    }

    @Test
    @DisplayName("이미 있는 동네면 새로 만들지 않고 그 동네로 가입하며, 비밀번호는 암호화해 저장한다")
    void existingTown_reused_andPasswordEncoded() {
        given(townMapper.findTownByRegionId(REGION_ID)).willReturn(TownVO.builder().id(5L).build());
        given(passwordEncoder.encode("raw-pw")).willReturn("encoded-pw");

        userService.signup(request);

        verify(townMapper, never()).insertTown(any());
        UserVO saved = insertedUser();
        assertThat(saved.getTownId()).isEqualTo(5L);
        assertThat(saved.getPassword()).isEqualTo("encoded-pw");
    }

    @Test
    @DisplayName("없는 동네면 새로 등록하고 생성된 동네 id로 가입한다")
    void newTown_inserted() {
        given(townMapper.findTownByRegionId(REGION_ID)).willReturn(null);
        willAnswer(inv -> { inv.<TownVO>getArgument(0).setId(9L); return 1; })
                .given(townMapper).insertTown(any());

        userService.signup(request);

        assertThat(insertedUser().getTownId()).isEqualTo(9L);
    }

    @Test
    @DisplayName("동시 가입으로 동네 등록이 중복 키 위반이면 다시 조회한 동네 id로 가입한다")
    void concurrentTownInsert_fallsBackToLookup() {
        given(townMapper.findTownByRegionId(REGION_ID))
                .willReturn(null)
                .willReturn(TownVO.builder().id(7L).build());
        willThrow(new DuplicateKeyException("dup")).given(townMapper).insertTown(any());

        userService.signup(request);

        assertThat(insertedUser().getTownId()).isEqualTo(7L);
    }
}
