package com.ticket.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.ticket.common.api.dto.HolderInfoDTO;
import com.ticket.common.api.dto.ValidateHoldersRequest;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.user.config.UserProperties;
import com.ticket.user.dto.CreateHolderRequest;
import com.ticket.user.entity.TicketHolderEntity;
import com.ticket.user.mapper.TicketHolderMapper;
import com.ticket.user.support.IdCardUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Real-name ticket holder management and ownership validation service.
 * Uses L1 Caffeine (5min, max 10000) + L2 Redis (user:holders:{userId}, TTL 5min)
 * so grab precheck performs 0 MySQL queries on the hot path.
 */
@Slf4j
@Service
public class HolderService {

    private static final int NOT_DELETED = 0;
    private static final String HOLDERS_REDIS_KEY_PREFIX = "user:holders:";
    private static final Duration HOLDERS_REDIS_TTL = Duration.ofMinutes(5);
    private static final TypeReference<List<HolderInfoDTO>> HOLDER_LIST_TYPE = new TypeReference<>() {
    };

    private final TicketHolderMapper holderMapper;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final UserProperties userProperties;
    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final Cache<Long, List<HolderInfoDTO>> userHoldersCache;

    public HolderService(
            TicketHolderMapper holderMapper,
            SnowflakeIdGenerator snowflakeIdGenerator,
            UserProperties userProperties,
            StringRedisTemplate stringRedisTemplate,
            ObjectMapper objectMapper,
            @Qualifier("userHoldersCache") Cache<Long, List<HolderInfoDTO>> userHoldersCache) {
        this.holderMapper = holderMapper;
        this.snowflakeIdGenerator = snowflakeIdGenerator;
        this.userProperties = userProperties;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.userHoldersCache = userHoldersCache;
    }

    public HolderInfoDTO addHolder(long userId, CreateHolderRequest request) {
        String idCardNo = IdCardUtils.normalize(request.getIdCardNo());
        String idCardMask = IdCardUtils.mask(idCardNo);
        String idCardHash = IdCardUtils.saltedSha256Hex(idCardNo, userProperties.getIdCard().getSalt());

        TicketHolderEntity existing = holderMapper.selectOne(new LambdaQueryWrapper<TicketHolderEntity>()
                .eq(TicketHolderEntity::getUserId, userId)
                .eq(TicketHolderEntity::getIdCardHash, idCardHash));
        if (existing != null) {
            throw new BizException(ErrorCode.HOLDER_DUPLICATE);
        }

        long holderId = snowflakeIdGenerator.nextId();
        TicketHolderEntity entity = TicketHolderEntity.builder()
                .holderId(holderId)
                .userId(userId)
                .realName(request.getRealName().trim())
                .idCardMask(idCardMask)
                .idCardHash(idCardHash)
                .isDeleted(NOT_DELETED)
                .build();

        try {
            holderMapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.HOLDER_DUPLICATE, ErrorCode.HOLDER_DUPLICATE.getMessage(), ex);
        }

        evictHoldersCache(userId);
        log.info("Added real-name holder: userId={}, holderId={}", userId, holderId);
        return toDto(entity);
    }

    public List<HolderInfoDTO> listHolders(long userId) {
        // L1: Caffeine local cache
        List<HolderInfoDTO> local = userHoldersCache.getIfPresent(userId);
        if (local != null) {
            return local;
        }

        // L2: Redis distributed cache
        String redisKey = holdersRedisKey(userId);
        String cachedJson = stringRedisTemplate.opsForValue().get(redisKey);
        if (cachedJson != null && !cachedJson.isBlank()) {
            try {
                List<HolderInfoDTO> fromRedis = objectMapper.readValue(cachedJson, HOLDER_LIST_TYPE);
                userHoldersCache.put(userId, fromRedis);
                return fromRedis;
            } catch (JsonProcessingException ex) {
                log.warn("Corrupted holder cache for userId={}, evicting Redis key", userId, ex);
                stringRedisTemplate.delete(redisKey);
            }
        }

        // Fallback: MySQL
        List<TicketHolderEntity> entities = holderMapper.selectList(new LambdaQueryWrapper<TicketHolderEntity>()
                .eq(TicketHolderEntity::getUserId, userId)
                .eq(TicketHolderEntity::getIsDeleted, NOT_DELETED)
                .orderByDesc(TicketHolderEntity::getId));
        List<HolderInfoDTO> dtos = entities == null
                ? List.of()
                : entities.stream().map(this::toDto).toList();

        writeHoldersToRedis(redisKey, dtos);
        userHoldersCache.put(userId, dtos);
        return dtos;
    }

    public List<HolderInfoDTO> validateAndGetHolders(ValidateHoldersRequest request) {
        if (request == null || request.getUserId() == null || request.getHolderIds() == null
                || request.getHolderIds().isEmpty()) {
            throw new BizException(ErrorCode.HOLDER_INVALID);
        }

        Set<Long> uniqueIds = new LinkedHashSet<>(request.getHolderIds());
        if (uniqueIds.contains(null) || uniqueIds.size() != request.getHolderIds().size()) {
            throw new BizException(ErrorCode.HOLDER_INVALID, "观演人ID列表存在空值或重复项");
        }

        List<HolderInfoDTO> ownedHolders = listHolders(request.getUserId());
        Map<Long, HolderInfoDTO> byId = new HashMap<>(ownedHolders.size());
        for (HolderInfoDTO holder : ownedHolders) {
            if (holder.getHolderId() != null) {
                byId.put(holder.getHolderId(), holder);
            }
        }

        List<HolderInfoDTO> matched = new ArrayList<>(uniqueIds.size());
        for (Long holderId : uniqueIds) {
            HolderInfoDTO holder = byId.get(holderId);
            if (holder == null) {
                throw new BizException(ErrorCode.HOLDER_INVALID);
            }
            matched.add(holder);
        }
        return matched;
    }

    public void evictHoldersCache(long userId) {
        userHoldersCache.invalidate(userId);
        stringRedisTemplate.delete(holdersRedisKey(userId));
    }

    public static String holdersRedisKey(long userId) {
        return HOLDERS_REDIS_KEY_PREFIX + userId;
    }

    private void writeHoldersToRedis(String redisKey, List<HolderInfoDTO> dtos) {
        try {
            stringRedisTemplate.opsForValue().set(redisKey, objectMapper.writeValueAsString(dtos), HOLDERS_REDIS_TTL);
        } catch (JsonProcessingException ex) {
            log.warn("Failed to serialize holders cache for key={}", redisKey, ex);
        }
    }

    private HolderInfoDTO toDto(TicketHolderEntity entity) {
        return HolderInfoDTO.builder()
                .holderId(entity.getHolderId())
                .userId(entity.getUserId())
                .realName(entity.getRealName())
                .idCardMask(entity.getIdCardMask())
                .idCardHash(entity.getIdCardHash())
                .build();
    }
}
