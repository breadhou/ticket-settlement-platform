package com.ticket.common.api.codec;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import feign.Response;
import feign.codec.ErrorDecoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Unified OpenFeign ErrorDecoder that propagates downstream Result JSON business error codes
 * as BizException instead of leaking raw FeignException / HTTP 500 (BUG-04).
 */
public class ResultFeignErrorDecoder implements ErrorDecoder {

    private static final Logger log = LoggerFactory.getLogger(ResultFeignErrorDecoder.class);
    private static final int MAX_BODY_BYTES = 8192;

    private final ObjectMapper objectMapper;

    public ResultFeignErrorDecoder() {
        this(new ObjectMapper());
    }

    public ResultFeignErrorDecoder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    @Override
    public Exception decode(String methodKey, Response response) {
        int status = response != null ? response.status() : 503;
        String body = readBodySafely(response);

        if (body != null && !body.isBlank()) {
            try {
                JsonNode root = objectMapper.readTree(body);
                if (root != null && root.isObject() && root.has("code") && root.get("code").canConvertToInt()) {
                    int code = root.get("code").asInt();
                    String message = root.has("message") && root.get("message").isTextual()
                            ? root.get("message").asText()
                            : null;
                    if (code != ErrorCode.SUCCESS.getCode()) {
                        Optional<ErrorCode> matched = ErrorCode.findByCode(code);
                        if (matched.isPresent()) {
                            ErrorCode errorCode = matched.get();
                            String finalMsg = (message == null || message.isBlank()) ? errorCode.getMessage() : message;
                            return new BizException(errorCode, finalMsg);
                        }
                        ErrorCode fallback = mapStatusToErrorCode(status);
                        String finalMsg = (message == null || message.isBlank())
                                ? fallback.getMessage() + " (downstreamCode=" + code + ")"
                                : message;
                        return new BizException(fallback, finalMsg);
                    }
                }
            } catch (Exception ex) {
                log.debug("Feign error body is not standard Result JSON for {}: status={}", methodKey, status, ex);
            }
        }

        ErrorCode fallback = mapStatusToErrorCode(status);
        return new BizException(fallback, fallback.getMessage());
    }

    private ErrorCode mapStatusToErrorCode(int status) {
        if (status == 400) {
            return ErrorCode.BAD_REQUEST;
        }
        if (status == 401) {
            return ErrorCode.UNAUTHORIZED;
        }
        if (status == 403) {
            return ErrorCode.FORBIDDEN;
        }
        if (status == 404) {
            return ErrorCode.NOT_FOUND;
        }
        if (status == 409) {
            return ErrorCode.CONFLICT;
        }
        if (status == 429) {
            return ErrorCode.TOO_MANY_REQUESTS;
        }
        if (status >= 400 && status < 500) {
            return ErrorCode.BAD_REQUEST;
        }
        return ErrorCode.SERVICE_UNAVAILABLE;
    }

    private String readBodySafely(Response response) {
        if (response == null || response.body() == null) {
            return null;
        }
        try (InputStream is = response.body().asInputStream()) {
            byte[] bytes = is.readNBytes(MAX_BODY_BYTES);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            log.warn("Failed to read Feign error response body: status={}", response.status(), ex);
            return null;
        }
    }
}
