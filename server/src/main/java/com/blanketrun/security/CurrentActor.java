package com.blanketrun.security;

import com.blanketrun.exception.ForbiddenException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

public final class CurrentActor {

    private CurrentActor() {
    }

    public static String id(Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new ForbiddenException("Authentication required");
        }
        if (auth.getPrincipal() instanceof Jwt jwt) {
            String sub = jwt.getSubject();
            if (sub != null && !sub.isBlank()) return sub;
            String username = jwt.getClaimAsString("username");
            if (username != null && !username.isBlank()) return username;
        }
        String name = auth.getName();
        if (name == null || name.isBlank()) {
            throw new ForbiddenException("Authenticated principal has no identifier");
        }
        return name;
    }

    public static String displayName(Authentication auth) {
        if (auth != null && auth.getPrincipal() instanceof Jwt jwt) {
            String name = jwt.getClaimAsString("name");
            if (name != null && !name.isBlank()) return name;
            String username = jwt.getClaimAsString("username");
            if (username != null && !username.isBlank()) return username;
            String email = jwt.getClaimAsString("email");
            if (email != null && !email.isBlank()) return email;
        }
        return id(auth);
    }

    public static String primaryRole(Authentication auth) {
        if (auth == null) return "";
        return auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(a -> a.startsWith("ROLE_"))
                .map(a -> a.substring("ROLE_".length()))
                .findFirst()
                .orElse("");
    }

    public static boolean hasRole(Authentication auth, String role) {
        if (auth == null) return false;
        String expected = "ROLE_" + role;
        return auth.getAuthorities().stream().anyMatch(a -> expected.equals(a.getAuthority()));
    }

    public static String shelterId(Authentication auth) {
        if (auth != null && auth.getPrincipal() instanceof Jwt jwt) {
            String sid = jwt.getClaimAsString("custom:shelterId");
            if (sid != null && !sid.isBlank()) return sid;
        }
        return id(auth);
    }
}
