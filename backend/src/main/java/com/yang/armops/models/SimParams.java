package com.yang.armops.models;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Everything the URDF does not say but a simulation needs. Units: metres and radians.
 *
 * @param baseLink          planning group starts here (usually the URDF root)
 * @param tipLink           planning group ends here (flange / tool0)
 * @param tcpOffset         tool centre point from tipLink: x y z roll pitch yaw
 * @param homePose          start pose, one value per arm joint; null = all zeros
 * @param maxAcceleration   rad/s^2 for every arm joint (URDF has no acceleration limits)
 * @param floor             add a floor plane under the robot
 * @param obstacles         boxes fixed in the robot's base frame
 * @param allowedCollisions link pairs the user declared harmless
 */
public record SimParams(
        @NotBlank String baseLink,
        @NotBlank String tipLink,
        @NotNull @Size(min = 6, max = 6) List<@NotNull @DecimalMin("-10") @DecimalMax("10") Double> tcpOffset,
        @Size(max = 20) List<@NotNull @DecimalMin("-50") @DecimalMax("50") Double> homePose,
        @NotNull @DecimalMin("0.1") @DecimalMax("50") Double maxAcceleration,
        @NotNull Boolean floor,
        @NotNull @Size(max = 20) List<@Valid Obstacle> obstacles,
        @NotNull @Size(max = 50) List<@Size(min = 2, max = 2) List<@NotBlank String>> allowedCollisions) {

    public record Obstacle(
            @Size(max = 50) String name,
            @NotNull @Size(min = 3, max = 3) List<@NotNull @DecimalMin("0.001") @DecimalMax("20") Double> size,
            @NotNull @Size(min = 3, max = 3) List<@NotNull @DecimalMin("-20") @DecimalMax("20") Double> position) {
    }

    public static SimParams defaults(UrdfStructure urdf) {
        var root = urdf.rootLink();
        return new SimParams(root, urdf.guessTip(root), List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0), null,
                2.0, true, List.of(), List.of());
    }

    /** Cross-checks against the URDF; returns the arm joints. */
    public List<UrdfStructure.Joint> validateAgainst(UrdfStructure urdf) {
        var arm = urdf.armJoints(baseLink, tipLink);
        if (homePose != null && homePose.size() != arm.size()) {
            throw new InvalidModelException("homePose has " + homePose.size() + " values but the arm has "
                    + arm.size() + " joints (" + arm.stream().map(UrdfStructure.Joint::name).toList() + ")");
        }
        var links = urdf.links().stream().map(UrdfStructure.Link::name).toList();
        for (var pair : allowedCollisions) {
            for (var link : pair) {
                if (!links.contains(link)) {
                    throw new InvalidModelException("allowedCollisions: link " + link + " is not in the URDF");
                }
            }
        }
        return arm;
    }
}
