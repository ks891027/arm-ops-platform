package com.yang.armops.gateway;

import java.util.List;
import java.util.Map;

/**
 * One reading of the robot.
 *
 * @param joints           current joint positions (rad); empty if the driver is not publishing
 * @param jointsAgeSeconds how old the joint reading is on the robot side; null if never received
 * @param tcp              tool pose, when the robot reports it (simulation runtime)
 * @param motion           latest motion record, when the robot reports it (simulation runtime)
 * @param io               digital pins (e.g. "tool" open/closed)
 */
public record RobotSnapshot(List<Double> joints, ArmStatus status, Double jointsAgeSeconds,
                            TcpPose tcp, MotionInfo motion, Map<String, Integer> io) {
    public RobotSnapshot {
        joints = joints == null ? List.of() : List.copyOf(joints);
        io = io == null ? Map.of() : Map.copyOf(io);
    }

    public RobotSnapshot(List<Double> joints, ArmStatus status, Double jointsAgeSeconds) {
        this(joints, status, jointsAgeSeconds, null, null, Map.of());
    }

    public boolean isNear(List<Double> target, double tolerance) {
        if (joints.size() != target.size()) {
            return false;
        }
        for (int i = 0; i < joints.size(); i++) {
            if (Math.abs(joints.get(i) - target.get(i)) > tolerance) {
                return false;
            }
        }
        return true;
    }
}
