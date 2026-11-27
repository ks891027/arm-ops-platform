package com.yang.armops.audit;

import java.time.Instant;

public record AuditLogDto(Long id, Long actorId, String actorEmail, String action,
                          String targetType, String targetId, String detail, Instant createdAt) {
    static AuditLogDto from(AuditLog log) {
        return new AuditLogDto(log.getId(), log.getActorId(), log.getActorEmail(), log.getAction(),
                log.getTargetType(), log.getTargetId(), log.getDetail(), log.getCreatedAt());
    }
}
