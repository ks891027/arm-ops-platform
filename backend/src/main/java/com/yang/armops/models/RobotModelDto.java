package com.yang.armops.models;

import java.time.Instant;
import java.util.List;

/** Model as shown in lists and the editor. */
public record RobotModelDto(
        Long id,
        String name,
        String robotName,
        String urdfPath,
        int fileCount,
        long sizeBytes,
        List<String> warnings,
        SimParams params,
        List<ArmJoint> armJoints,
        UrdfStructure structure,
        Instant createdAt,
        Instant updatedAt) {

    /** One joint of the planning group, with the limits the UI needs for sliders. */
    public record ArmJoint(String name, String type, Double lower, Double upper, Double velocity) {
        static ArmJoint from(UrdfStructure.Joint j) {
            return new ArmJoint(j.name(), j.type(), j.lower(), j.upper(), j.velocity());
        }
    }
}
