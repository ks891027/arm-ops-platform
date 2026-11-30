package com.yang.armops.scenes;

import java.time.Instant;
import java.util.List;

public record SceneDto(Long id, String name, String description, SceneData data, List<SceneFile> files,
                       Instant createdAt, Instant updatedAt) {

    public record SceneFile(String name, long sizeBytes) {
    }
}
