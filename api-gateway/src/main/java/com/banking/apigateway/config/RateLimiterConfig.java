package com.banking.apigateway.config;

import java.net.InetSocketAddress;
import java.security.Principal;

import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import reactor.core.publisher.Mono;

@Configuration
public class RateLimiterConfig {

    /**
     * A logged-in user is limited by their Keycloak user id (users behind the same IP don't share a limit);
     * requests without a user (the Razorpay webhook) by IP address.
     */
    @Bean
    public KeyResolver keyResolver() {
        return exchange -> exchange.getPrincipal()
                .map(Principal::getName)
                .map(userId -> "user:" + userId)
                .switchIfEmpty(Mono.defer(() -> {
                    InetSocketAddress address = exchange.getRequest().getRemoteAddress();
                    return address == null || address.getAddress() == null
                            ? Mono.empty()
                            : Mono.just("ip:" + address.getAddress().getHostAddress());
                }));
    }

}
