package com.yang.armops.robots;

import java.time.Instant;

public record RobotEventDto(Long id, Long robotId, String status, String previousStatus, Instant createdAt) {
    static RobotEventDto from(RobotEvent event) {
        return new RobotEventDto(event.getId(), event.getRobotId(), event.getStatus(),
                event.getPreviousStatus(), event.getCreatedAt());
    }
}
