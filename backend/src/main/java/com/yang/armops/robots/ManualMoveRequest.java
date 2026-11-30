package com.yang.armops.robots;

import com.yang.armops.gateway.MotionType;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * A move from the arm page (jogging, "go to this pose"). Units: metres, radians.
 *
 * @param type     joint: to {@code joints}; pose: tool to xyz/rpy (world frame); relative: tool by xyz/rpy
 * @param velocity percent of the arm's maximum speed
 */
public record ManualMoveRequest(
        @NotNull @Pattern(regexp = "joint|pose|relative") String type,
        @Size(max = 20) List<@NotNull @DecimalMin("-50") @DecimalMax("50") Double> joints,
        @Size(min = 3, max = 3) List<@NotNull @DecimalMin("-50") @DecimalMax("50") Double> xyz,
        @Size(min = 3, max = 3) List<@NotNull @DecimalMin("-10") @DecimalMax("10") Double> rpy,
        @NotNull MotionType motion,
        @NotNull @DecimalMin("1") @DecimalMax("100") Double velocity) {
}
