package com.ticket.payment;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Payment, fault-injectable mock channel, immutable double-entry ledger, and offline reconciliation service (:8084).
 */
@SpringBootApplication
@EnableFeignClients(basePackages = "com.ticket.common.api.client")
@MapperScan("com.ticket.payment.mapper")
@EnableScheduling
@EnableAsync
public class PaymentLedgerApplication {

    public static void main(String[] args) {
        SpringApplication.run(PaymentLedgerApplication.class, args);
    }
}
