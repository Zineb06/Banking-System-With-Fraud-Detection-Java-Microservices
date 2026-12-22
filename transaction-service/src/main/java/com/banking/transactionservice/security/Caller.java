package com.banking.transactionservice.security;

import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

/**
 * Who is calling: the Keycloak user id ("sub" claim of the JWT) and their roles.
 * A service calling with its own token (client credentials) has the role SERVICE.
 */
public record Caller(String id, Set<String> roles) {

    public static Caller from(Authentication authentication) {
        Set<String> roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority.startsWith("ROLE_"))
                .map(authority -> authority.substring("ROLE_".length()))
                .collect(Collectors.toUnmodifiableSet());
        return new Caller(authentication.getName(), roles);
    }

    public boolean isAdmin() {
        return roles.contains("ADMIN");
    }

    public boolean isService() {
        return roles.contains("SERVICE");
    }
}
