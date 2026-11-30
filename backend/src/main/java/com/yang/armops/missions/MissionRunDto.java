package com.yang.armops.missions;

import java.time.Instant;

public record MissionRunDto(
        Long id,
        Long missionId,
        String missionName,
        Long robotId,
        String robotName,
        Long modelId,
        Long sceneId,
        Long comparisonId,
        MissionStatus status,
        Integer currentStep,
        int totalSteps,
        String currentBlock,
        String message,
        Long requestedBy,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt) {

    static MissionRunDto from(MissionRun run) {
        return new MissionRunDto(run.getId(), run.getMission().getId(), run.getMission().getName(),
                run.getRobot().getId(), run.getRobot().getName(), run.getRobot().getModelId(), run.getSceneId(),
                run.getComparisonId(), run.getStatus(), run.getCurrentStep(),
                run.getTotalSteps(), run.getCurrentBlock(), run.getMessage(), run.getRequestedBy(), run.getCreatedAt(),
                run.getStartedAt(), run.getFinishedAt());
    }
}
