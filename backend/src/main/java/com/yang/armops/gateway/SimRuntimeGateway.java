package com.yang.armops.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Talks to a simulation runtime (sim-runtime/, one simulated arm) over its JSON HTTP API:
 *
 * <pre>
 * GET  /api/state         joints, arm_status, tcp (world frame), current motion, io
 * POST /api/plan          {"type": "joint"|"pose"|"relative", "motion": "PTP"|"LIN"|"FREE", ...} -> {"preview_id": ...}
 * POST /api/execute       {"preview_id": ...} -> {"motion_id": n}
 * POST /api/arm_control   {"state": "cancel"}
 * POST /api/io            {"pin": ..., "state": 0|1}
 * POST /api/model         model bundle zip (loads another arm / scene)
 * GET  /api/samples       open-source sample arms; /api/samples/{id}.zip downloads one
 * </pre>
 *
 * Plan-then-execute is the same pattern robot web consoles use, so another
 * arm backend could implement this protocol too. Errors come back as
 * {"ok": false, "error": "..."} with 4xx (409 busy, 422 unreachable or blocked...).
 */
@Component
public class SimRuntimeGateway implements RobotGateway {
    private final RestClient restClient;
    /**
     * Same, with a long read timeout, for calls the runtime takes its time over: planning
     * (IK plus up to 15 s in MoveIt) and building a sample package (xacro, zipping meshes).
     */
    private final RestClient slowClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public SimRuntimeGateway(RestClient.Builder builder, ObjectMapper objectMapper) {
        var httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(5)); // state, IO, execute and cancel answer at once
        // Buffer bodies so requests carry Content-Length. The JDK client otherwise streams
        // them chunked, and the runtime (Python BaseHTTPRequestHandler) only reads
        // Content-Length bytes: it would see an empty body.
        this.restClient = builder.clone().requestFactory(new BufferingClientHttpRequestFactory(requestFactory)).build();
        var slowFactory = new JdkClientHttpRequestFactory(httpClient);
        slowFactory.setReadTimeout(Duration.ofSeconds(120));
        this.slowClient = builder.clone().requestFactory(new BufferingClientHttpRequestFactory(slowFactory)).build();
        this.objectMapper = objectMapper;
    }

    /** For tests: use the builder as-is (e.g. bound to MockRestServiceServer). */
    SimRuntimeGateway(RestClient restClient, ObjectMapper objectMapper) {
        this.restClient = restClient;
        this.slowClient = restClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public RobotSnapshot fetchState(RobotEndpoint robot) {
        var body = get(robot, "/api/state");

        var joints = new ArrayList<Double>();
        var positions = body.path("joints").path("positions");
        if (positions.isArray()) {
            positions.forEach(p -> joints.add(p.asDouble()));
        }
        var age = body.path("joints").path("age");
        var status = ArmStatus.parse(body.path("arm_status").path("value").asText(""));

        TcpPose tcp = null;
        if (body.path("tcp").path("xyz").isArray()) {
            tcp = new TcpPose(doubles(body.path("tcp").path("xyz")), doubles(body.path("tcp").path("rpy")));
        }
        MotionInfo motion = null;
        if (body.path("motion").path("id").isNumber()) {
            var m = body.path("motion");
            motion = new MotionInfo(m.path("id").asLong(), m.path("status").asText(""), m.path("detail").asText(""));
        }
        var io = new LinkedHashMap<String, Integer>();
        body.path("io").path("pins").fields().forEachRemaining(e -> {
            if (e.getValue().isInt()) {
                io.put(e.getKey(), e.getValue().asInt());
            }
        });
        return new RobotSnapshot(joints, status, age.isNumber() ? age.asDouble() : null, tcp, motion, io);
    }

    @Override
    public MoveHandle startMove(RobotEndpoint robot, MotionCommand command) {
        var plan = retryOnce(robot, () -> post(robot, slowClient, "/api/plan", planBody(command)));
        var previewId = plan.path("preview_id").asText(null);
        if (previewId == null) {
            throw new RobotCommandRejectedException(robot.name() + ": plan response has no preview_id");
        }
        var executed = post(robot, "/api/execute", Map.of("preview_id", previewId));
        var motionId = executed.path("motion_id");
        return motionId.isNumber() ? new MoveHandle(motionId.asLong()) : MoveHandle.NONE;
    }

    /** "speed" is the older low/high form of velocity, kept for simple consoles. */
    static Map<String, Object> planBody(MotionCommand command) {
        var body = new LinkedHashMap<String, Object>();
        body.put("motion", command.motion().name());
        body.put("velocity", command.velocity());
        body.put("speed", command.velocity() > 0.2 ? "high" : "low");
        switch (command) {
            case MotionCommand.JointMove move -> {
                body.put("type", "joint");
                body.put("joints", move.joints());
            }
            case MotionCommand.PoseMove move -> {
                body.put("type", "pose");
                body.put("pose", Map.of("xyz", move.xyz(), "rpy", move.rpy()));
            }
            case MotionCommand.RelativeMove move -> {
                body.put("type", "relative");
                body.put("offset", Map.of("xyz", move.xyz(), "rpy", move.rpy()));
            }
        }
        return body;
    }

    @Override
    public void setIo(RobotEndpoint robot, String pin, int state) {
        retryOnce(robot, () -> post(robot, "/api/io", Map.of("pin", pin, "state", state)));
    }

    @Override
    public void loadModel(RobotEndpoint robot, byte[] bundleZip) {
        // safe to repeat (a second push just restarts loading): a runtime that is still
        // starting (container restart) gets a few seconds
        retryConnect(robot, 3, () -> call(robot, () -> slowClient.post()
                .uri(robot.baseUrl() + "/api/model")
                .contentType(MediaType.valueOf("application/zip"))
                .body(bundleZip)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> { throw error(robot, res.getStatusCode(), res.getBody().readAllBytes()); })
                .body(JsonNode.class)));
    }

    @Override
    public JsonNode modelStatus(RobotEndpoint robot) {
        return get(robot, "/api/model");
    }

    @Override
    public JsonNode samples(RobotEndpoint runtime) {
        return get(runtime, "/api/samples");
    }

    @Override
    public byte[] sample(RobotEndpoint runtime, String sampleId) {
        return call(runtime, () -> slowClient.get()
                .uri(runtime.baseUrl() + "/api/samples/" + sampleId + ".zip")
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> { throw error(runtime, res.getStatusCode(), res.getBody().readAllBytes()); })
                .body(byte[].class));
    }

    /**
     * One retry for requests that are safe to repeat (reading state, planning,
     * setting a pin, cancelling): a pooled keep-alive connection the robot
     * already closed fails once, a fresh one then works. Never used for
     * /api/execute, where a repeat could start the motion twice. A read timeout is
     * not retried either: the robot got the request and may still be working on it.
     */
    private static <T> T retryOnce(RobotEndpoint robot, Supplier<T> request) {
        try {
            return request.get();
        } catch (RobotUnreachableException ex) {
            if (!(ex.getCause() instanceof ResourceAccessException) || isReadTimeout(ex)) {
                throw ex;   // the robot answered with 5xx, or is still busy: repeating will not help
            }
            return request.get();
        }
    }

    private static boolean isReadTimeout(Throwable ex) {
        for (var cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException && !(cause instanceof HttpConnectTimeoutException)) {
                return true;
            }
        }
        return false;
    }

    private static <T> T retryConnect(RobotEndpoint robot, int attempts, Supplier<T> request) {
        for (int i = 1; ; i++) {
            try {
                return request.get();
            } catch (RobotUnreachableException ex) {
                if (i >= attempts || !(ex.getCause() instanceof ResourceAccessException)) {
                    throw ex;
                }
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw ex;
                }
            }
        }
    }

    private JsonNode get(RobotEndpoint robot, String path) {
        return retryOnce(robot, () -> rawGet(robot, path));
    }

    private JsonNode rawGet(RobotEndpoint robot, String path) {
        return call(robot, () -> restClient.get()
                .uri(robot.baseUrl() + path)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> { throw error(robot, res.getStatusCode(), res.getBody().readAllBytes()); })
                .body(JsonNode.class));
    }

    private static List<Double> doubles(JsonNode array) {
        var values = new ArrayList<Double>();
        array.forEach(v -> values.add(v.asDouble()));
        return values;
    }

    @Override
    public void cancel(RobotEndpoint robot) {
        retryOnce(robot, () -> post(robot, "/api/arm_control", Map.of("state", "cancel")));
    }

    private JsonNode post(RobotEndpoint robot, String path, Object payload) {
        return post(robot, restClient, path, payload);
    }

    private JsonNode post(RobotEndpoint robot, RestClient client, String path, Object payload) {
        return call(robot, () -> client.post()
                .uri(robot.baseUrl() + path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> { throw error(robot, res.getStatusCode(), res.getBody().readAllBytes()); })
                .body(JsonNode.class));
    }

    private static <T> T call(RobotEndpoint robot, Supplier<T> request) {
        try {
            var result = request.get();
            if (result == null) {
                throw new RobotUnreachableException(robot.name() + ": empty response", null);
            }
            return result;
        } catch (ResourceAccessException ex) {
            throw new RobotUnreachableException(robot.name() + " is unreachable: " + ex.getMessage(), ex);
        }
    }

    /** 4xx = the robot decided (rejected); 5xx = something broke on its side (unreachable). */
    private RuntimeException error(RobotEndpoint robot, HttpStatusCode status, byte[] body) {
        var message = extractError(body);
        if (status.is4xxClientError()) {
            return new RobotCommandRejectedException(robot.name() + ": " + message);
        }
        return new RobotUnreachableException(robot.name() + " answered " + status.value() + ": " + message, null);
    }

    private String extractError(byte[] body) {
        try {
            var error = objectMapper.readTree(body).path("error").asText("");
            return error.isBlank() ? "no error message" : error;
        } catch (IOException e) {
            return "unreadable error body";
        }
    }
}
