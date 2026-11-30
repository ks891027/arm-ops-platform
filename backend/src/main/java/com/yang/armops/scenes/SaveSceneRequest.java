package com.yang.armops.scenes;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Create (data may be null: an empty scene with a floor) or replace a scene. */
public record SaveSceneRequest(
        @NotBlank @Size(max = 100) String name,
        @Size(max = 500) String description,
        @Valid SceneData data) {
}
