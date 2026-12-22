package com.ticket.user.controller;

import com.ticket.common.api.dto.GrabPrecheckRequest;
import com.ticket.common.api.dto.HolderInfoDTO;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.result.Result;
import com.ticket.user.service.GrabTokenService;
import com.ticket.user.service.HolderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserInternalControllerTest {

    @Mock
    private HolderService holderService;

    @Mock
    private GrabTokenService grabTokenService;

    private UserInternalController controller;

    @BeforeEach
    void setUp() {
        controller = new UserInternalController(holderService, grabTokenService);
    }

    @Test
    void grabPrecheckValidatesHoldersAndConsumesToken() {
        HolderInfoDTO holder = HolderInfoDTO.builder().holderId(50001L).userId(10001L).realName("张三").build();
        when(holderService.validateAndGetHolders(any())).thenReturn(List.of(holder));
        when(grabTokenService.verifyAndConsumeGrabToken(1001L, 10001L, "gt_valid")).thenReturn(true);

        GrabPrecheckRequest req = GrabPrecheckRequest.builder()
                .eventId(1001L).userId(10001L).grabToken("gt_valid").holderIds(List.of(50001L)).build();

        Result<List<HolderInfoDTO>> result = controller.verifyGrabTokenAndHolders(req);

        assertTrue(result.isSuccess());
        assertEquals(1, result.getData().size());
        assertEquals(50001L, result.getData().get(0).getHolderId());
    }

    @Test
    void grabPrecheckInvalidHolderDoesNotConsumeGrabToken() {
        when(holderService.validateAndGetHolders(any())).thenThrow(new BizException(ErrorCode.HOLDER_INVALID));

        GrabPrecheckRequest req = GrabPrecheckRequest.builder()
                .eventId(1001L).userId(10001L).grabToken("gt_valid").holderIds(List.of(99999L)).build();

        BizException ex = assertThrows(BizException.class, () -> controller.verifyGrabTokenAndHolders(req));
        assertEquals(ErrorCode.HOLDER_INVALID, ex.getErrorCode());
        verifyNoInteractions(grabTokenService);
    }

    @Test
    void grabPrecheckInvalidTokenThrowsGrabTokenInvalid10006() {
        HolderInfoDTO holder = HolderInfoDTO.builder().holderId(50001L).userId(10001L).realName("张三").build();
        when(holderService.validateAndGetHolders(any())).thenReturn(List.of(holder));
        when(grabTokenService.verifyAndConsumeGrabToken(1001L, 10001L, "gt_used")).thenReturn(false);

        GrabPrecheckRequest req = GrabPrecheckRequest.builder()
                .eventId(1001L).userId(10001L).grabToken("gt_used").holderIds(List.of(50001L)).build();

        BizException ex = assertThrows(BizException.class, () -> controller.verifyGrabTokenAndHolders(req));
        assertEquals(ErrorCode.GRAB_TOKEN_INVALID, ex.getErrorCode());
        assertEquals(10006, ex.getCode());
    }
}
