package com.ticket.gateway.config;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GatewayRoutingConfigTest {

    @SuppressWarnings("unchecked")
    @Test
    void routesAndTimeoutsMatchSddContracts() throws Exception {
        Yaml yaml = new Yaml();
        Map<String, Object> root;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("application.yml")) {
            assertNotNull(in, "application.yml must exist");
            root = yaml.load(in);
        }

        Map<String, Object> spring = (Map<String, Object>) root.get("spring");
        Map<String, Object> cloud = (Map<String, Object>) spring.get("cloud");
        Map<String, Object> gateway = (Map<String, Object>) cloud.get("gateway");

        Map<String, Object> httpClient = (Map<String, Object>) gateway.get("httpclient");
        assertEquals("3000ms", String.valueOf(httpClient.get("response-timeout")));

        List<Map<String, Object>> routes = (List<Map<String, Object>>) gateway.get("routes");
        assertNotNull(routes);

        Map<String, Object> grabTokenRoute = findRouteById(routes, "user-grab-token-route");
        Map<String, Object> orderRoute = findRouteById(routes, "order-route");
        assertEquals("lb://ticket-user-notify", grabTokenRoute.get("uri"));
        assertEquals("lb://ticket-order", orderRoute.get("uri"));

        int grabTokenOrder = ((Number) grabTokenRoute.get("order")).intValue();
        int orderRouteOrder = ((Number) orderRoute.get("order")).intValue();
        assertTrue(grabTokenOrder < orderRouteOrder,
                "grab-token route MUST have higher priority (smaller order) than /api/v1/orders/**");

        assertEquals("lb://ticket-user-notify", findRouteById(routes, "user-auth-route").get("uri"));
        assertEquals("lb://ticket-user-notify", findRouteById(routes, "user-holders-route").get("uri"));
        assertEquals("lb://ticket-inventory", findRouteById(routes, "inventory-events-route").get("uri"));
        assertEquals("lb://ticket-inventory", findRouteById(routes, "inventory-admin-events-route").get("uri"));
        assertEquals("lb://ticket-payment-ledger", findRouteById(routes, "payment-route").get("uri"));
        assertEquals("lb://ticket-payment-ledger", findRouteById(routes, "mock-channel-route").get("uri"));
        assertEquals("lb://ticket-payment-ledger", findRouteById(routes, "reconcile-admin-route").get("uri"));
    }

    private Map<String, Object> findRouteById(List<Map<String, Object>> routes, String id) {
        return routes.stream()
                .filter(r -> id.equals(r.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing route: " + id));
    }
}
