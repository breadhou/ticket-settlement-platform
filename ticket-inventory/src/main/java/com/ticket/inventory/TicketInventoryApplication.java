package com.ticket.inventory;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@MapperScan("com.ticket.inventory.mapper")
public class TicketInventoryApplication {

    public static void main(String[] args) {
        SpringApplication.run(TicketInventoryApplication.class, args);
    }
}
