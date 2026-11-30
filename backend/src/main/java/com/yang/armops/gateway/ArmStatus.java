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

    /** Moving, paused mid-task, or (simulator) loading a model: no new motion is accepted. */
    public boolean isBusy() {
        return state.equals("executing") || state.equals("paused") || state.equals("loading");
    }

    /** Simulation runtime without a usable robot model (just restarted, or the model failed to load). */
    public boolean hasNoModel() {
        return state.equals("unloaded") || (state.equals("failed") && detail.equals("model_error"));
    }

    public boolean isFailed() {
        return state.equals("failed");
    }

    public boolean isFinished() {
        return state.equals("finish");
    }
}
