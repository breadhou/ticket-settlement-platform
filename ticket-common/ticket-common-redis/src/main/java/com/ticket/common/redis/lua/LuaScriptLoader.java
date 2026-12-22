package com.ticket.common.redis.lua;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;

import java.io.IOException;

/**
 * Preloads and caches all 4 atomic Lua scripts from classpath:lua/.
 */
public class LuaScriptLoader {

    public static final String LIMIT_RESERVE_PATH = "lua/limit_reserve.lua";
    public static final String LIMIT_RELEASE_PATH = "lua/limit_release.lua";
    public static final String BUCKET_DEDUCT_PATH = "lua/bucket_deduct.lua";
    public static final String BUCKET_ROLLBACK_PATH = "lua/bucket_rollback.lua";

    private final DefaultRedisScript<Long> limitReserveScript;
    private final DefaultRedisScript<Long> limitReleaseScript;
    private final DefaultRedisScript<Long> bucketDeductScript;
    private final DefaultRedisScript<Long> bucketRollbackScript;

    public LuaScriptLoader() {
        this.limitReserveScript = loadLongScript(LIMIT_RESERVE_PATH);
        this.limitReleaseScript = loadLongScript(LIMIT_RELEASE_PATH);
        this.bucketDeductScript = loadLongScript(BUCKET_DEDUCT_PATH);
        this.bucketRollbackScript = loadLongScript(BUCKET_ROLLBACK_PATH);
    }

    private DefaultRedisScript<Long> loadLongScript(String classpathLocation) {
        ClassPathResource resource = new ClassPathResource(classpathLocation);
        if (!resource.exists()) {
            throw new IllegalStateException("Missing Lua script resource on classpath: " + classpathLocation);
        }
        ResourceScriptSource source = new ResourceScriptSource(resource);
        try {
            String body = source.getScriptAsString();
            if (body == null || body.isBlank()) {
                throw new IllegalStateException("Empty Lua script resource: " + classpathLocation);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read Lua script resource: " + classpathLocation, e);
        }
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptSource(source);
        script.setResultType(Long.class);
        return script;
    }

    public DefaultRedisScript<Long> getLimitReserveScript() {
        return limitReserveScript;
    }

    public DefaultRedisScript<Long> getLimitReleaseScript() {
        return limitReleaseScript;
    }

    public DefaultRedisScript<Long> getBucketDeductScript() {
        return bucketDeductScript;
    }

    public DefaultRedisScript<Long> getBucketRollbackScript() {
        return bucketRollbackScript;
    }
}
