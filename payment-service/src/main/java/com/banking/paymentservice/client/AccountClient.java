package com.banking.paymentservice.client;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** reads accounts from account-service, with this service's own token (role SERVICE) */
@Component
public class AccountClient {

    static final String REGISTRATION_ID = "keycloak";

    private final RestClient restClient;

    @Autowired
    public AccountClient(OAuth2AuthorizedClientManager manager,
            @Value("${account.service.url}") String accountServiceUrl,
            @Value("${spring.application.name}") String serviceName) {
        this(RestClient.builder(), manager, accountServiceUrl, serviceName);
    }

    AccountClient(RestClient.Builder builder, OAuth2AuthorizedClientManager manager, String accountServiceUrl,
            String serviceName) {
        this.restClient = builder
                .baseUrl(accountServiceUrl)
                .requestInterceptor((request, body, execution) -> {
                    OAuth2AuthorizedClient client = manager.authorize(OAuth2AuthorizeRequest
                            .withClientRegistrationId(REGISTRATION_ID)
                            .principal(serviceName)
                            .build());
                    if (client == null) {
                        throw new IllegalStateException("could not get a service token from Keycloak");
                    }
                    request.getHeaders().setBearerAuth(client.getAccessToken().getTokenValue());
                    return execution.execute(request, body);
                })
                .build();
    }

    /** Keycloak user id of the account's owner */
    public String ownerOf(String accountNumber) {
        AccountInfo account = restClient.get()
                .uri("/api/v1/accounts/{accountNumber}", accountNumber)
                .retrieve()
                .body(AccountInfo.class);
        return account == null ? null : account.ownerId();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record AccountInfo(String accountNumber, String ownerId) {
    }
}
