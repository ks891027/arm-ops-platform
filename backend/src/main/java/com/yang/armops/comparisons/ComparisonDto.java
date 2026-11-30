package com.yang.armops.comparisons;

import java.time.Instant;
import java.util.List;

public record ComparisonDto(Long id, Long missionId, String missionName, Long sceneId, String sceneName,
                            Comparison.Status status, List<ComparisonEntry> entries, Instant createdAt,
                            Instant finishedAt) {
}
