package com.yang.armops.gateway;

import java.util.List;

/**
 * One reading of the robot.
 *
 * @param joints          current joint positions (rad); empty if the driver is not publishing
 * @param jointsAgeSeconds how old the joint reading is on the robot side; null if never received
 */
public record RobotSnapshot(List<Double> joints, ArmStatus status, Double jointsAgeSeconds) {
    public RobotSnapshot {
        joints = joints == null ? List.of() : List.copyOf(joints);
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
