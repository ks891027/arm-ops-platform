package com.yang.armops.missions;

import com.yang.armops.gateway.Speed;

import java.time.Instant;
import java.util.List;

public record MissionDto(Long id, String name, String description, List<StepDto> steps, Instant createdAt) {
    public record StepDto(int order, Long poseId, String poseName, Speed speed) {
    }

    static MissionDto from(Mission mission) {
        var steps = mission.getSteps().stream()
                .map(s -> new StepDto(s.getStepOrder(), s.getPose().getId(), s.getPose().getName(), s.getSpeed()))
                .toList();
        return new MissionDto(mission.getId(), mission.getName(), mission.getDescription(), steps,
                mission.getCreatedAt());
    }
}
