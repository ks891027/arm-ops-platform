package com.yang.armops.comparisons;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yang.armops.audit.AuditService;
import com.yang.armops.auth.CurrentUser;
import com.yang.armops.common.ConflictException;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.gateway.ArmStatus;
import com.yang.armops.missions.MissionRunDto;
import com.yang.armops.missions.MissionRunService;
import com.yang.armops.missions.MissionService;
import com.yang.armops.missions.MissionStatus;
import com.yang.armops.models.RobotModelService;
import com.yang.armops.models.SimulationService;
import com.yang.armops.robots.RobotStateRegistry;
import com.yang.armops.scenes.SceneRepository;
import com.yang.armops.scenes.SceneService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Multi-arm comparisons: the same mission, in the same scene, on several
 * arms. Arms run one after the other on the shared simulators (start the arm
 * in the scene, wait until it is loaded, run, record the result), so a
 * comparison never needs more than one free simulator. Comparisons queue up
 * on a single worker thread.
 */
@Slf4j
@Service
public class ComparisonService {
    private static final Duration LOAD_TIMEOUT = Duration.ofMinutes(3);
    private static final Duration RUN_TIMEOUT = Duration.ofHours(2);
    private static final long POLL_MS = 500;

    private final ComparisonRepository repository;
    private final MissionService missionService;
    private final MissionRunService runService;
    private final RobotModelService modelService;
    private final SceneService sceneService;
    private final SceneRepository sceneRepository;
    private final SimulationService simulationService;
    private final RobotStateRegistry stateRegistry;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transaction;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "comparison"));
    private final Set<Long> cancelRequested = ConcurrentHashMap.newKeySet();

    public ComparisonService(ComparisonRepository repository, MissionService missionService, MissionRunService runService,
                             RobotModelService modelService, SceneService sceneService, SceneRepository sceneRepository,
                             SimulationService simulationService, RobotStateRegistry stateRegistry,
                             AuditService auditService, ObjectMapper objectMapper, TransactionTemplate transaction) {
        this.repository = repository;
        this.missionService = missionService;
        this.runService = runService;
        this.modelService = modelService;
        this.sceneService = sceneService;
        this.sceneRepository = sceneRepository;
        this.simulationService = simulationService;
        this.stateRegistry = stateRegistry;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.transaction = transaction;
    }

    public ComparisonDto start(StartComparisonRequest request) {
        var comparison = transaction.execute(status -> {
            var mission = missionService.find(request.missionId());
            if (request.sceneId() != null) {
                sceneService.find(request.sceneId());
            }
            var entries = new ArrayList<ComparisonEntry>();
            for (var modelId : request.modelIds().stream().distinct().toList()) {
                entries.add(ComparisonEntry.pending(modelId, modelService.find(modelId).getName()));
            }
            var c = new Comparison();
            c.setMissionId(mission.getId());
            c.setSceneId(request.sceneId());
            c.setStatus(Comparison.Status.QUEUED);
            c.setResults(json(entries));
            c.setCreatedBy(CurrentUser.id());
            repository.saveAndFlush(c);
            auditService.record("COMPARISON_STARTED", "comparison", c.getId(),
                    "mission=" + mission.getName() + " arms=" + entries.size() + " scene=" + request.sceneId());
            return c;
        });
        // the worker acts as the user who started it (audit log, run "requested by")
        worker.submit(new DelegatingSecurityContextRunnable(() -> run(comparison.getId())));
        return get(comparison.getId());
    }

    public ComparisonDto get(Long id) {
        return transaction.execute(s -> toDto(find(id)));
    }

    public List<ComparisonDto> list(Long missionId) {
        return transaction.execute(s -> (missionId == null ? repository.findTop20ByOrderByIdDesc()
                : repository.findTop20ByMissionIdOrderByIdDesc(missionId)).stream().map(this::toDto).toList());
    }

    public ComparisonDto cancel(Long id) {
        var dto = get(id);
        if (dto.status() != Comparison.Status.QUEUED && dto.status() != Comparison.Status.RUNNING) {
            throw new ConflictException("Comparison " + id + " is already " + dto.status());
        }
        cancelRequested.add(id);
        dto.entries().stream().filter(e -> "RUNNING".equals(e.status()) && e.runId() != null).findFirst()
                .ifPresent(e -> {
                    try {
                        runService.cancel(e.runId());
                    } catch (ConflictException ignored) {
                        // finished meanwhile
                    }
                });
        transaction.executeWithoutResult(s -> auditService.record("COMPARISON_CANCEL_REQUESTED", "comparison", id, null));
        return dto;
    }

    /** After a restart the worker is gone: mark what was running as failed. */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterrupted() {
        transaction.executeWithoutResult(s -> repository.findByStatusIn(EnumSet.of(Comparison.Status.QUEUED, Comparison.Status.RUNNING))
                .forEach(c -> {
                    var entries = entries(c).stream()
                            .map(e -> e.finished() ? e : e.with("CANCELED", "Interrupted by a server restart")).toList();
                    c.setResults(json(entries));
                    c.setStatus(Comparison.Status.FAILED);
                    c.setFinishedAt(Instant.now());
                }));
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }

    // ------------------------------------------------------------------ worker

    void run(Long id) {
        try {
            update(id, c -> c.setStatus(Comparison.Status.RUNNING));
            var comparison = transaction.execute(s -> find(id));
            var entries = entries(comparison);
            for (int i = 0; i < entries.size(); i++) {
                if (cancelRequested.contains(id)) {
                    setEntry(id, i, entries.get(i).with("CANCELED", "Comparison canceled"));
                    continue;
                }
                setEntry(id, i, runOne(id, i, entries.get(i), comparison.getMissionId(), comparison.getSceneId()));
            }
            var canceled = cancelRequested.remove(id);
            update(id, c -> {
                c.setStatus(canceled ? Comparison.Status.CANCELED : Comparison.Status.DONE);
                c.setFinishedAt(Instant.now());
            });
        } catch (RuntimeException ex) {
            log.error("Comparison {} crashed", id, ex);
            cancelRequested.remove(id);
            update(id, c -> {
                c.setStatus(Comparison.Status.FAILED);
                c.setFinishedAt(Instant.now());
            });
        }
    }

    private ComparisonEntry runOne(Long id, int index, ComparisonEntry entry, Long missionId, Long sceneId) {
        setEntry(id, index, entry.with("LOADING", "Loading the arm into the scene"));
        Long robotId;
        try {
            robotId = simulationService.start(entry.modelId(), sceneId).id();
            var problem = waitUntilLoaded(id, robotId, entry.modelId());
            if (problem != null) {
                return entry.with(cancelRequested.contains(id) ? "CANCELED" : "FAILED", problem);
            }
        } catch (RuntimeException ex) {
            return entry.with("FAILED", ex.getMessage());
        }

        MissionRunDto run;
        try {
            run = runService.start(missionId, robotId, id);
        } catch (RuntimeException ex) {
            return new ComparisonEntry(entry.modelId(), entry.modelName(), robotId, null, "FAILED", ex.getMessage(),
                    null, null, null);
        }
        setEntry(id, index, new ComparisonEntry(entry.modelId(), entry.modelName(), robotId, run.id(), "RUNNING",
                null, null, 0, null));
        var deadline = Instant.now().plus(RUN_TIMEOUT);
        while (run.status() == MissionStatus.QUEUED || run.status() == MissionStatus.RUNNING) {
            if (Instant.now().isAfter(deadline)) {
                runService.cancel(run.id());
            }
            pause();
            run = runService.get(run.id());
        }
        Double seconds = run.startedAt() != null && run.finishedAt() != null
                ? Duration.between(run.startedAt(), run.finishedAt()).toMillis() / 1000.0 : null;
        return new ComparisonEntry(entry.modelId(), entry.modelName(), robotId, run.id(), run.status().name(),
                run.message(), run.status() == MissionStatus.FAILED ? run.currentBlock() : null, run.currentStep(), seconds);
    }

    /** Waits until the runtime reports this model ready and the poller saw it idle; returns a problem or null. */
    private String waitUntilLoaded(Long comparisonId, Long robotId, Long modelId) {
        var deadline = Instant.now().plus(LOAD_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            if (cancelRequested.contains(comparisonId)) {
                return "Comparison canceled";
            }
            try {
                var status = simulationService.status(robotId);
                var state = status.path("status").asText();
                if (state.equals("error")) {
                    return "The arm could not be loaded: " + status.path("error").asText();
                }
                var live = stateRegistry.get(robotId).orElse(null);
                if (state.equals("ready") && status.path("modelId").asLong() == modelId && live != null && live.online()
                        && !ArmStatus.parse(live.armStatus()).hasNoModel() && !ArmStatus.parse(live.armStatus()).isBusy()) {
                    return null;
                }
            } catch (RuntimeException ex) {
                log.debug("Waiting for robot {}: {}", robotId, ex.getMessage());
            }
            pause();
        }
        return "The arm did not finish loading within " + LOAD_TIMEOUT.toMinutes() + " minutes";
    }

    // ------------------------------------------------------------------ persistence

    private void setEntry(Long id, int index, ComparisonEntry entry) {
        update(id, c -> {
            var entries = new ArrayList<>(entries(c));
            entries.set(index, entry);
            c.setResults(json(entries));
        });
    }

    private void update(Long id, java.util.function.Consumer<Comparison> change) {
        transaction.executeWithoutResult(s -> change.accept(find(id)));
    }

    private Comparison find(Long id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException("Comparison " + id + " not found"));
    }

    private ComparisonDto toDto(Comparison c) {
        String missionName;
        try {
            missionName = missionService.find(c.getMissionId()).getName();
        } catch (NotFoundException ex) {
            missionName = null;
        }
        var sceneName = c.getSceneId() == null ? null
                : sceneRepository.findById(c.getSceneId()).map(scene -> scene.getName()).orElse(null);
        return new ComparisonDto(c.getId(), c.getMissionId(), missionName, c.getSceneId(), sceneName, c.getStatus(),
                entries(c), c.getCreatedAt(), c.getFinishedAt());
    }

    private List<ComparisonEntry> entries(Comparison c) {
        try {
            return objectMapper.readValue(c.getResults(), new TypeReference<>() {});
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void pause() {
        try {
            Thread.sleep(POLL_MS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", ex);
        }
    }
}
