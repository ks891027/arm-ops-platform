package com.yang.armops.missions;

import com.yang.armops.gateway.MotionCommand;
import com.yang.armops.gateway.MoveHandle;
import com.yang.armops.gateway.RobotCommandRejectedException;
import com.yang.armops.gateway.RobotEndpoint;
import com.yang.armops.gateway.RobotGateway;
import com.yang.armops.gateway.RobotSnapshot;
import com.yang.armops.gateway.RobotUnreachableException;
import com.yang.armops.gateway.TcpPose;
import com.yang.armops.programs.ProgramException;
import com.yang.armops.programs.ProgramHost;
import com.yang.armops.programs.ProgramInterpreter;
import com.yang.armops.programs.SavedPose;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs a mission on the robot: the mission's program is interpreted by
 * {@link ProgramInterpreter}, and every move goes through the gateway:
 *
 * <pre>
 *   gateway.startMove(command)     (/api/plan + /api/execute)
 *   poll gateway.fetchState        until the arm arrived, failed, timed out, or we cancel
 * </pre>
 *
 * It reacts to events only after the transaction that created them commits
 * ({@link TransactionalEventListener}), so it never sees a run that is not in
 * the database yet.
 */
@Slf4j
@Component
public class MissionExecutor {
    private final MissionRunService runService;
    private final RobotGateway gateway;
    private final MissionProperties properties;
    private final ThreadPoolTaskExecutor taskExecutor;
    private final SimpMessagingTemplate messaging;
    private final Timer stepTimer;
    private final Map<Long, AtomicBoolean> cancelFlags = new ConcurrentHashMap<>();

    public MissionExecutor(MissionRunService runService, RobotGateway gateway, MissionProperties properties,
                           @Qualifier("missionTaskExecutor") ThreadPoolTaskExecutor taskExecutor,
                           SimpMessagingTemplate messaging, MeterRegistry meterRegistry) {
        this.runService = runService;
        this.gateway = gateway;
        this.properties = properties;
        this.taskExecutor = taskExecutor;
        this.messaging = messaging;
        this.stepTimer = Timer.builder("armops.mission.step.duration")
                .description("Time for one move (plan + motion)")
                .publishPercentileHistogram()
                .register(meterRegistry);
    }

    @TransactionalEventListener
    public void onRunQueued(RunEvents.RunQueued event) {
        cancelFlags.put(event.runId(), new AtomicBoolean(false));
        try {
            taskExecutor.execute(() -> execute(event.runId()));
        } catch (TaskRejectedException ex) {
            // Otherwise the committed QUEUED run would hold the robot forever.
            cancelFlags.remove(event.runId());
            log.error("Executor is full, failing run {}", event.runId());
            runService.failUnstarted(event.runId(), "Server is busy, please retry");
        }
    }

    @TransactionalEventListener
    public void onCancelRequested(RunEvents.CancelRequested event) {
        cancelFlags.computeIfAbsent(event.runId(), id -> new AtomicBoolean()).set(true);
    }

    /** Pushes every run change to the browsers. */
    @TransactionalEventListener
    public void onRunChanged(RunEvents.RunChanged event) {
        messaging.convertAndSend("/topic/runs", event.run());
    }

    /** Program output, for the editor's console. */
    @TransactionalEventListener
    public void onRunLogged(RunEvents.RunLogged event) {
        messaging.convertAndSend("/topic/runs/" + event.log().runId() + "/logs", event.log());
    }

    void execute(Long runId) {
        try {
            var plan = runService.markRunning(runId);
            if (plan.isEmpty()) {
                return; // canceled before it started
            }
            run(plan.get(), cancelFlags.computeIfAbsent(runId, id -> new AtomicBoolean()));
        } catch (OptimisticLockingFailureException ex) {
            log.info("Run {} changed concurrently (probably canceled) before it started", runId);
        } finally {
            cancelFlags.remove(runId);
        }
    }

    private void run(RunPlan plan, AtomicBoolean cancel) {
        var robot = plan.robot();
        var host = new Host(plan, cancel);
        try {
            new ProgramInterpreter(host).run(plan.program());
            runService.finish(plan.runId(), MissionStatus.SUCCEEDED, "Completed, " + host.moves + " moves");
        } catch (RunCanceledException ex) {
            runService.finish(plan.runId(), MissionStatus.CANCELED, "Canceled by operator", host.block);
        } catch (ProgramException ex) {
            // a mistake in the program (bad value, missing pose...): the arm is not moving
            log.info("Run {} stopped by its program: {}", plan.runId(), ex.getMessage());
            var block = ex.blockId() != null ? ex.blockId() : host.block;
            runService.appendLog(plan.runId(), block, "ERROR", ex.getMessage());
            runService.finish(plan.runId(), MissionStatus.FAILED, ex.getMessage(), block);
        } catch (RobotCommandRejectedException ex) {
            // The robot refused the command (e.g. pose out of reach), so it is not moving because of us.
            log.warn("Run {} failed: {}", plan.runId(), ex.getMessage());
            runService.appendLog(plan.runId(), host.block, "ERROR", ex.getMessage());
            runService.finish(plan.runId(), MissionStatus.FAILED, ex.getMessage(), host.block);
        } catch (RobotUnreachableException | MotionFailedException ex) {
            // Outcome uncertain (e.g. /api/execute timed out after the arm accepted it,
            // or we lost the connection mid-move): try to stop the arm before releasing it.
            // A robot-reported "failed:*" is not uncertain and must not be overwritten
            // with "failed:cancelled" (it may be a latched emergency stop).
            if (!(ex instanceof MotionFailedException failed) || failed.uncertain) {
                safeCancel(robot);
            }
            log.warn("Run {} failed: {}", plan.runId(), ex.getMessage());
            runService.appendLog(plan.runId(), host.block, "ERROR", ex.getMessage());
            runService.finish(plan.runId(), MissionStatus.FAILED, ex.getMessage(), host.block);
        } catch (RuntimeException ex) {
            log.error("Run {} crashed", plan.runId(), ex);
            safeCancel(robot);
            runService.finish(plan.runId(), MissionStatus.FAILED, "Internal error: " + ex.getMessage(), host.block);
        }
    }

    /** The program's view of the robot. */
    private final class Host implements ProgramHost {
        private final RunPlan plan;
        private final AtomicBoolean cancel;
        private int moves;
        private String block;

        Host(RunPlan plan, AtomicBoolean cancel) {
            this.plan = plan;
            this.cancel = cancel;
        }

        @Override
        public void beforeStatement(String blockId) {
            block = blockId;
            if (cancel.get()) {
                throw new RunCanceledException();
            }
        }

        @Override
        public void move(String blockId, MotionCommand command) {
            moves++;
            runService.updateProgress(plan.runId(), moves, blockId, "Move " + moves + ": " + describe(command));
            var sample = Timer.start();
            var handle = gateway.startMove(plan.robot(), command);
            waitUntilDone(plan.robot(), handle, command, cancel);
            sample.stop(stepTimer);
        }

        @Override
        public SavedPose savedPose(String blockId, long poseId) {
            var pose = plan.poses().get(poseId);
            if (pose == null) {
                throw new ProgramException(blockId, "Pose " + poseId + " no longer exists");
            }
            return pose;
        }

        @Override
        public int jointCount(String blockId) {
            return plan.home() == null ? -1 : plan.home().size();
        }

        @Override
        public List<Double> homePose(String blockId) {
            if (plan.home() == null) {
                throw new ProgramException(blockId, "This robot has no robot model, so it has no home pose");
            }
            return plan.home();
        }

        @Override
        public TcpPose tcp(String blockId) {
            var tcp = gateway.fetchState(plan.robot()).tcp();
            if (tcp == null) {
                throw new ProgramException(blockId, "This robot does not report its tool position");
            }
            return tcp;
        }

        @Override
        public void setTool(String blockId, boolean closed) {
            gateway.setIo(plan.robot(), "tool", closed ? 1 : 0);
            runService.updateProgress(plan.runId(), moves, blockId, closed ? "Tool closed" : "Tool opened");
        }

        @Override
        public void sleep(String blockId, double seconds) {
            runService.updateProgress(plan.runId(), moves, blockId, "Waiting " + seconds + " s");
            long end = System.nanoTime() + (long) (seconds * 1e9);
            while (System.nanoTime() < end) {
                if (cancel.get()) {
                    throw new RunCanceledException();
                }
                pause(Math.min(100, Math.max(1, (end - System.nanoTime()) / 1_000_000)));
            }
        }

        @Override
        public void log(String blockId, String message) {
            runService.appendLog(plan.runId(), blockId, "INFO", message);
        }
    }

    /**
     * Follows one move until it is done.
     *
     * <p>With a motion id (simulation runtime) the robot says exactly which
     * command a status belongs to. Without one (a simpler robot API), the status may
     * still be the previous step's ("finish:..." or a stale "failed:..."),
     * because the robot has not picked up the command yet: a "failed" only
     * counts after we saw the arm busy or after start-grace, and "arrived"
     * means the joints are really at the target.
     */
    private void waitUntilDone(RobotEndpoint robot, MoveHandle handle, MotionCommand command, AtomicBoolean cancel) {
        long start = System.nanoTime();
        long deadline = start + properties.stepTimeout().toNanos();
        long grace = properties.startGrace().toNanos();
        List<Double> targetJoints = command instanceof MotionCommand.JointMove j ? j.joints() : null;
        boolean sawBusy = false;
        int unreachable = 0;

        while (true) {
            if (cancel.get()) {
                safeCancel(robot);
                throw new RunCanceledException();
            }
            if (System.nanoTime() > deadline) {
                throw new MotionFailedException("Move timed out after " + properties.stepTimeout().toSeconds() + " s", true);
            }
            pause(properties.pollInterval().toMillis());

            RobotSnapshot snapshot;
            try {
                snapshot = gateway.fetchState(robot);
                unreachable = 0;
            } catch (RobotUnreachableException ex) {
                if (++unreachable >= 5) {
                    throw new MotionFailedException("Lost connection to " + robot.name(), true);
                }
                continue;
            } catch (RobotCommandRejectedException ex) {
                // The arm was already moving when the status read was refused, so unlike a
                // rejected plan this is not "the arm is idle": treat it as uncertain and stop it.
                throw new MotionFailedException(ex.getMessage(), true);
            }

            if (handle.motionId() != null) {
                var motion = snapshot.motion();
                if (motion == null || motion.id() < handle.motionId()) {
                    continue; // not visible yet
                }
                if (motion.id() > handle.motionId()) {
                    throw new MotionFailedException(robot.name() + " started another motion meanwhile", true);
                }
                if (motion.isFinished()) {
                    return;
                }
                if (motion.isFailed()) {
                    throw new MotionFailedException(robot.name() + " reported failed:" + motion.detail(), false);
                }
                continue;
            }

            var status = snapshot.status();
            boolean pastGrace = System.nanoTime() - start > grace;
            if (status.isBusy()) {
                sawBusy = true;
                continue;
            }
            if (status.isFailed() && (sawBusy || pastGrace)) {
                throw new MotionFailedException(robot.name() + " reported " + status.raw(), false);
            }
            boolean arrived = targetJoints == null
                    ? status.isFinished() && sawBusy
                    : snapshot.isNear(targetJoints, properties.jointTolerance());
            if (arrived && (sawBusy || status.isFinished() || pastGrace)) {
                return;
            }
            if (sawBusy) {
                throw new MotionFailedException(robot.name() + " stopped (" + status.raw() + ") before reaching the target", false);
            }
        }
    }

    private static String describe(MotionCommand command) {
        var motion = command.motion().name();
        var speed = Math.round(command.velocity() * 100) + "%";
        return switch (command) {
            case MotionCommand.JointMove m -> motion + " to joints " + degrees(m.joints()) + " at " + speed;
            case MotionCommand.PoseMove m -> motion + " to " + millimetres(m.xyz()) + " at " + speed;
            case MotionCommand.RelativeMove m -> motion + " by " + millimetres(m.xyz()) + " at " + speed;
        };
    }

    private static String degrees(List<Double> radians) {
        return radians.stream().map(r -> String.format(Locale.ROOT, "%.1f", Math.toDegrees(r))).toList() + "°";
    }

    private static String millimetres(List<Double> metres) {
        return metres.stream().map(m -> String.format(Locale.ROOT, "%.1f", m * 1000)).toList() + " mm";
    }

    private void safeCancel(RobotEndpoint robot) {
        try {
            gateway.cancel(robot);
        } catch (RuntimeException ex) {
            log.warn("Could not send cancel to {}: {}", robot.name(), ex.getMessage());
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MotionFailedException("Interrupted", true);
        }
    }

    static class RunCanceledException extends RuntimeException {
    }

    static class MotionFailedException extends RuntimeException {
        /** true = we do not know whether the arm is still moving, so it must be told to stop. */
        final boolean uncertain;

        MotionFailedException(String message, boolean uncertain) {
            super(message);
            this.uncertain = uncertain;
        }
    }
}
