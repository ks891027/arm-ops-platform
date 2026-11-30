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
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yang.armops.gateway.MotionType;
import com.yang.armops.gateway.Speed;
import com.yang.armops.models.RobotModelService;
import com.yang.armops.poses.PoseRepository;
import com.yang.armops.programs.Program;
import com.yang.armops.programs.ProgramParser;
import com.yang.armops.programs.ProgramPoses;
import com.yang.armops.programs.SavedPose;
import com.yang.armops.robots.Robot;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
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
    private final RunLogRepository logRepository;
    private final PoseRepository poseRepository;
    private final RobotModelService modelService;
    private final ObjectMapper objectMapper;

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
        return start(missionId, robotId, null);
    }

    /** @param comparisonId set when a multi-arm comparison starts the run */
    @Transactional
    public MissionRunDto start(Long missionId, Long robotId, Long comparisonId) {
        var mission = missionService.find(missionId);
        var robot = robotService.find(robotId);
        if (!robot.isEnabled()) {
            throw new ConflictException(robot.getName() + " is disabled");
        }
        var live = stateRegistry.get(robotId)
                .filter(RobotLiveState::online)
                .filter(s -> s.updatedAt().isAfter(Instant.now().minus(STALE_AFTER)))
                .orElseThrow(() -> new ConflictException(robot.getName() + " is offline"));
        if (ArmStatus.parse(live.armStatus()).hasNoModel()) {
            throw new ConflictException(robot.getName() + " has no robot model loaded (" + live.armStatus()
                    + "); it is reloaded automatically, try again in a few seconds");
        }
        if (ArmStatus.parse(live.armStatus()).isBusy()) {
            throw new ConflictException(robot.getName() + " is busy (" + live.armStatus() + ")");
        }
        // Friendly check first; the unique index on active_robot_id is the real guard
        // when two operators press "start" at the same moment.
        if (runRepository.existsByRobotIdAndStatusIn(robotId, ACTIVE)) {
            throw new ConflictException(robot.getName() + " already has an active run");
        }

        var run = new MissionRun(mission, robot, CurrentUser.id());
        run.setSceneId(robot.getSceneId());
        run.setComparisonId(comparisonId);
        robot.setLastUsedAt(Instant.now());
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

    /**
     * QUEUED -> RUNNING, and everything the executor needs: the program (a
     * step mission becomes an equivalent program), the saved poses it uses
     * and the robot's home pose. Empty if the run was canceled in the meantime.
     */
    @Transactional
    public Optional<RunPlan> markRunning(Long runId) {
        var run = find(runId);
        if (run.getStatus() != MissionStatus.QUEUED) {
            return Optional.empty();
        }
        run.transitionTo(MissionStatus.RUNNING, null);
        var mission = missionService.find(run.getMission().getId());
        var program = mission.getProgram() != null ? parse(mission.getProgram()) : fromSteps(mission);
        var poses = new HashMap<Long, SavedPose>();
        for (var poseId : ProgramPoses.referenced(program)) {
            poseRepository.findById(poseId).ifPresent(p -> poses.put(poseId, new SavedPose(p.getName(), p.getJoints(), p.getTcp())));
        }
        publishChange(run);
        return Optional.of(new RunPlan(runId, run.getRobot().toEndpoint(), program, poses, home(run.getRobot())));
    }

    @Transactional
    public void updateProgress(Long runId, int step, String blockId, String message) {
        var run = find(runId);
        run.setCurrentStep(step);
        run.setCurrentBlock(blockId);
        run.setMessage(message);
        publishChange(run);
    }

    @Transactional
    public void finish(Long runId, MissionStatus status, String message) {
        finish(runId, status, message, null);
    }

    /** @param blockId block the program failed on; kept so the editor can show it */
    @Transactional
    public void finish(Long runId, MissionStatus status, String message, String blockId) {
        var run = find(runId);
        run.transitionTo(status, message);
        if (blockId != null) {
            run.setCurrentBlock(blockId);
        }
        auditService.record("RUN_" + status, "mission_run", runId, message);
        meterRegistry.counter("armops.mission.runs", "status", status.name()).increment();
        publishChange(run);
    }

    @Transactional
    public void appendLog(Long runId, String blockId, String level, String message) {
        var log = new RunLog();
        log.setRunId(runId);
        log.setBlockId(blockId);
        log.setLevel(level);
        log.setMessage(message.length() > 500 ? message.substring(0, 497) + "..." : message);
        logRepository.save(log);
        events.publishEvent(new RunEvents.RunLogged(RunLogDto.from(log)));
    }

    @Transactional(readOnly = true)
    public List<RunLogDto> logs(Long runId) {
        find(runId);
        return logRepository.findTop500ByRunIdOrderByIdAsc(runId).stream().map(RunLogDto::from).toList();
    }

    private Program parse(String json) {
        try {
            return ProgramParser.parse(objectMapper.readTree(json));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored program is not valid JSON", e);
        }
    }

    /** Old-style mission: set the step's speed, then go to its pose. */
    private static Program fromSteps(Mission mission) {
        var body = new ArrayList<Program.Stmt>();
        for (var step : mission.getSteps()) {
            var id = "step-" + step.getStepOrder();
            body.add(new Program.SetSpeed(id, new Program.Num(step.getSpeed() == Speed.HIGH ? 30 : 10)));
            body.add(new Program.MoveSavedPose(id, step.getPose().getId(), false, MotionType.PTP));
        }
        return new Program(body);
    }

    /** Home pose from the robot model (zeros clamped into the limits when none is set). */
    private List<Double> home(Robot robot) {
        if (robot.getModelId() == null) {
            return null; // a robot without a model (API / tests): no home, no joint count
        }
        var model = modelService.find(robot.getModelId());
        var params = modelService.params(model);
        if (params.homePose() != null) {
            return params.homePose();
        }
        // no home set: zero, clamped into each joint's limits (0 is outside some arms' ranges)
        return modelService.structure(model).armJoints(params.baseLink(), params.tipLink()).stream()
                .map(j -> j.lower() == null || j.upper() == null || j.type().equals("continuous")
                        ? 0.0 : Math.min(Math.max(0.0, j.lower()), j.upper()))
                .toList();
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
