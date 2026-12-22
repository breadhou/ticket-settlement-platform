package com.ticket.inventory.config;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticket.inventory.dto.EventDetailResponse;
import com.ticket.inventory.dto.StockSnapshotResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.TimeUnit;

@Configuration
@EnableConfigurationProperties(InventoryProperties.class)
public class InventoryCacheConfig {

    @Bean("eventDetailCache")
    public Cache<Long, EventDetailResponse> eventDetailCache(InventoryProperties properties) {
        return Caffeine.newBuilder()
                .expireAfterWrite(properties.getCaffeineDetailTtlSeconds(), TimeUnit.SECONDS)
                .maximumSize(properties.getCaffeineDetailMaxSize())
                .recordStats()
                .build();
    }

    @Bean("stockSnapshotCache")
    public Cache<Long, StockSnapshotResponse> stockSnapshotCache(InventoryProperties properties) {
        return Caffeine.newBuilder()
                .expireAfterWrite(properties.getCaffeineSnapshotTtlSeconds(), TimeUnit.SECONDS)
                .maximumSize(properties.getCaffeineSnapshotMaxSize())
                .recordStats()
                .build();
    }
}
