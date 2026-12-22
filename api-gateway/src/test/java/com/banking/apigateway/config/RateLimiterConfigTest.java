package com.banking.apigateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.authentication.TestingAuthenticationToken;

class RateLimiterConfigTest {

    private final KeyResolver keyResolver = new RateLimiterConfig().keyResolver();

    @Test
    void loggedInUserIsIdentifiedByUserIdWhateverTheirIp() {
        assertThat(keyFor("alice-id", "192.168.1.10")).isEqualTo("user:alice-id");
        assertThat(keyFor("alice-id", "10.0.0.1")).isEqualTo("user:alice-id");
        assertThat(keyFor("bob-id", "192.168.1.10")).isEqualTo("user:bob-id");
    }

    @Test
    void anonymousClientIsIdentifiedByIpAddressOnly() {
        assertThat(keyFor(null, "192.168.1.10")).isEqualTo("ip:192.168.1.10");
        assertThat(keyFor(null, "192.168.1.11")).isEqualTo("ip:192.168.1.11");
    }

    private String keyFor(String userId, String ip) {
        MockServerHttpRequest request = MockServerHttpRequest.get("/")
                .remoteAddress(new InetSocketAddress(ip, 5000)).build();
        MockServerWebExchange exchange = userId == null
                ? MockServerWebExchange.from(request)
                : MockServerWebExchange.builder(request).principal(new TestingAuthenticationToken(userId, null)).build();
        return keyResolver.resolve(exchange).block();
    }
}
