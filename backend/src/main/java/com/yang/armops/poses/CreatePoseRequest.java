package com.yang.armops.poses;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** A pose typed in by hand (form). Range check only; reachability/collision is the robot's job. */
public record CreatePoseRequest(
        @NotBlank @Size(max = 100) String name,
        @NotNull @Size(min = 6, max = 6, message = "must have exactly 6 joints")
        List<@NotNull @DecimalMin("-6.2832") @DecimalMax("6.2832") Double> joints) {
}
