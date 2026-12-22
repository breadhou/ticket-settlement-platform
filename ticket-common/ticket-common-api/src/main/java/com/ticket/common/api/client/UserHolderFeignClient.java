package com.ticket.common.api.client;

import com.ticket.common.api.dto.GrabPrecheckRequest;
import com.ticket.common.api.dto.HolderInfoDTO;
import com.ticket.common.api.dto.ValidateHoldersRequest;
import com.ticket.common.core.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * Internal OpenFeign contract for ticket-user-notify.
 * Frozen in specs/02-api-and-feign-contracts.md.
 */
@FeignClient(name = "ticket-user-notify", path = "/internal/v1/users")
public interface UserHolderFeignClient {

    /**
     * V2 merged grab precheck: validates holder ownership via cache first, then atomically consumes grabToken via Lua.
     */
    @PostMapping("/grab/precheck")
    Result<List<HolderInfoDTO>> verifyGrabTokenAndHolders(@RequestBody GrabPrecheckRequest request);

    @PostMapping("/holders/validate")
    Result<List<HolderInfoDTO>> validateAndGetHolders(@RequestBody ValidateHoldersRequest request);

    @PostMapping("/grab-token/verify")
    Result<Boolean> verifyAndConsumeGrabToken(
            @RequestParam("eventId") Long eventId,
            @RequestParam("userId") Long userId,
            @RequestParam("grabToken") String grabToken
    );
}
