package com.banking.frauddetectionservice.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;

import feign.RequestInterceptor;

/**
 * Calls to account-service (Feign, balance lookups) carry this service's own token, obtained from Keycloak
 * with the "client credentials" grant. account-service lets services read any account balance.
 * The token is cached and renewed shortly before it expires. Works in Kafka listeners too (no user request).
 */
@Configuration
public class ServiceTokenConfig {

    static final String REGISTRATION_ID = "keycloak";

    @Bean
    public OAuth2AuthorizedClientManager serviceAuthorizedClientManager(ClientRegistrationRepository registrations) {
        AuthorizedClientServiceOAuth2AuthorizedClientManager manager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations,
                        new InMemoryOAuth2AuthorizedClientService(registrations));
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials()
                .build());
        return manager;
    }

    @Bean
    public RequestInterceptor serviceTokenInterceptor(OAuth2AuthorizedClientManager manager,
            @Value("${spring.application.name}") String serviceName) {
        return template -> {
            OAuth2AuthorizedClient client = manager.authorize(OAuth2AuthorizeRequest
                    .withClientRegistrationId(REGISTRATION_ID)
                    .principal(serviceName)
                    .build());
            if (client == null) {
                throw new IllegalStateException("could not get a service token from Keycloak");
            }
            template.header(HttpHeaders.AUTHORIZATION, "Bearer " + client.getAccessToken().getTokenValue());
        };
    }
}
