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
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Talks to the arm_interface web_console node over its JSON HTTP API:
 *
 * <pre>
 * GET  /api/state         joints.positions, arm_status.value (+ tcp, motion, io on the simulator)
 * POST /api/plan          {"joints": [6 rad], "speed": "low"|"high"} -> {"preview_id": ...}
 * POST /api/execute       {"preview_id": ...}  (publishes /arm_control joint_target)
 * POST /api/arm_control   {"state": "cancel"}
 * POST /api/io            {"pin": ..., "state": 0|1}
 * </pre>
 *
 * The simulation runtime (sim-runtime/) speaks the same protocol and adds
 * {@code "type": "pose"|"relative"}, {@code "motion": "LIN"|"FREE"}, a motion id
 * on execute, and POST /api/model to load a robot. Errors come back as
 * {"ok": false, "error": "..."} with 4xx (409 busy, 422 unreachable or blocked...).
 */
@Component
public class WebConsoleRobotGateway implements RobotGateway {
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public WebConsoleRobotGateway(RestClient.Builder builder, ObjectMapper objectMapper) {
        var httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(5)); // planning can take a moment
        // Buffer bodies so requests carry Content-Length. The JDK client otherwise streams
        // them chunked, and web_console (Python BaseHTTPRequestHandler) only reads
        // Content-Length bytes: it would see an empty body.
        this.restClient = builder.requestFactory(new BufferingClientHttpRequestFactory(requestFactory)).build();
        this.objectMapper = objectMapper;
    }

    /** For tests: use the builder as-is (e.g. bound to MockRestServiceServer). */
    WebConsoleRobotGateway(RestClient restClient, ObjectMapper objectMapper) {
        this.restClient = restClient;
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
        var plan = retryOnce(robot, () -> post(robot, "/api/plan", planBody(command)));
        var previewId = plan.path("preview_id").asText(null);
        if (previewId == null) {
            throw new RobotCommandRejectedException(robot.name() + ": plan response has no preview_id");
        }
        var executed = post(robot, "/api/execute", Map.of("preview_id", previewId));
        var motionId = executed.path("motion_id");
        return motionId.isNumber() ? new MoveHandle(motionId.asLong()) : MoveHandle.NONE;
    }

    /**
     * Joint moves keep the plain web_console format (joints + speed) so real
     * arms understand them; the simulator also reads type, motion and velocity.
     */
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
        call(robot, () -> restClient.post()
                .uri(robot.baseUrl() + "/api/model")
                .contentType(MediaType.valueOf("application/zip"))
                .body(bundleZip)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> { throw error(robot, res.getStatusCode(), res.getBody().readAllBytes()); })
                .body(JsonNode.class));
    }

    @Override
    public JsonNode modelStatus(RobotEndpoint robot) {
        return get(robot, "/api/model");
    }

    /**
     * One retry for requests that are safe to repeat (reading state, planning,
     * setting a pin, cancelling): a pooled keep-alive connection the robot
     * already closed fails once, a fresh one then works. Never used for
     * /api/execute, where a repeat could start the motion twice.
     */
    private static <T> T retryOnce(RobotEndpoint robot, Supplier<T> request) {
        try {
            return request.get();
        } catch (RobotUnreachableException ex) {
            if (!(ex.getCause() instanceof ResourceAccessException)) {
                throw ex;   // the robot answered with 5xx: repeating will not help
            }
            return request.get();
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
        return call(robot, () -> restClient.post()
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
