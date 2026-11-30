package com.yang.armops.poses;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * A pose typed in by hand or taken from the arm page's sliders. Range check
 * only; reachability and collisions are the simulator's job.
 *
 * @param modelId the arm the joint values are meant for (optional)
 */
public record CreatePoseRequest(
        @NotBlank @Size(max = 100) String name,
        @NotNull @Size(min = 1, max = 20, message = "must have 1 to 20 joints")
        List<@NotNull @DecimalMin("-50") @DecimalMax("50") Double> joints,
        Long modelId) {
}
