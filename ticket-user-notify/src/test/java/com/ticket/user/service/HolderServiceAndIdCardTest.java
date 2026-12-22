package com.ticket.user.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HolderServiceAndIdCardTest {

    private static final String SALT = "ticket-salt-2026";

    @Mock
    private TicketHolderMapper holderMapper;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private Cache<Long, List<HolderInfoDTO>> localCache;
    private ObjectMapper objectMapper;
    private HolderService holderService;

    @BeforeEach
    void setUp() {
        UserProperties props = new UserProperties();
        props.getIdCard().setSalt(SALT);
        localCache = Caffeine.newBuilder().expireAfterWrite(Duration.ofMinutes(5)).maximumSize(1000).build();
        objectMapper = new ObjectMapper();
        holderService = new HolderService(
                holderMapper,
                new SnowflakeIdGenerator(1, 2),
                props,
                stringRedisTemplate,
                objectMapper,
                localCache);
    }

    @Test
    void idCardMaskAndSaltedSha256HashAreDeterministic() {
        assertEquals("310***********1234", IdCardUtils.mask("310101199901011234"));
        assertEquals("310***********123X", IdCardUtils.mask("31010119990101123x"));

        String hashLower = IdCardUtils.saltedSha256Hex("31010119990101123x", SALT);
        String hashUpper = IdCardUtils.saltedSha256Hex("31010119990101123X", SALT);
        assertEquals(64, hashLower.length());
        assertEquals(hashLower, hashUpper);
        assertTrue(hashLower.matches("^[0-9a-f]{64}$"));
    }

    @Test
    void addHolderMasksHashesIdCardAndEvictsCaches() {
        when(holderMapper.selectOne(any())).thenReturn(null);
        when(holderMapper.insert(any(TicketHolderEntity.class))).thenReturn(1);
        localCache.put(10001L, List.of());

        HolderInfoDTO dto = holderService.addHolder(10001L, new CreateHolderRequest("张三", "310101199901011234"));

        ArgumentCaptor<TicketHolderEntity> captor = ArgumentCaptor.forClass(TicketHolderEntity.class);
        verify(holderMapper).insert(captor.capture());
        TicketHolderEntity saved = captor.getValue();

        assertEquals(10001L, saved.getUserId());
        assertEquals("张三", saved.getRealName());
        assertEquals("310***********1234", saved.getIdCardMask());
        assertEquals(IdCardUtils.saltedSha256Hex("310101199901011234", SALT), saved.getIdCardHash());
        assertEquals(0, saved.getIsDeleted());
        assertEquals(saved.getHolderId(), dto.getHolderId());
        assertNull(localCache.getIfPresent(10001L));
        verify(stringRedisTemplate).delete(HolderService.holdersRedisKey(10001L));
    }

    @Test
    void addDuplicateHolderThrowsHolderDuplicate10004() {
        when(holderMapper.selectOne(any())).thenReturn(TicketHolderEntity.builder().holderId(50001L).build());

        BizException ex = assertThrows(BizException.class,
                () -> holderService.addHolder(10001L, new CreateHolderRequest("张三", "310101199901011234")));
        assertEquals(ErrorCode.HOLDER_DUPLICATE, ex.getErrorCode());
        assertEquals(10004, ex.getCode());
    }

    @Test
    void addHolderRaceDuplicateKeyThrowsHolderDuplicate10004() {
        when(holderMapper.selectOne(any())).thenReturn(null);
        when(holderMapper.insert(any(TicketHolderEntity.class))).thenThrow(new DuplicateKeyException("uk_user_idcard"));

        BizException ex = assertThrows(BizException.class,
                () -> holderService.addHolder(10001L, new CreateHolderRequest("张三", "310101199901011234")));
        assertEquals(ErrorCode.HOLDER_DUPLICATE, ex.getErrorCode());
    }

    @Test
    void validateAndGetHoldersUsesTwoLevelCacheAndSkipsDbOnHotPath() {
        TicketHolderEntity h1 = TicketHolderEntity.builder()
                .holderId(50001L).userId(10001L).realName("张三").idCardMask("310***********1234").idCardHash("h1").build();
        TicketHolderEntity h2 = TicketHolderEntity.builder()
                .holderId(50002L).userId(10001L).realName("李四").idCardMask("310***********2345").idCardHash("h2").build();

        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(HolderService.holdersRedisKey(10001L))).thenReturn(null);
        when(holderMapper.selectList(any())).thenReturn(List.of(h1, h2));

        // First call loads DB -> writes Redis + Caffeine
        List<HolderInfoDTO> first = holderService.validateAndGetHolders(
                ValidateHoldersRequest.builder().userId(10001L).holderIds(List.of(50001L, 50002L)).build());
        assertEquals(2, first.size());
        verify(valueOperations).set(eq(HolderService.holdersRedisKey(10001L)), anyString(), eq(Duration.ofMinutes(5)));

        // Second call hits Caffeine directly -> 0 extra DB or Redis queries
        List<HolderInfoDTO> second = holderService.validateAndGetHolders(
                ValidateHoldersRequest.builder().userId(10001L).holderIds(List.of(50001L)).build());
        assertEquals(1, second.size());
        verify(holderMapper, times(1)).selectList(any());
        verify(valueOperations, times(1)).get(HolderService.holdersRedisKey(10001L));
    }

    @Test
    void listHoldersReadsFromRedisWhenLocalCacheMisses() throws Exception {
        HolderInfoDTO dto = HolderInfoDTO.builder()
                .holderId(50001L).userId(10001L).realName("张三").idCardMask("310***********1234").idCardHash("h1").build();
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(HolderService.holdersRedisKey(10001L)))
                .thenReturn(objectMapper.writeValueAsString(List.of(dto)));

        List<HolderInfoDTO> result = holderService.listHolders(10001L);

        assertEquals(1, result.size());
        assertEquals(50001L, result.get(0).getHolderId());
        assertNotNull(localCache.getIfPresent(10001L));
        verifyNoInteractions(holderMapper);
    }

    @Test
    void validateAndGetHoldersThrows10005OnOwnershipMismatchOrDuplicates() {
        localCache.put(10001L, List.of(
                HolderInfoDTO.builder().holderId(50001L).userId(10001L).realName("张三").build()));

        BizException mismatch = assertThrows(BizException.class, () -> holderService.validateAndGetHolders(
                ValidateHoldersRequest.builder().userId(10001L).holderIds(List.of(50001L, 50003L)).build()));
        assertEquals(ErrorCode.HOLDER_INVALID, mismatch.getErrorCode());
        assertEquals(10005, mismatch.getCode());

        BizException dup = assertThrows(BizException.class, () -> holderService.validateAndGetHolders(
                ValidateHoldersRequest.builder().userId(10001L).holderIds(List.of(50001L, 50001L)).build()));
        assertEquals(ErrorCode.HOLDER_INVALID, dup.getErrorCode());
    }
}
