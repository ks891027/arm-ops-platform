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
import java.util.Map;
import java.util.function.Supplier;

/**
 * Talks to the arm_interface web_console node over its JSON HTTP API:
 *
 * <pre>
 * GET  /api/state         joints.positions, arm_status.value
 * POST /api/plan          {"joints": [6 rad], "speed": "low"|"high"} -> {"preview_id": ...}
 * POST /api/execute       {"preview_id": ...}  (publishes /arm_control joint_target)
 * POST /api/arm_control   {"state": "cancel"}
 * </pre>
 *
 * Errors come back as {"ok": false, "error": "..."} with 4xx (409 busy,
 * 422 collision on the path, ...). The mock robot speaks the same protocol.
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
        var body = call(robot, () -> restClient.get()
                .uri(robot.baseUrl() + "/api/state")
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> { throw error(robot, res.getStatusCode(), res.getBody().readAllBytes()); })
                .body(JsonNode.class));

        var joints = new ArrayList<Double>();
        var positions = body.path("joints").path("positions");
        if (positions.isArray()) {
            positions.forEach(p -> joints.add(p.asDouble()));
        }
        var age = body.path("joints").path("age");
        var status = ArmStatus.parse(body.path("arm_status").path("value").asText(""));
        return new RobotSnapshot(joints, status, age.isNumber() ? age.asDouble() : null);
    }

    @Override
    public void startMove(RobotEndpoint robot, JointTarget target) {
        var plan = post(robot, "/api/plan", Map.of("joints", target.joints(), "speed", target.speed().wireValue()));
        var previewId = plan.path("preview_id").asText(null);
        if (previewId == null) {
            throw new RobotCommandRejectedException(robot.name() + ": plan response has no preview_id");
        }
        post(robot, "/api/execute", Map.of("preview_id", previewId));
    }

    @Override
    public void cancel(RobotEndpoint robot) {
        post(robot, "/api/arm_control", Map.of("state", "cancel"));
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
