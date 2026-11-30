package com.yang.armops.robots;

import com.yang.armops.gateway.RobotSnapshot;
import com.yang.armops.gateway.TcpPose;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Latest reading of one robot, kept in memory (RobotStateRegistry) and pushed
 * to browsers over WebSocket. Not stored in the database: it changes several
 * times per second and only the latest value matters. Transitions are stored
 * as RobotEvent instead.
 */
public record RobotLiveState(
        Long robotId,
        boolean online,
        String armStatus,
        List<Double> joints,
        TcpPose tcp,
        Map<String, Integer> io,
        String error,
        Instant updatedAt) {

    public static final String OFFLINE = "OFFLINE";

    public static RobotLiveState online(Long robotId, RobotSnapshot snapshot) {
        return new RobotLiveState(robotId, true, snapshot.status().raw(), snapshot.joints(), snapshot.tcp(),
                snapshot.io(), null, Instant.now());
    }

    public static RobotLiveState offline(Long robotId, String error) {
        return new RobotLiveState(robotId, false, null, List.of(), null, Map.of(), error, Instant.now());
    }

    /** What goes into robot_events: the arm status, or OFFLINE. */
    public String label() {
        return online ? armStatus : OFFLINE;
    }
}
