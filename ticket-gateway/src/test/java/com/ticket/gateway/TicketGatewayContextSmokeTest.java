package com.ticket.gateway;

import com.ticket.gateway.config.GatewayProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Context startup smoke test safeguarding against BUG-01 (BeanDefinitionOverrideException
 * between ticketGatewayProperties and Spring Cloud Gateway built-in gatewayProperties).
 */
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "spring.cloud.nacos.config.enabled=false",
        "spring.cloud.discovery.enabled=false",
        "spring.main.web-application-type=reactive"
})
class TicketGatewayContextSmokeTest {

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private GatewayProperties ticketGatewayProperties;

    @Test
    void gatewayContextLoadsWithoutBeanOverrideConflicts() {
        assertNotNull(applicationContext);
        assertTrue(applicationContext.containsBean("ticketGatewayProperties"));
        assertNotNull(ticketGatewayProperties);
        assertEquals(
                "ticket-settlement-platform-jwt-secret-key-2026-hs256",
                ticketGatewayProperties.getJwt().getSecret());
    }
}
