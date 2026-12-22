package com.ticket.order;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * High-concurrency ticket grab orchestration and order state machine microservice (:8083).
 */
@SpringBootApplication
@EnableFeignClients(basePackages = "com.ticket.common.api.client")
@EnableScheduling
@MapperScan("com.ticket.order.mapper")
public class TicketOrderApplication {

    public static void main(String[] args) {
        SpringApplication.run(TicketOrderApplication.class, args);
    }
}
