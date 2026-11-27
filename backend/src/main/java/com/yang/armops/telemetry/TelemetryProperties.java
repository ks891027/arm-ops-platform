package com.yang.armops.telemetry;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.telemetry")
public record TelemetryProperties(Duration pollInterval) {
}
