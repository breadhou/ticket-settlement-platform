package com.ticket.user.service;

import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.security.JwtUtils;
import com.ticket.user.config.UserProperties;
import com.ticket.user.dto.LoginRequest;
import com.ticket.user.dto.LoginResponse;
import com.ticket.user.dto.RegisterRequest;
import com.ticket.user.entity.UserEntity;
import com.ticket.user.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    private static final String SECRET = "ticket-settlement-platform-jwt-secret-key-2026-hs256";

    @Mock
    private UserMapper userMapper;

    private PasswordEncoder passwordEncoder;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        passwordEncoder = new BCryptPasswordEncoder();
        UserProperties props = new UserProperties();
        props.getJwt().setSecret(SECRET);
        props.getJwt().setExpireSeconds(7200L);
        authService = new AuthService(userMapper, passwordEncoder, new SnowflakeIdGenerator(1, 1), props);
    }

    @Test
    void loginSuccessIssuesValidJwt() {
        UserEntity user = UserEntity.builder()
                .userId(10001L)
                .phone("13800000001")
                .passwordHash(passwordEncoder.encode("secret"))
                .nickname("演示用户A")
                .status(1)
                .build();
        when(userMapper.selectOne(any())).thenReturn(user);

        LoginResponse resp = authService.login(new LoginRequest("13800000001", "secret"));

        assertEquals(10001L, resp.getUserId());
        assertEquals("13800000001", resp.getPhone());
        assertEquals(7200L, resp.getExpiresInSeconds());
        JwtUtils.JwtClaims claims = JwtUtils.parseToken(resp.getAccessToken(), SECRET);
        assertEquals(10001L, claims.userId());
        assertEquals("13800000001", claims.phone());
    }

    @Test
    void loginWithWrongPasswordThrowsInvalidCredentials() {
        UserEntity user = UserEntity.builder()
                .userId(10001L)
                .phone("13800000001")
                .passwordHash(passwordEncoder.encode("secret"))
                .status(1)
                .build();
        when(userMapper.selectOne(any())).thenReturn(user);

        BizException ex = assertThrows(BizException.class,
                () -> authService.login(new LoginRequest("13800000001", "wrong-pass")));
        assertEquals(ErrorCode.INVALID_CREDENTIALS, ex.getErrorCode());
    }

    @Test
    void loginWithBannedUserThrowsForbidden() {
        UserEntity banned = UserEntity.builder()
                .userId(10009L)
                .phone("13800000009")
                .passwordHash(passwordEncoder.encode("secret"))
                .status(0)
                .build();
        when(userMapper.selectOne(any())).thenReturn(banned);

        BizException ex = assertThrows(BizException.class,
                () -> authService.login(new LoginRequest("13800000009", "secret")));
        assertEquals(ErrorCode.FORBIDDEN, ex.getErrorCode());
    }

    @Test
    void registerHashesPasswordWithBcryptAndIssuesJwt() {
        when(userMapper.selectOne(any())).thenReturn(null);
        when(userMapper.insert(any(UserEntity.class))).thenReturn(1);

        LoginResponse resp = authService.register(new RegisterRequest("13900000001", "Passw0rd!", "新用户"));

        ArgumentCaptor<UserEntity> captor = ArgumentCaptor.forClass(UserEntity.class);
        verify(userMapper).insert(captor.capture());
        UserEntity saved = captor.getValue();

        assertNotEquals("Passw0rd!", saved.getPasswordHash());
        assertTrue(passwordEncoder.matches("Passw0rd!", saved.getPasswordHash()));
        assertEquals(saved.getUserId(), resp.getUserId());
        assertEquals(1, saved.getStatus());

        JwtUtils.JwtClaims claims = JwtUtils.parseToken(resp.getAccessToken(), SECRET);
        assertEquals(saved.getUserId(), claims.userId());
    }

    @Test
    void registerDuplicatePhoneThrowsAlreadyExists() {
        when(userMapper.selectOne(any())).thenReturn(UserEntity.builder().userId(10001L).build());

        BizException ex = assertThrows(BizException.class,
                () -> authService.register(new RegisterRequest("13800000001", "Passw0rd!", "重复")));
        assertEquals(ErrorCode.USER_ALREADY_EXISTS, ex.getErrorCode());
        verify(userMapper, never()).insert(any(UserEntity.class));
    }

    @Test
    void seedPasswordHashMatchesSecretRegressionGuard() {
        // Guard against BUG-02: init.sql & seed_loadtest_users.sql BCrypt hash for password "secret"
        String seedHash = "$2a$10$Xnve7UF4ZgxX.dzDemLDquR3JkgItrNILYy/1eYMoMnE8e7CwjE0e";
        assertTrue(passwordEncoder.matches("secret", seedHash));
        assertFalse(passwordEncoder.matches("wrong", seedHash));
    }
}
