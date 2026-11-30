package com.yang.armops.missions;

import java.util.EnumSet;
import java.util.Set;

/**
 * QUEUED -> RUNNING -> SUCCEEDED | FAILED | CANCELED, and QUEUED can be
 * canceled or failed before it starts. Allowed transitions are defined here only.
 */
public enum MissionStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELED;

    public Set<MissionStatus> allowedNext() {
        return switch (this) {
            case QUEUED -> EnumSet.of(RUNNING, FAILED, CANCELED);
            case RUNNING -> EnumSet.of(SUCCEEDED, FAILED, CANCELED);
            default -> EnumSet.noneOf(MissionStatus.class);
        };
    }

    public boolean canTransitionTo(MissionStatus next) {
        return allowedNext().contains(next);
    }

    public boolean isActive() {
        return this == QUEUED || this == RUNNING;
    }
}
