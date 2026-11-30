package com.yang.armops.telemetry;

import com.yang.armops.gateway.RobotEndpoint;
import com.yang.armops.gateway.RobotGateway;
import com.yang.armops.robots.Robot;
import com.yang.armops.robots.RobotLiveState;
import com.yang.armops.robots.RobotRepository;
import com.yang.armops.robots.RobotService;
import com.yang.armops.robots.RobotStateRegistry;
import com.yang.armops.models.SimulationService;
import io.micrometer.core.instrument.Gauge;
import org.springframework.context.annotation.Lazy;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Polls every enabled robot's state at a fixed delay and
 * <ol>
 *   <li>keeps the latest value in {@link RobotStateRegistry},</li>
 *   <li>stores each status transition as a RobotEvent (alarm history),</li>
 *   <li>pushes the state to /topic/robots/{id} for the browser (WebSocket/STOMP).</li>
 * </ol>
 * Browsers therefore never talk to robots directly, and N browsers cost the
 * robot one poller instead of N pollers.
 */
@Slf4j
@Component
public class TelemetryPoller implements SchedulingConfigurer {
    private final TelemetryProperties properties;
    private final RobotRepository robotRepository;
    private final RobotService robotService;
    private final RobotGateway gateway;
    private final RobotStateRegistry registry;
    private final SimpMessagingTemplate messaging;
    private final SimulationService simulationService;

    public TelemetryPoller(TelemetryProperties properties, RobotRepository robotRepository,
                           RobotService robotService, RobotGateway gateway, RobotStateRegistry registry,
                           SimpMessagingTemplate messaging, MeterRegistry meterRegistry,
                           @Lazy SimulationService simulationService) {
        this.simulationService = simulationService;
        this.properties = properties;
        this.robotRepository = robotRepository;
        this.robotService = robotService;
        this.gateway = gateway;
        this.registry = registry;
        this.messaging = messaging;
        Gauge.builder("armops.robots.online", registry, RobotStateRegistry::countOnline)
                .description("Robots that answered the last poll")
                .register(meterRegistry);
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar taskRegistrar) {
        taskRegistrar.addFixedDelayTask(this::pollAll, properties.pollInterval());
    }

    void pollAll() {
        for (Robot robot : robotRepository.findByEnabledTrue()) {
            try {
                var state = poll(robot.toEndpoint());
                if (robot.getModelId() != null && state.online() && "unloaded:".equals(state.armStatus())) {
                    simulationService.recoverIfUnloaded(robot.getId());
                }
            } catch (RuntimeException ex) {
                log.error("Polling {} failed", robot.getName(), ex);
            }
        }
    }

    RobotLiveState poll(RobotEndpoint robot) {
        RobotLiveState next;
        try {
            next = RobotLiveState.online(robot.id(), gateway.fetchState(robot));
        } catch (RuntimeException ex) {
            // Unreachable, but also 4xx or an unreadable body: anything that is not a
            // good reading means we must not keep showing the last good state.
            next = RobotLiveState.offline(robot.id(), ex.getMessage());
        }

        var previousLabel = registry.get(robot.id()).map(RobotLiveState::label).orElse(null);
        if (!Objects.equals(previousLabel, next.label())) {
            log.info("{}: {} -> {}", robot.name(), previousLabel, next.label());
            // Persist first: if this throws, the registry keeps the old label and the
            // transition is retried on the next poll instead of being lost.
            robotService.recordEvent(robot.id(), next.label(), previousLabel);
        }
        registry.put(next);
        messaging.convertAndSend("/topic/robots/" + robot.id(), next);
        return next;
    }
}
