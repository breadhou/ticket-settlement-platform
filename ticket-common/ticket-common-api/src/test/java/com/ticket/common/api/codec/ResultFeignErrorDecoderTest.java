package com.ticket.common.api.codec;

import com.ticket.common.api.dto.GrabPrecheckRequest;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ResultFeignErrorDecoderTest {

    private final ResultFeignErrorDecoder decoder = new ResultFeignErrorDecoder();

    @Test
    void shouldDecodeDownstreamResultJsonToExactBizException() {
        String holderInvalidJson = "{\"code\":10005,\"message\":\"实名观演人 50009 不属于当前用户\",\"data\":null}";
        Exception decoded1 = decoder.decode("UserHolderFeignClient#verifyGrabTokenAndHolders",
                buildResponse(400, holderInvalidJson));

        assertInstanceOf(BizException.class, decoded1);
        BizException biz1 = (BizException) decoded1;
        assertEquals(ErrorCode.HOLDER_INVALID, biz1.getErrorCode());
        assertEquals(10005, biz1.getCode());
        assertEquals("实名观演人 50009 不属于当前用户", biz1.getMessage());

        String tokenInvalidJson = "{\"code\":10006,\"message\":\"抢票防刷令牌无效或已使用\",\"data\":null}";
        BizException biz2 = (BizException) decoder.decode("UserHolderFeignClient#verifyGrabTokenAndHolders",
                buildResponse(400, tokenInvalidJson));
        assertEquals(ErrorCode.GRAB_TOKEN_INVALID, biz2.getErrorCode());

        String notFoundJson = "{\"code\":20003,\"message\":\"票档不存在\"}";
        BizException biz3 = (BizException) decoder.decode("InventoryFeignClient#getTierSnapshot",
                buildResponse(404, notFoundJson));
        assertEquals(ErrorCode.TIER_NOT_FOUND, biz3.getErrorCode());
    }

    @Test
    void shouldMapNonJsonOrEmptyResponsesByHttpStatus() {
        BizException badRequest = (BizException) decoder.decode("test", buildResponse(400, "plain bad request"));
        assertEquals(ErrorCode.BAD_REQUEST, badRequest.getErrorCode());

        BizException forbidden = (BizException) decoder.decode("test", buildResponse(403, ""));
        assertEquals(ErrorCode.FORBIDDEN, forbidden.getErrorCode());

        BizException notFound = (BizException) decoder.decode("test", buildResponse(404, null));
        assertEquals(ErrorCode.NOT_FOUND, notFound.getErrorCode());

        BizException rateLimited = (BizException) decoder.decode("test", buildResponse(429, "too many"));
        assertEquals(ErrorCode.TOO_MANY_REQUESTS, rateLimited.getErrorCode());

        BizException unavailable = (BizException) decoder.decode("test", buildResponse(500, "<html>500</html>"));
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, unavailable.getErrorCode());

        BizException badGateway = (BizException) decoder.decode("test", buildResponse(503, ""));
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, badGateway.getErrorCode());
    }

    @Test
    void shouldBuildGrabPrecheckRequestCleanly() {
        GrabPrecheckRequest req = GrabPrecheckRequest.builder()
                .eventId(1001L)
                .userId(10001L)
                .grabToken("gt_abc123")
                .holderIds(List.of(50001L, 50002L))
                .build();
        assertEquals(1001L, req.getEventId());
        assertEquals(10001L, req.getUserId());
        assertEquals("gt_abc123", req.getGrabToken());
        assertEquals(2, req.getHolderIds().size());
    }

    private Response buildResponse(int status, String body) {
        Request dummyRequest = Request.create(
                Request.HttpMethod.POST,
                "http://ticket-user-notify/internal/v1/users/grab/precheck",
                Collections.emptyMap(),
                null,
                StandardCharsets.UTF_8,
                null
        );
        Response.Builder builder = Response.builder()
                .status(status)
                .reason("Error")
                .request(dummyRequest)
                .headers(Collections.emptyMap());
        if (body != null) {
            builder.body(body, StandardCharsets.UTF_8);
        }
        return builder.build();
    }
}
