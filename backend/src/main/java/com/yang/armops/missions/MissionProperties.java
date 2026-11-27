package com.yang.armops.missions;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.mission")
public record MissionProperties(
        Duration pollInterval,
        Duration stepTimeout,
        Duration startGrace,
        double jointTolerance) {
}
