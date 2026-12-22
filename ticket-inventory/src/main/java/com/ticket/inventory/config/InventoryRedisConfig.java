package com.ticket.inventory.config;

import com.ticket.common.redis.lua.TicketRedisLuaExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
public class InventoryRedisConfig {

    @Bean
    public TicketRedisLuaExecutor ticketRedisLuaExecutor(StringRedisTemplate stringRedisTemplate) {
        return new TicketRedisLuaExecutor(stringRedisTemplate);
    }
}
