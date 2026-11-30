package com.yang.armops.robots;

public record RobotDto(Long id, String name, String baseUrl, boolean enabled, Long modelId, Long sceneId,
                       RobotLiveState live) {
    public static RobotDto from(Robot robot, RobotLiveState live) {
        return new RobotDto(robot.getId(), robot.getName(), robot.getBaseUrl(), robot.isEnabled(), robot.getModelId(),
                robot.getSceneId(), live);
    }
}
