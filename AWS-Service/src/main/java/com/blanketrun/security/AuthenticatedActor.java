package com.blanketrun.security;

/**
 * Authenticated caller abstraction populated by Spring Security (JWT / session filter)
 * so controllers never trust identity fields supplied in request bodies.
 */
public class AuthenticatedActor {

    public enum Role {
        VOLUNTEER,
        COORDINATOR,
        SHELTER
    }

    private final String actorId;
    private final Role role;

    public AuthenticatedActor(String actorId, Role role) {
        if (actorId == null || actorId.trim().isEmpty()) {
            throw new IllegalArgumentException("actorId must not be blank");
        }
        if (role == null) {
            throw new IllegalArgumentException("role must not be null");
        }
        this.actorId = actorId.trim();
        this.role = role;
    }

    public String getActorId() {
        return actorId;
    }

    public Role getRole() {
        return role;
    }
}
