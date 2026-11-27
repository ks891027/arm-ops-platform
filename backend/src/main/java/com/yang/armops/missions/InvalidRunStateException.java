package com.yang.armops.missions;

import com.yang.armops.common.ConflictException;

public class InvalidRunStateException extends ConflictException {
    public InvalidRunStateException(Long runId, MissionStatus from, MissionStatus to) {
        super("Run " + runId + " cannot change from " + from + " to " + to);
    }
}
