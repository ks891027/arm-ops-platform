package com.yang.armops.auth;

import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

public final class CurrentUser {
    private CurrentUser() {
    }

    /** Empty for anonymous requests and background threads (poller, mission executor). */
    public static Optional<AuthUser> get() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AuthUser user) {
            return Optional.of(user);
        }
        return Optional.empty();
    }

    public static Long id() {
        return get().map(AuthUser::id).orElse(null);
    }
}
