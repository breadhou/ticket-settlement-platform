package com.ticket.user.config;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticket.common.api.dto.HolderInfoDTO;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.util.List;

/**
 * Shared infrastructure beans for user auth, ID generation, holder L1 cache, and Lua grab-token verification.
 */
@Configuration
public class UserBeansConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SnowflakeIdGenerator snowflakeIdGenerator(UserProperties props) {
        return new SnowflakeIdGenerator(
                props.getSnowflake().getDatacenterId(),
                props.getSnowflake().getWorkerId());
    }

    @Bean
    public DefaultRedisScript<Long> grabTokenVerifyScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/grab_token_verify.lua"));
        script.setResultType(Long.class);
        return script;
    }

    @Bean("userHoldersCache")
    public Cache<Long, List<HolderInfoDTO>> userHoldersCache() {
        return Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofMinutes(5))
                .maximumSize(10_000)
                .build();
    }
}
