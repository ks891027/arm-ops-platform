package com.yang.armops.poses;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** "Record where the arm is now": joints and tool position of a simulated arm. */
public record TeachPoseRequest(@NotBlank @Size(max = 100) String name, @NotNull Long robotId) {
}
