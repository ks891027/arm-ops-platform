package com.yang.armops.scenes;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Contents of a scene, in the world frame. Units: metres and radians.
 *
 * @param mount  where the arm's base stands: x y z roll pitch yaw
 * @param floor  add a floor at z = 0 (the arm cannot go below it)
 */
public record SceneData(
        @NotNull @Size(min = 6, max = 6) List<@NotNull @DecimalMin("-50") @DecimalMax("50") Double> mount,
        @NotNull Boolean floor,
        @NotNull @Size(max = 200) List<@Valid SceneObject> objects) {

    public static SceneData empty() {
        return new SceneData(List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0), true, List.of());
    }

    /**
     * One piece of the scene.
     *
     * @param size  box: x y z; cylinder: radius length; sphere: radius; mesh: none
     * @param mesh  mesh: name of a file uploaded to the scene (STL, OBJ, DAE)
     * @param scale mesh: scale per axis, e.g. 0.001 for a CAD export in millimetres
     */
    public record SceneObject(
            @Size(max = 50) String name,
            @NotNull @Pattern(regexp = "box|cylinder|sphere|mesh") String shape,
            @Size(max = 3) List<@NotNull @DecimalMin("0.001") @DecimalMax("50") Double> size,
            @NotNull @Size(min = 3, max = 3) List<@NotNull @DecimalMin("-50") @DecimalMax("50") Double> position,
            @Size(min = 3, max = 3) List<@NotNull @DecimalMin("-10") @DecimalMax("10") Double> rpy,
            @Size(max = 200) String mesh,
            @Size(min = 3, max = 3) List<@NotNull @DecimalMin("0.00001") @DecimalMax("1000") Double> scale,
            @Pattern(regexp = "#[0-9a-fA-F]{6}") String color) {

        int expectedSizeValues() {
            return switch (shape) {
                case "box" -> 3;
                case "cylinder" -> 2;
                case "sphere" -> 1;
                default -> 0;
            };
        }
    }
}
