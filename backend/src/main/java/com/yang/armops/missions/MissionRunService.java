package com.yang.armops.missions;

import com.yang.armops.audit.AuditService;
import com.yang.armops.auth.CurrentUser;
import com.yang.armops.common.ConflictException;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.robots.RobotLiveState;
import com.yang.armops.robots.RobotService;
import com.yang.armops.robots.RobotStateRegistry;
import com.yang.armops.gateway.ArmStatus;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;

/**
 * All database changes to mission runs go through here, one short transaction
 * each. The long-running part (talking to the robot) lives in MissionExecutor
 * and never holds a transaction open.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MissionRunService {
    /** A live state older than this means the poller has lost track of the robot. */
    private static final Duration STALE_AFTER = Duration.ofSeconds(5);
    private static final EnumSet<MissionStatus> ACTIVE = EnumSet.of(MissionStatus.QUEUED, MissionStatus.RUNNING);

    private final MissionRunRepository runRepository;
    private final MissionService missionService;
    private final RobotService robotService;
    private final RobotStateRegistry stateRegistry;
    private final AuditService auditService;
    private final ApplicationEventPublisher events;
    private final MeterRegistry meterRegistry;

    @Transactional(readOnly = true)
    public Page<MissionRunDto> list(Long robotId, Pageable pageable) {
        var page = robotId == null
                ? runRepository.findAllByOrderByIdDesc(pageable)
                : runRepository.findByRobotIdOrderByIdDesc(robotId, pageable);
        return page.map(MissionRunDto::from);
    }

    @Transactional(readOnly = true)
    public MissionRunDto get(Long runId) {
        return MissionRunDto.from(find(runId));
    }

    @Transactional
    public MissionRunDto start(Long missionId, Long robotId) {
        var mission = missionService.find(missionId);
        var robot = robotService.find(robotId);
        if (!robot.isEnabled()) {
            throw new ConflictException(robot.getName() + " is disabled");
        }
        var live = stateRegistry.get(robotId)
                .filter(RobotLiveState::online)
                .filter(s -> s.updatedAt().isAfter(Instant.now().minus(STALE_AFTER)))
                .orElseThrow(() -> new ConflictException(robot.getName() + " is offline"));
        if (ArmStatus.parse(live.armStatus()).isBusy()) {
            throw new ConflictException(robot.getName() + " is busy (" + live.armStatus() + ")");
        }
        // Friendly check first; the unique index on active_robot_id is the real guard
        // when two operators press "start" at the same moment.
        if (runRepository.existsByRobotIdAndStatusIn(robotId, ACTIVE)) {
            throw new ConflictException(robot.getName() + " already has an active run");
        }

        var run = new MissionRun(mission, robot, CurrentUser.id());
        try {
            runRepository.saveAndFlush(run);
        } catch (DataIntegrityViolationException ex) {
            throw new ConflictException(robot.getName() + " already has an active run");
        }

        auditService.record("RUN_STARTED", "mission_run", run.getId(),
                "mission=" + mission.getName() + " robot=" + robot.getName());
        events.publishEvent(new RunEvents.RunQueued(run.getId()));
        return publishChange(run);
    }

    @Transactional
    public MissionRunDto cancel(Long runId) {
        var run = find(runId);
        switch (run.getStatus()) {
            case QUEUED -> {
                run.transitionTo(MissionStatus.CANCELED, "Canceled before start");
                auditService.record("RUN_CANCELED", "mission_run", runId, null);
            }
            case RUNNING -> {
                // The executor stops the arm and then marks the run CANCELED.
                auditService.record("RUN_CANCEL_REQUESTED", "mission_run", runId, null);
                events.publishEvent(new RunEvents.CancelRequested(runId));
            }
            default -> throw new ConflictException("Run " + runId + " is already " + run.getStatus());
        }
        return publishChange(run);
    }

    // ---- called by MissionExecutor (background thread, no user) ----

    /** QUEUED -> RUNNING. Empty if the run was canceled in the meantime. */
    @Transactional
    public Optional<RunPlan> markRunning(Long runId) {
        var run = find(runId);
        if (run.getStatus() != MissionStatus.QUEUED) {
            return Optional.empty();
        }
        run.transitionTo(MissionStatus.RUNNING, null);
        var mission = missionService.find(run.getMission().getId());
        var targets = mission.getSteps().stream().map(MissionStep::toTarget).toList();
        publishChange(run);
        return Optional.of(new RunPlan(runId, run.getRobot().toEndpoint(), targets));
    }

    @Transactional
    public void updateProgress(Long runId, int step, String message) {
        var run = find(runId);
        run.setCurrentStep(step);
        run.setMessage(message);
        publishChange(run);
    }

    @Transactional
    public void finish(Long runId, MissionStatus status, String message) {
        var run = find(runId);
        run.transitionTo(status, message);
        auditService.record("RUN_" + status, "mission_run", runId, message);
        meterRegistry.counter("armops.mission.runs", "status", status.name()).increment();
        publishChange(run);
    }

    /**
     * Used when the executor could not even accept the run. Called from an
     * after-commit listener, where a plain @Transactional method would join the
     * already-committed transaction and never write: hence REQUIRES_NEW.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failUnstarted(Long runId, String message) {
        var run = find(runId);
        if (run.getStatus() == MissionStatus.QUEUED) {
            run.transitionTo(MissionStatus.FAILED, message);
            meterRegistry.counter("armops.mission.runs", "status", MissionStatus.FAILED.name()).increment();
            publishChange(run);
        }
    }

    /**
     * After a crash or redeploy nobody is driving runs that were active: mark
     * them FAILED so the robots are not blocked forever by active_robot_id.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void failInterruptedRuns() {
        for (var run : runRepository.findByStatusIn(ACTIVE)) {
            log.warn("Run {} was {} when the backend stopped; marking it FAILED", run.getId(), run.getStatus());
            run.transitionTo(MissionStatus.FAILED, "Interrupted: backend restarted");
        }
    }

    private MissionRun find(Long runId) {
        return runRepository.findById(runId).orElseThrow(() -> new NotFoundException("Run " + runId + " not found"));
    }

    private MissionRunDto publishChange(MissionRun run) {
        var dto = MissionRunDto.from(run);
        events.publishEvent(new RunEvents.RunChanged(dto));
        return dto;
    }
}
