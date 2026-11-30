package com.yang.armops.gateway;

/** What the robot returned when it accepted a motion; motionId is null if the robot gives none. */
public record MoveHandle(Long motionId) {
    public static final MoveHandle NONE = new MoveHandle(null);
}
