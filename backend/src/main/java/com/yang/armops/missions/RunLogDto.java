package com.yang.armops.missions;

import java.time.Instant;

public record RunLogDto(Long id, Long runId, String blockId, String level, String message, Instant createdAt) {
    static RunLogDto from(RunLog log) {
        return new RunLogDto(log.getId(), log.getRunId(), log.getBlockId(), log.getLevel(), log.getMessage(),
                log.getCreatedAt() == null ? Instant.now() : log.getCreatedAt());
    }
}
