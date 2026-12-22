package com.ticket.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * User authentication and registration service using BCrypt and HS256 JWT.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private static final int USER_STATUS_NORMAL = 1;

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final UserProperties userProperties;

    public LoginResponse login(LoginRequest request) {
        UserEntity user = userMapper.selectOne(new LambdaQueryWrapper<UserEntity>()
                .eq(UserEntity::getPhone, request.getPhone().trim()));
        if (user == null || !passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            throw new BizException(ErrorCode.INVALID_CREDENTIALS);
        }
        if (user.getStatus() == null || user.getStatus() != USER_STATUS_NORMAL) {
            throw new BizException(ErrorCode.FORBIDDEN, "账户已被风控封禁");
        }
        return buildLoginResponse(user);
    }

    public LoginResponse register(RegisterRequest request) {
        String phone = request.getPhone().trim();
        UserEntity existing = userMapper.selectOne(new LambdaQueryWrapper<UserEntity>()
                .eq(UserEntity::getPhone, phone));
        if (existing != null) {
            throw new BizException(ErrorCode.USER_ALREADY_EXISTS);
        }

        long userId = snowflakeIdGenerator.nextId();
        String nickname = (request.getNickname() == null || request.getNickname().isBlank())
                ? "用户" + phone.substring(phone.length() - 4)
                : request.getNickname().trim();

        UserEntity entity = UserEntity.builder()
                .userId(userId)
                .phone(phone)
                .passwordHash(passwordEncoder.encode(request.getPassword()))
                .nickname(nickname)
                .status(USER_STATUS_NORMAL)
                .build();

        try {
            userMapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.USER_ALREADY_EXISTS, ErrorCode.USER_ALREADY_EXISTS.getMessage(), ex);
        }

        log.info("Registered new user: userId={}", userId);
        return buildLoginResponse(entity);
    }

    private LoginResponse buildLoginResponse(UserEntity user) {
        long expireSeconds = userProperties.getJwt().getExpireSeconds();
        String token = JwtUtils.generateToken(
                user.getUserId(),
                user.getPhone(),
                userProperties.getJwt().getSecret(),
                expireSeconds);

        return LoginResponse.builder()
                .userId(user.getUserId())
                .phone(user.getPhone())
                .nickname(user.getNickname())
                .accessToken(token)
                .expiresInSeconds(expireSeconds)
                .build();
    }
}
