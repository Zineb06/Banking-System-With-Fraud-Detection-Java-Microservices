package com.banking.transactionservice.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

class KeycloakRoleConverterTest {

    @Test
    void realmRolesBecomeSpringRolesAndSubjectBecomesTheName() {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "RS256")
                .subject("user-42")
                .claim("realm_access", Map.of("roles", List.of("CUSTOMER", "ADMIN")))
                .build();

        Authentication authentication = KeycloakRoleConverter.jwtAuthenticationConverter().convert(jwt);

        assertThat(authentication.getName()).isEqualTo("user-42");
        assertThat(authentication.getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .contains("ROLE_CUSTOMER", "ROLE_ADMIN");
        assertThat(Caller.from(authentication).isAdmin()).isTrue();
    }

    @Test
    void tokenWithoutRolesHasNoAuthorities() {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "RS256").subject("user-42").build();

        assertThat(KeycloakRoleConverter.roles(jwt)).isEmpty();
    }
}
