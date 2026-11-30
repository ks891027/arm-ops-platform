package com.yang.armops.comparisons;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Run a mission on each arm (robot model) in turn, in one scene.
 *
 * @param sceneId null = floor only
 */
public record StartComparisonRequest(@NotNull Long missionId, Long sceneId,
                                     @NotEmpty @Size(max = 10) List<@NotNull Long> modelIds) {
}
