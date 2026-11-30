package com.yang.armops.missions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yang.armops.gateway.Speed;

import java.time.Instant;
import java.util.List;

/**
 * @param kind      "steps" (list of poses) or "program" (block program)
 * @param program   compiled program, for program missions
 * @param workspace Blockly workspace, only in the single-mission response
 */
public record MissionDto(Long id, String name, String description, String kind, List<StepDto> steps,
                         JsonNode program, JsonNode workspace, Instant createdAt, Instant updatedAt) {
    public record StepDto(int order, Long poseId, String poseName, Speed speed) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static MissionDto from(Mission mission, boolean withWorkspace) {
        var steps = mission.getSteps().stream()
                .map(s -> new StepDto(s.getStepOrder(), s.getPose().getId(), s.getPose().getName(), s.getSpeed()))
                .toList();
        return new MissionDto(mission.getId(), mission.getName(), mission.getDescription(),
                mission.getProgram() == null ? "steps" : "program", steps,
                json(mission.getProgram()), withWorkspace ? json(mission.getWorkspace()) : null,
                mission.getCreatedAt(), mission.getUpdatedAt());
    }

    static MissionDto from(Mission mission) {
        return from(mission, false);
    }

    private static JsonNode json(String value) {
        if (value == null) {
            return null;
        }
        try {
            return MAPPER.readTree(value);
        } catch (Exception e) {
            return null;
        }
    }
}
