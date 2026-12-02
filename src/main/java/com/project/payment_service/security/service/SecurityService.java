package com.project.payment_service.security.service;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.UUID;

@RequiredArgsConstructor
@Component("securityService")
public class SecurityService {

    public boolean isOwner(UUID userId, Authentication authentication) {
        if (userId == null) {
            return false;
        }
        if(authentication == null || !authentication.isAuthenticated()) {
            return false;
        }
        String currentUserId = getCurrentUserId(authentication);

        return userId.toString().equals(currentUserId);
    }

    public static String getCurrentUserId(Authentication authentication) {
        if (authentication.getPrincipal() instanceof Jwt jwt) {
            return jwt.getSubject();
        }
        throw new IllegalStateException("Unable to extract user ID from JWT token");
    }
}
