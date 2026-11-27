package com.yang.armops.missions;

import com.yang.armops.gateway.JointTarget;
import com.yang.armops.gateway.RobotCommandRejectedException;
import com.yang.armops.gateway.RobotEndpoint;
import com.yang.armops.gateway.RobotGateway;
import com.yang.armops.gateway.RobotSnapshot;
import com.yang.armops.gateway.RobotUnreachableException;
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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Drives a mission run on the robot, step by step:
 *
 * <pre>
 *   for each step:  gateway.startMove(pose)   (web_console: /api/plan + /api/execute)
 *                   poll gateway.fetchState    until the arm reports it arrived,
 *                                              failed, timed out, or we cancel it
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
                .description("Time for one mission step (plan + move)")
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
        var targets = plan.targets();
        try {
            for (int i = 0; i < targets.size(); i++) {
                if (cancel.get()) {
                    throw new RunCanceledException();
                }
                runService.updateProgress(plan.runId(), i + 1, "Step " + (i + 1) + "/" + targets.size());
                var sample = Timer.start();
                gateway.startMove(robot, targets.get(i));
                waitUntilArrived(robot, targets.get(i), cancel);
                sample.stop(stepTimer);
            }
            runService.finish(plan.runId(), MissionStatus.SUCCEEDED, "Completed " + targets.size() + " steps");
        } catch (RunCanceledException ex) {
            runService.finish(plan.runId(), MissionStatus.CANCELED, "Canceled by operator");
        } catch (RobotCommandRejectedException ex) {
            // The robot refused the command, so it is not moving because of us.
            log.warn("Run {} failed: {}", plan.runId(), ex.getMessage());
            runService.finish(plan.runId(), MissionStatus.FAILED, ex.getMessage());
        } catch (RobotUnreachableException | MotionFailedException ex) {
            // Outcome uncertain (e.g. /api/execute timed out after the arm accepted it,
            // or we lost the connection mid-move): try to stop the arm before releasing it.
            // A robot-reported "failed:*" is not uncertain and must not be overwritten
            // with "failed:cancelled" (it may be a latched emergency stop).
            if (!(ex instanceof MotionFailedException failed) || failed.uncertain) {
                safeCancel(robot);
            }
            log.warn("Run {} failed: {}", plan.runId(), ex.getMessage());
            runService.finish(plan.runId(), MissionStatus.FAILED, ex.getMessage());
        } catch (RuntimeException ex) {
            log.error("Run {} crashed", plan.runId(), ex);
            safeCancel(robot);
            runService.finish(plan.runId(), MissionStatus.FAILED, "Internal error: " + ex.getMessage());
        }
    }

    /**
     * Follows one move until the arm is at the target.
     *
     * <p>Tricky part: right after /api/execute the robot may still show the
     * previous status ("finish:joint_target" of the last step, or a stale
     * "failed:cancelled"), because mission_node has not picked up the command
     * yet. So a "failed" only counts after we saw the arm busy or after
     * start-grace, and "arrived" means the joints are really at the target.
     */
    private void waitUntilArrived(RobotEndpoint robot, JointTarget target, AtomicBoolean cancel) {
        long start = System.nanoTime();
        long deadline = start + properties.stepTimeout().toNanos();
        long grace = properties.startGrace().toNanos();
        boolean sawBusy = false;
        int unreachable = 0;

        while (true) {
            if (cancel.get()) {
                safeCancel(robot);
                throw new RunCanceledException();
            }
            if (System.nanoTime() > deadline) {
                throw new MotionFailedException("Step timed out after " + properties.stepTimeout().toSeconds() + " s", true);
            }
            sleep();

            RobotSnapshot snapshot;
            try {
                snapshot = gateway.fetchState(robot);
                unreachable = 0;
            } catch (RobotUnreachableException ex) {
                if (++unreachable >= 5) {
                    throw new MotionFailedException("Lost connection to " + robot.name(), true);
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
            boolean atTarget = snapshot.isNear(target.joints(), properties.jointTolerance());
            if (atTarget && (sawBusy || status.isFinished() || pastGrace)) {
                return;
            }
            if (sawBusy) {
                throw new MotionFailedException(robot.name() + " stopped (" + status.raw() + ") before reaching the target", false);
            }
        }
    }

    private void safeCancel(RobotEndpoint robot) {
        try {
            gateway.cancel(robot);
        } catch (RuntimeException ex) {
            log.warn("Could not send cancel to {}: {}", robot.name(), ex.getMessage());
        }
    }

    private void sleep() {
        try {
            Thread.sleep(properties.pollInterval().toMillis());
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
