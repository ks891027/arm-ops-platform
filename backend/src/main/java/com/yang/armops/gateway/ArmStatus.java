package com.yang.armops.gateway;

/**
 * The robot's /arm_status string, "state:detail", e.g. "idle:",
 * "executing:joint_target", "finish:joint_target", "failed:emergency_stop".
 * See ARM_STATUS_LIST.md in the arm_control repo for the full list.
 */
public record ArmStatus(String state, String detail, String raw) {
    public static final ArmStatus UNKNOWN = new ArmStatus("unknown", "", "");

    public static ArmStatus parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return UNKNOWN;
        }
        int colon = raw.indexOf(':');
        return colon < 0
                ? new ArmStatus(raw.trim(), "", raw)
                : new ArmStatus(raw.substring(0, colon).trim(), raw.substring(colon + 1).trim(), raw);
    }

    /** Moving, or paused in the middle of a task. web_console refuses new motions in these states. */
    public boolean isBusy() {
        return state.equals("executing") || state.equals("paused");
    }

    public boolean isFailed() {
        return state.equals("failed");
    }

    public boolean isFinished() {
        return state.equals("finish");
    }
}
