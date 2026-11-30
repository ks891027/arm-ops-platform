package com.yang.armops.poses;

import com.yang.armops.gateway.TcpPose;

import java.time.Instant;
import java.util.List;

/**
 * @param modelName the arm it was saved on (null when typed in or that arm was deleted)
 */
public record PoseDto(Long id, String name, List<Double> joints, TcpPose tcp, Long modelId, String modelName,
                      Instant createdAt) {
    static PoseDto from(Pose pose, String modelName) {
        return new PoseDto(pose.getId(), pose.getName(), pose.getJoints(), pose.getTcp(), pose.getModelId(), modelName,
                pose.getCreatedAt());
    }
}
