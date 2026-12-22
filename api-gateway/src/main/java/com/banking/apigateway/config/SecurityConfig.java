package com.banking.apigateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;

/**
 * First line of defence: no valid Keycloak JWT, no entry (401). The services check the token again,
 * plus roles and ownership. The token is forwarded to the services unchanged.
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        http
                // no cookies or sessions: each request carries its own token, so CSRF does not apply
                .csrf(csrf -> csrf.disable())
                // browser preflights (OPTIONS) are answered before authentication, see CorsConfig
                .cors(Customizer.withDefaults())
                .authorizeExchange(exchange -> exchange
                        .pathMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        // Razorpay has no Keycloak token: payment-service checks the webhook signature
                        .pathMatchers(HttpMethod.POST, "/api/v1/payments/webhook").permitAll()
                        // internal money movements: only reachable between services, never from outside
                        .pathMatchers("/api/v1/accounts/*/deduct", "/api/v1/accounts/*/credit").denyAll()
                        .anyExchange().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults()));
        return http.build();
    }
}
