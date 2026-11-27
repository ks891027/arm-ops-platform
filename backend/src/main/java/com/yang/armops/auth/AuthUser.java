package com.yang.armops.auth;

import com.yang.armops.users.Role;

/**
 * The principal stored in the SecurityContext for every authenticated request
 * (HTTP and WebSocket). Built from the JWT, so no database lookup per request.
 */
public record AuthUser(Long id, String email, Role role) {
}
