package com.yang.armops.robots;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory latest state per robot. Fine for one backend instance; with
 * several replicas this would move to Redis (or each replica polls and the
 * WebSocket broker becomes a relay like RabbitMQ).
 */
@Component
public class RobotStateRegistry {
    private final Map<Long, RobotLiveState> states = new ConcurrentHashMap<>();

    public Optional<RobotLiveState> get(Long robotId) {
        return Optional.ofNullable(states.get(robotId));
    }

    /** @return the previous state, or null */
    public RobotLiveState put(RobotLiveState state) {
        return states.put(state.robotId(), state);
    }

    public void remove(Long robotId) {
        states.remove(robotId);
    }

    public long countOnline() {
        return states.values().stream().filter(RobotLiveState::online).count();
    }
}
