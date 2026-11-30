package com.yang.armops.models;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Simulation runtimes the backend may use, one simulated arm each
 * (sim-runtime containers). In docker compose: sim-runtime-1, sim-runtime-2.
 */
@ConfigurationProperties(prefix = "app.simulation")
public record SimulationProperties(List<String> runtimes) {
    public SimulationProperties {
        runtimes = runtimes == null ? List.of() : List.copyOf(runtimes);
    }
}
