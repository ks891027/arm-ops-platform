package com.yang.armops.missions;

import com.yang.armops.gateway.Speed;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

public record CreateMissionRequest(
        @NotBlank @Size(max = 100) String name,
        @Size(max = 500) String description,
        @NotEmpty @Size(max = 50) List<@Valid @NotNull Step> steps) {

    public record Step(@NotNull Long poseId, @NotNull Speed speed) {
    }
}
