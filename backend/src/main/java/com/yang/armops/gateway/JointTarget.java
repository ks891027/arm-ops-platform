package com.yang.armops.gateway;

import java.util.List;

/** A joint-space goal for a 6-axis arm, in radians. */
public record JointTarget(List<Double> joints, Speed speed) {
    public static final int JOINT_COUNT = 6;

    public JointTarget {
        if (joints == null || joints.size() != JOINT_COUNT) {
            throw new IllegalArgumentException("A joint target needs exactly " + JOINT_COUNT + " joints");
        }
        joints = List.copyOf(joints);
    }
}
