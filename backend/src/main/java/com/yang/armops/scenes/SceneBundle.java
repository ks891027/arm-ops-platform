package com.yang.armops.scenes;

import java.util.Map;

/** What the simulation runtime needs of a scene: its contents and the mesh files they use. */
public record SceneBundle(Long id, String name, SceneData data, Map<String, byte[]> files) {

    /** No scene chosen: just the floor, arm at the origin. */
    public static SceneBundle none() {
        return new SceneBundle(null, null, SceneData.empty(), Map.of());
    }
}
