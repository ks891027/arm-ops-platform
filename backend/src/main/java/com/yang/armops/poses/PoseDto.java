package com.yang.armops.poses;

import java.time.Instant;
import java.util.List;

public record PoseDto(Long id, String name, List<Double> joints, Instant createdAt) {
    static PoseDto from(Pose pose) {
        return new PoseDto(pose.getId(), pose.getName(), pose.getJoints(), pose.getCreatedAt());
    }
}
