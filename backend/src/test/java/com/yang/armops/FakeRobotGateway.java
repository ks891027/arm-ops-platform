package com.yang.armops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yang.armops.gateway.ArmStatus;
import com.yang.armops.gateway.MotionCommand;
import com.yang.armops.gateway.MotionInfo;
import com.yang.armops.gateway.MoveHandle;
import com.yang.armops.gateway.RobotCommandRejectedException;
import com.yang.armops.gateway.RobotEndpoint;
import com.yang.armops.gateway.RobotGateway;
import com.yang.armops.gateway.RobotSnapshot;
import com.yang.armops.gateway.RobotUnreachableException;
import com.yang.armops.gateway.TcpPose;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-memory arm for integration tests: status flips to executing shortly after
 * the command, then finish/failed; like the simulation runtime once a model is
 * loaded ({@code reportMotionIds}). Knobs make the next
 * move fail, move slowly, go offline, or refuse poses beyond 3 rad / 1 m.
 */
public class FakeRobotGateway implements RobotGateway {
    public static class Arm {
        volatile List<Double> joints = List.of(0.0, -1.57, 1.57, -1.57, -1.57, 0.0);
        public volatile List<Double> tcp = List.of(0.4, 0.0, 0.3);
        public volatile String status = "idle:";
        volatile int motionId;
        volatile MotionInfo motion;
        public volatile boolean online = true;
        public volatile boolean rejectStateReads;
        public volatile boolean failNextMove;
        public volatile boolean reportMotionIds;
        public volatile long moveMillis = 200;
        public final List<MotionCommand> commands = new CopyOnWriteArrayList<>();
        public final Map<String, Integer> io = new ConcurrentHashMap<>();
        public volatile byte[] loadedBundle;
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
        if (arm.rejectStateReads) {
            throw new RobotCommandRejectedException(robot.name() + ": state request refused");
        }
        return new RobotSnapshot(arm.joints, ArmStatus.parse(arm.status), 0.01,
                new TcpPose(arm.tcp, List.of(Math.PI, 0.0, 0.0)), arm.reportMotionIds ? arm.motion : null, arm.io);
    }

    @Override
    public synchronized MoveHandle startMove(RobotEndpoint robot, MotionCommand command) {
        var arm = arm(robot.baseUrl());
        if (ArmStatus.parse(arm.status).isBusy()) {
            throw new RobotCommandRejectedException(robot.name() + ": busy");
        }
        List<Double> joints = arm.joints;
        List<Double> tcp = arm.tcp;
        switch (command) {
            case MotionCommand.JointMove m -> {
                if (m.joints().stream().anyMatch(j -> Math.abs(j) > 3.0)) {
                    throw new RobotCommandRejectedException(robot.name() + ": target in collision");
                }
                joints = m.joints();
            }
            case MotionCommand.PoseMove m -> tcp = m.xyz();
            case MotionCommand.RelativeMove m -> {
                var next = new ArrayList<Double>();
                for (int i = 0; i < 3; i++) {
                    next.add(arm.tcp.get(i) + m.xyz().get(i));
                }
                tcp = next;
            }
        }
        if (Math.sqrt(tcp.stream().mapToDouble(v -> v * v).sum()) > 1.0) {
            throw new RobotCommandRejectedException(robot.name() + ": target pose is out of reach");
        }
        arm.commands.add(command);
        int id = ++arm.motionId;
        boolean fail = arm.failNextMove;
        arm.failNextMove = false;
        var finalJoints = joints;
        var finalTcp = tcp;
        var mover = new Thread(() -> {
            sleep(30);
            if (id != arm.motionId) return;
            arm.status = "executing:joint_target";
            arm.motion = new MotionInfo(id, "executing", "ptp");
            sleep(arm.moveMillis);
            if (id != arm.motionId) return;
            if (fail) {
                arm.status = "failed:motion_unavailable";
                arm.motion = new MotionInfo(id, "failed", "motion_unavailable");
            } else {
                arm.joints = finalJoints;
                arm.tcp = finalTcp;
                arm.status = "finish:joint_target";
                arm.motion = new MotionInfo(id, "finish", "ptp");
            }
        });
        mover.setDaemon(true);
        mover.start();
        return arm.reportMotionIds ? new MoveHandle((long) id) : MoveHandle.NONE;
    }

    @Override
    public synchronized void cancel(RobotEndpoint robot) {
        var arm = arm(robot.baseUrl());
        arm.motionId++;
        arm.status = "failed:cancelled";
        if (arm.motion != null && arm.motion.isExecuting()) {
            arm.motion = new MotionInfo(arm.motion.id(), "failed", "cancelled");
        }
    }

    @Override
    public void setIo(RobotEndpoint robot, String pin, int state) {
        arm(robot.baseUrl()).io.put(pin, state);
    }

    @Override
    public void loadModel(RobotEndpoint robot, byte[] bundleZip) {
        var arm = arm(robot.baseUrl());
        arm.loadedBundle = bundleZip;
        arm.reportMotionIds = true;   // a simulation runtime reports motion ids
    }

    @Override
    public JsonNode modelStatus(RobotEndpoint robot) {
        var status = JsonNodeFactory.instance.objectNode().put("status", "ready");
        var bundle = arm(robot.baseUrl()).loadedBundle;
        if (bundle != null) {
            try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bundle))) {
                for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                    if (entry.getName().equals("armops-model.json")) {
                        var params = new com.fasterxml.jackson.databind.ObjectMapper().readTree(zip.readAllBytes());
                        status.put("modelId", params.path("modelId").asLong());
                    }
                }
            } catch (java.io.IOException ex) {
                throw new IllegalStateException(ex);
            }
        }
        return status;
    }

    /** Bundle the arm at baseUrl loaded last: armops-model.json parsed, plus the file names. */
    public Map<String, Object> loadedBundle(String baseUrl) {
        var result = new java.util.LinkedHashMap<String, Object>();
        var files = new ArrayList<String>();
        try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(arm(baseUrl).loadedBundle))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                files.add(entry.getName());
                if (entry.getName().equals("armops-model.json")) {
                    result.put("params", new com.fasterxml.jackson.databind.ObjectMapper().readTree(zip.readAllBytes()));
                }
            }
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
        result.put("files", files);
        return result;
    }

    @Override
    public JsonNode samples(RobotEndpoint runtime) {
        var list = JsonNodeFactory.instance.arrayNode();
        list.addObject().put("id", "demo-6dof").put("name", "Demo 6-DOF arm");
        return list;
    }

    /** The demo arm of sim-runtime/samples, zipped like the runtime does. */
    @Override
    public byte[] sample(RobotEndpoint runtime, String sampleId) {
        if (!sampleId.equals("demo-6dof")) {
            throw new RobotCommandRejectedException("no sample " + sampleId);
        }
        var directory = java.nio.file.Path.of("..", "sim-runtime", "samples", "demo-6dof");
        var out = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(out); var files = java.nio.file.Files.list(directory)) {
            for (var file : files.toList()) {
                zip.putNextEntry(new java.util.zip.ZipEntry(file.getFileName().toString()));
                zip.write(java.nio.file.Files.readAllBytes(file));
            }
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
        return out.toByteArray();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
