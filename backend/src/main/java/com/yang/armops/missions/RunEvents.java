package com.yang.armops.missions;

/** Published inside a transaction; MissionExecutor reacts only after it commits. */
public final class RunEvents {
    private RunEvents() {
    }

    public record RunQueued(Long runId) {
    }

    public record CancelRequested(Long runId) {
    }

    public record RunChanged(MissionRunDto run) {
    }

    public record RunLogged(RunLogDto log) {
    }
}
