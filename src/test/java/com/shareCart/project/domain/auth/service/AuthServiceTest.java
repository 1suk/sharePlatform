package com.shareCart.project.domain.auth.service;

import com.shareCart.project.domain.auth.model.dto.LoginDto;
import com.shareCart.project.domain.auth.model.dto.ReissueDto;
import com.shareCart.project.domain.user.model.mapper.UserMapper;
import com.shareCart.project.domain.user.model.vo.UserVO;
import com.shareCart.project.global.security.JwtTokenProvider;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.BeanUtils;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@DisplayName("AuthService")
@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    private static final String EMAIL = "user@test.com";
    private static final UserVO USER = UserVO.builder()
            .id(1L).email(EMAIL).name("홍길동").password("encoded-pw").role("ROLE_USER").build();

    @Mock UserMapper userMapper;
    @Mock PasswordEncoder passwordEncoder;
    @Mock JwtTokenProvider jwtTokenProvider;
    @Mock RefreshTokenService refreshTokenService;
    @InjectMocks AuthService authService;

    @Nested
    @DisplayName("login")
    class Login {

        private LoginDto.Request request(String password) {
            LoginDto.Request req = BeanUtils.instantiateClass(LoginDto.Request.class);
            ReflectionTestUtils.setField(req, "email", EMAIL);
            ReflectionTestUtils.setField(req, "password", password);
            return req;
        }

        @Test
        @DisplayName("존재하지 않는 이메일이면 예외가 발생한다")
        void unknownEmail_throws() {
            given(userMapper.findByEmail(EMAIL)).willReturn(null);

            assertThatThrownBy(() -> authService.login(request("pw")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("존재하지 않는 이메일입니다.");
        }

        @Test
        @DisplayName("비밀번호가 틀리면 예외가 발생하고 토큰을 발급하지 않는다")
        void wrongPassword_throws() {
            given(userMapper.findByEmail(EMAIL)).willReturn(USER);
            given(passwordEncoder.matches("wrong", "encoded-pw")).willReturn(false);

            assertThatThrownBy(() -> authService.login(request("wrong")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("비밀번호가 일치하지 않습니다.");
            verify(refreshTokenService, never()).save(anyString(), anyString());
        }

        @Test
        @DisplayName("성공하면 현재 토큰버전으로 액세스 토큰을 발급하고 리프레시 토큰을 저장한다")
        void success_issuesTokensAndSavesRefresh() {
            given(userMapper.findByEmail(EMAIL)).willReturn(USER);
            given(passwordEncoder.matches("pw", "encoded-pw")).willReturn(true);
            given(refreshTokenService.getTokenVersion(EMAIL)).willReturn(2L);
            given(jwtTokenProvider.generateAccessToken(EMAIL, "ROLE_USER", 2L)).willReturn("access");
            given(jwtTokenProvider.generateRefreshToken(EMAIL)).willReturn("refresh");

            LoginDto.Response res = authService.login(request("pw"));

            assertThat(res.getAccessToken()).isEqualTo("access");
            assertThat(res.getRefreshToken()).isEqualTo("refresh");
            assertThat(res.getUserId()).isEqualTo(1L);
            verify(refreshTokenService).save(EMAIL, "refresh");
        }
    }

    @Nested
    @DisplayName("reissue")
    class Reissue {

        private ReissueDto.Request request() {
            ReissueDto.Request req = new ReissueDto.Request();
            ReflectionTestUtils.setField(req, "refreshToken", "refresh");
            return req;
        }

        private void givenValidJwt() {
            Claims claims = mock(Claims.class);
            given(claims.getSubject()).willReturn(EMAIL);
            given(jwtTokenProvider.validateToken("refresh")).willReturn(Optional.of(claims));
        }

        @Test
        @DisplayName("서명이 잘못됐거나 만료된 토큰이면 예외가 발생한다")
        void invalidJwt_throws() {
            given(jwtTokenProvider.validateToken("refresh")).willReturn(Optional.empty());

            assertThatThrownBy(() -> authService.reissue(request()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("유효하지 않거나 만료된 refresh token입니다.");
        }

        @Test
        @DisplayName("저장된 리프레시 토큰과 다르면(로그아웃·재로그인 후 등) 예외가 발생하고 토큰을 발급하지 않는다")
        void storedTokenMismatch_throws() {
            givenValidJwt();
            given(refreshTokenService.validate(EMAIL, "refresh")).willReturn(false);

            assertThatThrownBy(() -> authService.reissue(request()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("일치하지 않는 refresh token 입니다");
            verify(jwtTokenProvider, never()).generateAccessToken(any(), any(), anyLong());
        }

        @Test
        @DisplayName("토큰은 맞지만 사용자가 없으면 예외가 발생한다")
        void unknownUser_throws() {
            givenValidJwt();
            given(refreshTokenService.validate(EMAIL, "refresh")).willReturn(true);
            given(userMapper.findByEmail(EMAIL)).willReturn(null);

            assertThatThrownBy(() -> authService.reissue(request()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("존재하지 않는 사용자입니다.");
        }

        @Test
        @DisplayName("성공하면 현재 토큰버전으로 새 액세스 토큰을 발급한다")
        void success_issuesAccessTokenWithCurrentVersion() {
            givenValidJwt();
            given(refreshTokenService.validate(EMAIL, "refresh")).willReturn(true);
            given(userMapper.findByEmail(EMAIL)).willReturn(USER);
            given(refreshTokenService.getTokenVersion(EMAIL)).willReturn(4L);
            given(jwtTokenProvider.generateAccessToken(EMAIL, "ROLE_USER", 4L)).willReturn("new-access");

            assertThat(authService.reissue(request()).getAccessToken()).isEqualTo("new-access");
        }
    }

    @Test
    @DisplayName("logout: 토큰버전을 올려 기존 액세스 토큰을 무효화한 뒤 리프레시 토큰을 삭제한다")
    void logout_increasesVersionThenDeletesRefresh() {
        authService.logout(EMAIL);

        InOrder order = inOrder(refreshTokenService);
        order.verify(refreshTokenService).increaseTokenVersion(EMAIL);
        order.verify(refreshTokenService).delete(EMAIL);
    }
}
