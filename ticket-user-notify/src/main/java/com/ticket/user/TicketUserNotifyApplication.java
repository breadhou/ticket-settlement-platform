package com.ticket.user;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * Ticket User & Notification Service entrypoint.
 */
@SpringBootApplication
@EnableDiscoveryClient
@MapperScan("com.ticket.user.mapper")
public class TicketUserNotifyApplication {

    public static void main(String[] args) {
        SpringApplication.run(TicketUserNotifyApplication.class, args);
    }
}
