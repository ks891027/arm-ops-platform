package com.yang.armops.gateway;

/** Everything the gateway needs to reach one arm. Detached from JPA on purpose. */
public record RobotEndpoint(Long id, String name, String baseUrl) {
}
