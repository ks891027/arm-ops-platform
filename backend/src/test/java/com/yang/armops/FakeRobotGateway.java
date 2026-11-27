package com.yang.armops;

import com.yang.armops.gateway.ArmStatus;
import com.yang.armops.gateway.JointTarget;
import com.yang.armops.gateway.RobotCommandRejectedException;
import com.yang.armops.gateway.RobotEndpoint;
import com.yang.armops.gateway.RobotGateway;
import com.yang.armops.gateway.RobotSnapshot;
import com.yang.armops.gateway.RobotUnreachableException;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory arm for integration tests: behaves like web_console (status flips
 * to executing shortly after the command, then finish/failed), with knobs to
 * make the next move fail, move slowly, or go offline.
 */
public class FakeRobotGateway implements RobotGateway {
    public static class Arm {
        volatile List<Double> joints = List.of(0.0, -1.57, 1.57, -1.57, -1.57, 0.0);
        public volatile String status = "idle:";
        volatile int motionId;
        public volatile boolean online = true;
        public volatile boolean failNextMove;
        public volatile long moveMillis = 200;
    }

    private final Map<String, Arm> arms = new ConcurrentHashMap<>();

    public Arm arm(String baseUrl) {
        return arms.computeIfAbsent(baseUrl, url -> new Arm());
    }

    @Override
    public RobotSnapshot fetchState(RobotEndpoint robot) {
        var arm = arm(robot.baseUrl());
        if (!arm.online) {
            throw new RobotUnreachableException(robot.name() + " is unreachable", null);
        }
        return new RobotSnapshot(arm.joints, ArmStatus.parse(arm.status), 0.01);
    }

    @Override
    public synchronized void startMove(RobotEndpoint robot, JointTarget target) {
        var arm = arm(robot.baseUrl());
        if (ArmStatus.parse(arm.status).isBusy()) {
            throw new RobotCommandRejectedException(robot.name() + ": busy");
        }
        if (target.joints().stream().anyMatch(j -> Math.abs(j) > 3.0)) {
            throw new RobotCommandRejectedException(robot.name() + ": target in collision");
        }
        int id = ++arm.motionId;
        boolean fail = arm.failNextMove;
        arm.failNextMove = false;
        var mover = new Thread(() -> {
            sleep(30);
            if (id != arm.motionId) return;
            arm.status = "executing:joint_target";
            sleep(arm.moveMillis);
            if (id != arm.motionId) return;
            if (fail) {
                arm.status = "failed:motion_unavailable";
            } else {
                arm.joints = target.joints();
                arm.status = "finish:joint_target";
            }
        });
        mover.setDaemon(true);
        mover.start();
    }

    @Override
    public synchronized void cancel(RobotEndpoint robot) {
        var arm = arm(robot.baseUrl());
        arm.motionId++;
        arm.status = "failed:cancelled";
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
