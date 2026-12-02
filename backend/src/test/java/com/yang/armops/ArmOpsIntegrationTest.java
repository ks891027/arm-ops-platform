package com.yang.armops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real HTTP layer, security, MariaDB (Testcontainers), telemetry poller and
 * mission executor; only the robot is replaced by {@link FakeRobotGateway}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, ArmOpsIntegrationTest.FakeRobotConfig.class})
class ArmOpsIntegrationTest {
    @TestConfiguration(proxyBeanMethods = false)
    static class FakeRobotConfig {
        @Bean
        @Primary
        FakeRobotGateway fakeRobotGateway() {
            return new FakeRobotGateway();
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private FakeRobotGateway fake;

    private String admin;

    @BeforeEach
    void login() throws Exception {
        admin = login("admin@test.local", "admin123");
    }

    @Test
    void missionRunsToCompletionOnAnOnlineRobot() throws Exception {
        var robot = createOnlineRobot();
        var mission = createMission(0.5, -1.0);

        var run = startRun(mission, robot).andExpect(status().isAccepted());
        var runId = read(run).get("id").asLong();

        var finished = waitForFinalStatus(runId);
        assertThat(finished.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(finished.get("currentStep").asInt()).isEqualTo(2);

        mvc.perform(auth(get("/api/audit-logs?action=RUN_STARTED"), admin))
                .andExpect(jsonPath("$.content[0].targetId").value(String.valueOf(runId)));
        mvc.perform(auth(get("/api/robots/" + robot + "/events"), admin))
                .andExpect(jsonPath("$.content[0].status").value("finish:joint_target"));
    }

    @Test
    void robotFailureMarksRunFailedWithTheRobotsReason() throws Exception {
        var robot = createOnlineRobot();
        var mission = createMission(0.2);
        fake.arm(baseUrl(robot)).failNextMove = true;

        var runId = read(startRun(mission, robot)).get("id").asLong();

        var finished = waitForFinalStatus(runId);
        assertThat(finished.get("status").asText()).isEqualTo("FAILED");
        assertThat(finished.get("message").asText()).contains("failed:motion_unavailable");
    }

    @Test
    void rejectedTargetFailsTheRun() throws Exception {
        var robot = createOnlineRobot();
        var mission = createMission(3.5); // fake says "collision" beyond 3 rad

        var runId = read(startRun(mission, robot)).get("id").asLong();

        var finished = waitForFinalStatus(runId);
        assertThat(finished.get("status").asText()).isEqualTo("FAILED");
        assertThat(finished.get("message").asText()).contains("collision");
    }

    @Test
    void secondRunOnABusyRobotIsRejectedAndCancelStopsTheArm() throws Exception {
        var robot = createOnlineRobot();
        var arm = fake.arm(baseUrl(robot));
        arm.moveMillis = 3_000;
        var mission = createMission(1.0);

        var runId = read(startRun(mission, robot)).get("id").asLong();
        startRun(mission, robot).andExpect(status().isConflict());

        waitUntil(() -> arm.status.startsWith("executing"));
        mvc.perform(auth(post("/api/runs/" + runId + "/cancel"), admin)).andExpect(status().isAccepted());

        var finished = waitForFinalStatus(runId);
        assertThat(finished.get("status").asText()).isEqualTo("CANCELED");
        assertThat(arm.status).isEqualTo("failed:cancelled");
    }

    @Test
    void losingTheRobotMidMoveFailsTheRunAndSendsCancel() throws Exception {
        var robot = createOnlineRobot();
        var arm = fake.arm(baseUrl(robot));
        arm.moveMillis = 3_000;
        var runId = read(startRun(createMission(1.2), robot)).get("id").asLong();

        waitUntil(() -> arm.status.startsWith("executing"));
        arm.online = false;

        var finished = waitForFinalStatus(runId);
        assertThat(finished.get("status").asText()).isEqualTo("FAILED");
        assertThat(finished.get("message").asText()).contains("Lost connection");
        assertThat(arm.status).isEqualTo("failed:cancelled"); // best-effort stop was sent
    }

    @Test
    void aRefusedStatusReadMidMoveFailsTheRunAndSendsCancel() throws Exception {
        var robot = createOnlineRobot();
        var arm = fake.arm(baseUrl(robot));
        arm.moveMillis = 3_000;
        var runId = read(startRun(createMission(1.2), robot)).get("id").asLong();

        waitUntil(() -> arm.status.startsWith("executing"));
        arm.rejectStateReads = true;

        var finished = waitForFinalStatus(runId);
        arm.rejectStateReads = false;
        assertThat(finished.get("status").asText()).isEqualTo("FAILED");
        assertThat(finished.get("message").asText()).contains("refused");
        assertThat(arm.status).isEqualTo("failed:cancelled");
    }

    @Test
    void offlineRobotCannotStartARun() throws Exception {
        var robot = createOnlineRobot();
        fake.arm(baseUrl(robot)).online = false;
        waitUntil(() -> robotIsOnline(robot) == Boolean.FALSE);

        startRun(createMission(0.1), robot)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("offline")));
    }

    @Test
    void viewersCanWatchButNotOperate() throws Exception {
        var robot = createOnlineRobot();
        var mission = createMission(0.3);
        var email = "viewer-" + UUID.randomUUID() + "@test.local";
        mvc.perform(auth(post("/api/users"), admin).contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"Viewer","email":"%s","password":"password1","role":"VIEWER"}""".formatted(email)))
                .andExpect(status().isCreated());
        var viewer = login(email, "password1");

        mvc.perform(auth(get("/api/robots"), viewer)).andExpect(status().isOk());
        mvc.perform(auth(post("/api/missions/" + mission + "/runs"), viewer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":" + robot + "}"))
                .andExpect(status().isForbidden());
        mvc.perform(auth(get("/api/audit-logs"), viewer)).andExpect(status().isForbidden());
        mvc.perform(get("/api/robots")).andExpect(status().isUnauthorized());
    }

    @Test
    void poseFormIsValidated() throws Exception {
        mvc.perform(auth(post("/api/poses"), admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"bad\",\"joints\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.joints").exists());
    }

    @Test
    void aNewPoseComesBackWithItsCreationTimeAndATrimmedNameIsADuplicate() throws Exception {
        var name = "p-" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(auth(post("/api/poses"), admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"%s\",\"joints\":[0,0,0,0,0,0]}".formatted(name)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.createdAt").isNotEmpty());
        mvc.perform(auth(post("/api/poses"), admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\" %s \",\"joints\":[0,0,0,0,0,0]}".formatted(name)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("already exists")));
    }

    // ---------------------------------------------------------------- helpers

    private long createOnlineRobot() throws Exception {
        var name = "arm-" + UUID.randomUUID().toString().substring(0, 8);
        var id = read(mvc.perform(auth(post("/api/robots"), admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"%s\",\"baseUrl\":\"http://%s:8090\"}".formatted(name, name)))
                .andExpect(status().isCreated())).get("id").asLong();
        waitUntil(() -> robotIsOnline(id) == Boolean.TRUE);
        return id;
    }

    private String baseUrl(long robotId) throws Exception {
        return read(mvc.perform(auth(get("/api/robots/" + robotId), admin))).get("baseUrl").asText();
    }

    private Boolean robotIsOnline(long robotId) {
        try {
            var live = read(mvc.perform(auth(get("/api/robots/" + robotId), admin))).get("live");
            return live == null || live.isNull() ? null : live.get("online").asBoolean();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** One pose per value (all joints = value), and a mission visiting them in order. */
    private long createMission(double... values) throws Exception {
        var steps = new StringBuilder();
        for (var value : values) {
            var pose = read(mvc.perform(auth(post("/api/poses"), admin).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"p-%s\",\"joints\":[%s,%s,%s,%s,%s,%s]}".formatted(
                                    UUID.randomUUID(), value, value, value, value, value, value)))
                    .andExpect(status().isCreated())).get("id").asLong();
            steps.append(steps.isEmpty() ? "" : ",").append("{\"poseId\":%d,\"speed\":\"HIGH\"}".formatted(pose));
        }
        return read(mvc.perform(auth(post("/api/missions"), admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"m-%s\",\"steps\":[%s]}".formatted(UUID.randomUUID(), steps)))
                .andExpect(status().isCreated())).get("id").asLong();
    }

    private ResultActions startRun(long missionId, long robotId) throws Exception {
        return mvc.perform(auth(post("/api/missions/" + missionId + "/runs"), admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":" + robotId + "}"));
    }

    private JsonNode waitForFinalStatus(long runId) throws Exception {
        var deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline) {
            var run = read(mvc.perform(auth(get("/api/runs/" + runId), admin)));
            var status = run.get("status").asText();
            if (!status.equals("QUEUED") && !status.equals("RUNNING")) {
                return run;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Run " + runId + " did not finish in time");
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Condition not met in time");
            }
            Thread.sleep(25);
        }
    }

    private String login(String email, String password) throws Exception {
        return read(mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)))
                .andExpect(status().isOk())).get("token").asText();
    }

    private static MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    private JsonNode read(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
