package com.ticket.order.config;

import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.redis.lua.TicketRedisLuaExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Core infrastructure beans (Snowflake ID generator and Redis Lua executor).
 */
@Configuration
public class OrderCommonConfig {

    @Bean
    public SnowflakeIdGenerator snowflakeIdGenerator(OrderProperties properties) {
        return new SnowflakeIdGenerator(properties.getDatacenterId(), properties.getWorkerId());
    }

    @Bean
    public TicketRedisLuaExecutor ticketRedisLuaExecutor(StringRedisTemplate stringRedisTemplate) {
        return new TicketRedisLuaExecutor(stringRedisTemplate);
    }
}
