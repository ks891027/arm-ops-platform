package com.yang.armops.gateway;

/**
 * The robot's own record of the latest motion (simulation runtime only):
 * status is "executing", "finish" or "failed", detail the reason. With a
 * motion id the backend knows exactly which command a status belongs to,
 * instead of guessing from a possibly stale /arm_status.
 */
public record MotionInfo(long id, String status, String detail) {
    public boolean isExecuting() {
        return "executing".equals(status);
    }

    public boolean isFinished() {
        return "finish".equals(status);
    }

    public boolean isFailed() {
        return "failed".equals(status);
    }
}
