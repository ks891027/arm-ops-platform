package com.yang.armops.models;

import com.fasterxml.jackson.databind.JsonNode;
import com.yang.armops.audit.AuditService;
import com.yang.armops.common.ConflictException;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.gateway.RobotEndpoint;
import com.yang.armops.gateway.RobotGateway;
import com.yang.armops.missions.MissionRunRepository;
import com.yang.armops.missions.MissionStatus;
import com.yang.armops.robots.Robot;
import com.yang.armops.robots.RobotDto;
import com.yang.armops.robots.RobotLiveState;
import com.yang.armops.robots.RobotRepository;
import com.yang.armops.robots.RobotStateRegistry;
import com.yang.armops.scenes.SceneService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs robot models on the simulation runtimes (sim-runtime containers).
 *
 * <p>Every model has one Robot row: its simulator instance. The runtimes are a
 * shared pool: starting an arm takes a free runtime, or takes over the idle
 * runtime that was used least recently (never one with an active run). The
 * robot is then polled, moved and programmed through the RobotGateway.
 * Loading = pushing a bundle (model + scene) to the runtime.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SimulationService {
    private static final Duration REPUSH_INTERVAL = Duration.ofSeconds(30);
    private static final EnumSet<MissionStatus> ACTIVE = EnumSet.of(MissionStatus.QUEUED, MissionStatus.RUNNING);
    private final Map<Long, Instant> lastRepush = new ConcurrentHashMap<>();

    private final SimulationProperties properties;
    private final RobotModelService modelService;
    private final SceneService sceneService;
    private final RobotRepository robotRepository;
    private final MissionRunRepository runRepository;
    private final RobotStateRegistry stateRegistry;
    private final RobotGateway gateway;
    private final AuditService auditService;
    private final TransactionTemplate transaction;

    public record RuntimeSlot(String url, Long robotId, String robotName, Long modelId, Long sceneId) {
    }

    public List<RuntimeSlot> slots() {
        var used = robotRepository.findByEnabledTrueAndModelIdIsNotNull();
        var result = new ArrayList<RuntimeSlot>();
        for (var url : properties.runtimes()) {
            var robot = used.stream().filter(r -> url.equals(r.getBaseUrl())).findFirst().orElse(null);
            result.add(robot == null ? new RuntimeSlot(url, null, null, null, null)
                    : new RuntimeSlot(url, robot.getId(), robot.getName(), robot.getModelId(), robot.getSceneId()));
        }
        return result;
    }

    /**
     * Makes sure the model runs in the given scene (null = floor only). Already
     * running with that scene: nothing to do. Running with another scene: the
     * bundle is pushed again. Not running: a runtime is taken from the pool.
     */
    public synchronized RobotDto start(Long modelId, Long sceneId) {
        var toPush = transaction.execute(status -> {
            var model = modelService.find(modelId);
            if (sceneId != null) {
                sceneService.find(sceneId);
            }
            var robot = robotRepository.findByModelId(modelId).orElseGet(() -> newRobot(model));
            boolean running = robot.isEnabled() && robot.getBaseUrl() != null;
            robot.setLastUsedAt(Instant.now());
            if (running && Objects.equals(robot.getSceneId(), sceneId)) {
                robotRepository.save(robot);
                return null; // already there
            }
            if (!running) {
                robot.setBaseUrl(takeRuntime(robot));
                robot.setEnabled(true);
            } else if (hasActiveRun(robot)) {
                throw new ConflictException(robot.getName() + " is running a task; change the scene when it is done");
            }
            robot.setSceneId(sceneId);
            robotRepository.saveAndFlush(robot);
            auditService.record("SIMULATION_STARTED", "robot", robot.getId(),
                    "model=" + model.getName() + " scene=" + sceneId + " runtime=" + robot.getBaseUrl());
            return robot;
        });
        if (toPush != null) {
            push(toPush);
        }
        return robotDto(transaction.execute(s -> robotRepository.findByModelId(modelId).orElseThrow()));
    }

    /** Frees the robot's runtime. */
    public synchronized RobotDto stop(Long robotId) {
        var robot = transaction.execute(status -> {
            var r = findRobot(robotId);
            if (hasActiveRun(r)) {
                throw new ConflictException(r.getName() + " is running a task; cancel it first");
            }
            release(r);
            auditService.record("SIMULATION_STOPPED", "robot", robotId, null);
            return r;
        });
        return robotDto(robot);
    }

    /**
     * Pushes the model again, e.g. after its parameters or its scene changed. Synchronized
     * like start and stop: otherwise the runtime read here could be taken over by another
     * robot before the push, and this robot's model would land on that robot's runtime.
     */
    public synchronized RobotDto reload(Long robotId) {
        var robot = transaction.execute(s -> {
            var r = findRobot(robotId);
            if (!r.isEnabled() || r.getBaseUrl() == null) {
                throw new ConflictException(r.getName() + " is not simulating; start it first");
            }
            if (hasActiveRun(r)) {
                throw new ConflictException(r.getName() + " is running a task; reload it when it is done");
            }
            return r;
        });
        push(robot);
        transaction.executeWithoutResult(s -> auditService.record("SIMULATION_RELOADED", "robot", robotId, null));
        return robotDto(robot);
    }

    /**
     * A simulation runtime that restarted has forgotten its model ("unloaded:").
     * The poller calls this; the model is pushed again in the background, at
     * most every 30 s per robot so a broken runtime is not flooded.
     */
    public void recoverIfUnloaded(Long robotId) {
        var now = Instant.now();
        var due = new AtomicBoolean();
        lastRepush.compute(robotId, (id, previous) -> {
            if (previous != null && previous.plus(REPUSH_INTERVAL).isAfter(now)) {
                return previous;
            }
            due.set(true);
            return now;
        });
        if (!due.get()) {
            return;   // checked and updated in one step, so two pollers cannot both schedule a push
        }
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
        var robot = transaction.execute(s -> findRobot(robotId));
        if (!robot.isEnabled() || robot.getBaseUrl() == null) {
            throw new ConflictException(robot.getName() + " is not simulating");
        }
        return gateway.modelStatus(robot.toEndpoint());
    }

    // ------------------------------------------------------------------ open-source samples

    /** Sample arms the runtimes ship with (open-source ROS descriptions). */
    public JsonNode samples() {
        return gateway.samples(anyRuntime());
    }

    public RobotModelDto importSample(String sampleId, String name) {
        if (sampleId == null || !sampleId.matches("[a-z0-9-]{1,50}")) {
            throw new IllegalArgumentException("Unknown sample " + sampleId);
        }
        var zip = gateway.sample(anyRuntime(), sampleId);
        var dto = modelService.upload(name, sampleId + ".zip", new ByteArrayInputStream(zip));
        transaction.executeWithoutResult(s -> auditService.record("MODEL_IMPORTED", "robot_model", dto.id(), sampleId));
        return dto;
    }

    // ------------------------------------------------------------------ helpers

    private Robot newRobot(RobotModel model) {
        var robot = new Robot();
        robot.setName(robotRepository.existsByName(model.getName()) ? model.getName() + " #" + model.getId() : model.getName());
        robot.setModelId(model.getId());
        robot.setEnabled(false);
        return robot;
    }

    /** A free runtime, or the least recently used one whose robot is idle (that robot stops). */
    private String takeRuntime(Robot wanting) {
        var slots = slots();
        if (slots.isEmpty()) {
            throw new ConflictException("No simulation runtime is configured (app.simulation.runtimes)");
        }
        for (var slot : slots) {
            if (slot.robotId() == null) {
                return slot.url();
            }
        }
        var victim = robotRepository.findAllById(slots.stream().map(RuntimeSlot::robotId).toList()).stream()
                .filter(r -> !r.getId().equals(wanting.getId()) && !hasActiveRun(r))
                .min(Comparator.comparing(Robot::getLastUsedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElseThrow(() -> new ConflictException("All " + slots.size()
                        + " simulators are running tasks; wait for one to finish"));
        var url = victim.getBaseUrl();
        release(victim);
        auditService.record("SIMULATION_TAKEN_OVER", "robot", victim.getId(), url + " -> " + wanting.getName());
        log.info("Runtime {} taken over from {} for {}", url, victim.getName(), wanting.getName());
        return url;
    }

    private void release(Robot robot) {
        robot.setEnabled(false);
        robot.setBaseUrl(null);
        robotRepository.saveAndFlush(robot);
        stateRegistry.remove(robot.getId());
    }

    private boolean hasActiveRun(Robot robot) {
        return robot.getId() != null && runRepository.existsByRobotIdAndStatusIn(robot.getId(), ACTIVE);
    }

    private void push(Robot robot) {
        // outside any transaction: building the bundle reads object storage and
        // the upload to the runtime is an HTTP call that can take seconds
        var bundle = modelService.runtimeBundle(robot.getModelId(), sceneService.bundle(robot.getSceneId()));
        gateway.loadModel(robot.toEndpoint(), bundle);
        // The runtime is now loading. Say so right away: the last poll may still show the
        // previous model as "idle:", and a run started in that window would hit a loading arm.
        var previous = stateRegistry.get(robot.getId()).orElse(null);
        stateRegistry.put(new RobotLiveState(robot.getId(), true, "loading:model",
                previous == null ? List.of() : previous.joints(), null, Map.of(), null, Instant.now()));
    }

    private RobotEndpoint anyRuntime() {
        if (properties.runtimes().isEmpty()) {
            throw new ConflictException("No simulation runtime is configured (app.simulation.runtimes)");
        }
        return new RobotEndpoint(0L, "sim-runtime", properties.runtimes().get(0));
    }

    private Robot findRobot(Long robotId) {
        return robotRepository.findById(robotId).orElseThrow(() -> new NotFoundException("Robot " + robotId + " not found"));
    }

    private RobotDto robotDto(Robot robot) {
        return RobotDto.from(robot, stateRegistry.get(robot.getId()).orElse(null));
    }
}
