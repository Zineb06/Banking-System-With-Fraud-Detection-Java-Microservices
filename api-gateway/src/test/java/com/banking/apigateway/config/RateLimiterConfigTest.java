package com.banking.apigateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

class RateLimiterConfigTest {

    private final KeyResolver keyResolver = new RateLimiterConfig().keyResolver();

    @Test
    void clientIsIdentifiedByIpAddressOnly() {
        assertThat(keyFor("192.168.1.10", 5000)).isEqualTo("192.168.1.10");
        assertThat(keyFor("192.168.1.10", 6000)).isEqualTo("192.168.1.10");
        assertThat(keyFor("192.168.1.11", 5000)).isEqualTo("192.168.1.11");
    }

    private String keyFor(String ip, int port) {
        return keyResolver.resolve(MockServerWebExchange.from(
                MockServerHttpRequest.get("/").remoteAddress(new InetSocketAddress(ip, port)))).block();
    }
}
