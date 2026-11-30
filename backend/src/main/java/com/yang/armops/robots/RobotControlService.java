package com.yang.armops.robots;

import com.yang.armops.common.ConflictException;
import com.yang.armops.gateway.ArmStatus;
import com.yang.armops.gateway.MotionCommand;
import com.yang.armops.gateway.MoveHandle;
import com.yang.armops.gateway.RobotGateway;
import com.yang.armops.missions.MissionRunRepository;
import com.yang.armops.missions.MissionStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;

/**
 * Hands-on control from the arm page. Never while a task runs on the arm:
 * the task owns it then (stop is always allowed).
 */
@Service
@RequiredArgsConstructor
public class RobotControlService {
    private final RobotService robotService;
    private final RobotRepository robotRepository;
    private final RobotStateRegistry stateRegistry;
    private final MissionRunRepository runRepository;
    private final RobotGateway gateway;
    private final TransactionTemplate transaction;

    public MoveHandle move(Long robotId, ManualMoveRequest request) {
        var robot = ready(robotId);
        var velocity = request.velocity() / 100.0;
        MotionCommand command = switch (request.type()) {
            case "joint" -> {
                if (request.joints() == null || request.joints().isEmpty()) {
                    throw new IllegalArgumentException("joints are required");
                }
                yield new MotionCommand.JointMove(request.joints(), request.motion(), velocity);
            }
            case "pose" -> new MotionCommand.PoseMove(required(request.xyz(), "xyz"), required(request.rpy(), "rpy"),
                    request.motion(), velocity);
            default -> new MotionCommand.RelativeMove(required(request.xyz(), "xyz"),
                    request.rpy() == null ? List.of(0.0, 0.0, 0.0) : request.rpy(), request.motion(), velocity);
        };
        return gateway.startMove(robot.toEndpoint(), command);
    }

    public void setIo(Long robotId, String pin, int state) {
        var robot = ready(robotId);
        gateway.setIo(robot.toEndpoint(), pin, state);
    }

    /** Stops the current motion (also a task's: the task then fails). */
    public void stop(Long robotId) {
        var robot = transaction.execute(s -> robotService.find(robotId));
        requireSimulating(robot);
        gateway.cancel(robot.toEndpoint());
    }

    private Robot ready(Long robotId) {
        var robot = transaction.execute(s -> {
            var r = robotService.find(robotId);
            requireSimulating(r);
            if (runRepository.existsByRobotIdAndStatusIn(robotId, EnumSet.of(MissionStatus.QUEUED, MissionStatus.RUNNING))) {
                throw new ConflictException(r.getName() + " is running a task; stop the task first");
            }
            r.setLastUsedAt(Instant.now());
            return robotRepository.save(r);
        });
        var live = stateRegistry.get(robotId).orElse(null);
        if (live == null || !live.online()) {
            throw new ConflictException(robot.getName() + " is not ready yet");
        }
        var status = ArmStatus.parse(live.armStatus());
        if (status.hasNoModel() || status.state().equals("loading")) {
            throw new ConflictException(robot.getName() + " is loading (" + live.armStatus() + ")");
        }
        return robot;
    }

    private static void requireSimulating(Robot robot) {
        if (!robot.isEnabled() || robot.getBaseUrl() == null) {
            throw new ConflictException(robot.getName() + " is not simulating; start it first");
        }
    }

    private static List<Double> required(List<Double> values, String name) {
        if (values == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        return values;
    }
}
