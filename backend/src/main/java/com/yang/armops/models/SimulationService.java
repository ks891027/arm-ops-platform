package com.yang.armops.models;

import com.fasterxml.jackson.databind.JsonNode;
import com.yang.armops.audit.AuditService;
import com.yang.armops.common.ConflictException;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.gateway.RobotGateway;
import com.yang.armops.robots.Robot;
import com.yang.armops.robots.RobotDto;
import com.yang.armops.robots.RobotLiveState;
import com.yang.armops.robots.RobotRepository;
import com.yang.armops.robots.RobotStateRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Turns a robot model into a simulated robot: picks a free simulation runtime,
 * registers a Robot pointing at it, and pushes the model bundle. From then on
 * the robot is polled, programmed and run exactly like a real one.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SimulationService {
    private static final Duration REPUSH_INTERVAL = Duration.ofSeconds(30);
    private final Map<Long, Instant> lastRepush = new ConcurrentHashMap<>();

    private final SimulationProperties properties;
    private final RobotModelService modelService;
    private final RobotRepository robotRepository;
    private final RobotStateRegistry stateRegistry;
    private final RobotGateway gateway;
    private final AuditService auditService;
    private final TransactionTemplate transaction;

    public record RuntimeSlot(String url, Long robotId, String robotName, Long modelId) {
    }

    public List<RuntimeSlot> slots() {
        var used = robotRepository.findByEnabledTrueAndModelIdIsNotNull();
        var result = new ArrayList<RuntimeSlot>();
        for (var url : properties.runtimes()) {
            var robot = used.stream().filter(r -> r.getBaseUrl().equals(url)).findFirst().orElse(null);
            result.add(robot == null ? new RuntimeSlot(url, null, null, null)
                    : new RuntimeSlot(url, robot.getId(), robot.getName(), robot.getModelId()));
        }
        return result;
    }

    /** Creates a simulated robot for the model on a free runtime and loads the model there. */
    public RobotDto simulate(Long modelId, String requestedName) {
        var model = transaction.execute(s -> modelService.find(modelId));
        var name = requestedName == null || requestedName.isBlank() ? model.getName() + " (sim)" : requestedName.trim();
        var robot = transaction.execute(status -> {
            if (robotRepository.existsByName(name)) {
                throw new ConflictException("A robot named " + name + " already exists");
            }
            var free = slots().stream().filter(s -> s.robotId() == null).findFirst()
                    .orElseThrow(() -> new ConflictException("All " + properties.runtimes().size()
                            + " simulation runtimes are in use; disable a simulated robot first"));
            var created = new Robot();
            created.setName(name);
            created.setBaseUrl(free.url());
            created.setModelId(modelId);
            robotRepository.saveAndFlush(created);
            auditService.record("SIMULATION_STARTED", "robot", created.getId(), "model=" + model.getName() + " runtime=" + free.url());
            return created;
        });
        push(robot, modelId);
        return RobotDto.from(robot, null);
    }

    /** Pushes the model again, e.g. after its parameters changed. */
    public RobotDto reload(Long robotId) {
        var robot = transaction.execute(s -> robotRepository.findById(robotId)
                .orElseThrow(() -> new NotFoundException("Robot " + robotId + " not found")));
        if (robot.getModelId() == null) {
            throw new ConflictException(robot.getName() + " is not a simulated robot");
        }
        push(robot, robot.getModelId());
        transaction.executeWithoutResult(s -> auditService.record("SIMULATION_RELOADED", "robot", robotId, null));
        return RobotDto.from(robot, stateRegistry.get(robotId).orElse(null));
    }

    /**
     * A simulation runtime that restarted has forgotten its model ("unloaded:").
     * The poller calls this; the model is pushed again in the background, at
     * most every 30 s per robot so a broken runtime is not flooded.
     */
    public void recoverIfUnloaded(Long robotId) {
        var now = Instant.now();
        var previous = lastRepush.get(robotId);
        if (previous != null && previous.plus(REPUSH_INTERVAL).isAfter(now)) {
            return;
        }
        lastRepush.put(robotId, now);
        CompletableFuture.runAsync(() -> {
            try {
                log.info("Simulation runtime of robot {} has no model; pushing it again", robotId);
                reload(robotId);
            } catch (RuntimeException ex) {
                log.warn("Could not reload the model of robot {}: {}", robotId, ex.getMessage());
            }
        });
    }

    /** What the runtime says about its model (loading, ready, error + warnings). */
    public JsonNode status(Long robotId) {
        var robot = transaction.execute(s -> robotRepository.findById(robotId)
                .orElseThrow(() -> new NotFoundException("Robot " + robotId + " not found")));
        if (robot.getModelId() == null) {
            throw new ConflictException(robot.getName() + " is not a simulated robot");
        }
        return gateway.modelStatus(robot.toEndpoint());
    }

    private void push(Robot robot, Long modelId) {
        // outside any transaction: building the bundle reads object storage and
        // the upload to the runtime is an HTTP call that can take seconds
        gateway.loadModel(robot.toEndpoint(), modelService.runtimeBundle(modelId));
        // The runtime is now loading. Say so right away: the last poll may still show the
        // previous model as "idle:", and a run started in that window would hit a loading arm.
        var previous = stateRegistry.get(robot.getId()).orElse(null);
        stateRegistry.put(new RobotLiveState(robot.getId(), true, "loading:model",
                previous == null ? List.of() : previous.joints(), null, Map.of(), null, Instant.now()));
    }

}
