package com.yang.armops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Upload a URDF package, tune it, start a simulated robot, run a block program.
 * MariaDB and MinIO are real (Testcontainers); the simulation runtime is the fake gateway.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, ArmOpsIntegrationTest.FakeRobotConfig.class})
class SimulationAndProgramsIntegrationTest {
    static final String URDF = """
            <robot name="mini">
              <link name="world"/>
              <link name="base"><collision><geometry><mesh filename="package://mini_description/meshes/base.stl"/></geometry></collision></link>
              <link name="l1"/><link name="flange"/>
              <joint name="fix" type="fixed"><parent link="world"/><child link="base"/></joint>
              <joint name="j1" type="revolute"><parent link="base"/><child link="l1"/><limit lower="-3" upper="3" velocity="2"/></joint>
              <joint name="j2" type="revolute"><parent link="l1"/><child link="flange"/><limit lower="-2" upper="2" velocity="2"/></joint>
            </robot>""";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private FakeRobotGateway fake;

    private String admin;

    @BeforeEach
    void login() throws Exception {
        admin = read(mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"admin@test.local\",\"password\":\"admin123\"}"))).get("token").asText();
    }

    @Test
    void uploadedPackageIsParsedNormalisedAndServed() throws Exception {
        var model = uploadModel("home_pose: [0.1, 0.2]\ntcp_offset: [0, 0, 0.05, 0, 0, 0]\n");
        var id = model.get("id").asLong();
        assertThat(model.get("params").get("tipLink").asText()).isEqualTo("flange");
        assertThat(model.get("armJoints")).hasSize(2);
        assertThat(model.get("warnings").toString()).contains("l1 has no collision geometry");

        var urdf = mvc.perform(auth(get("/api/robot-models/" + id + "/urdf"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(urdf).contains("filename=\"mini/meshes/base.stl\"").doesNotContain("package://");
        var mesh = mvc.perform(auth(get("/api/robot-models/" + id + "/files/mini/meshes/base.stl")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(mesh).isEqualTo("solid base");
        mvc.perform(auth(get("/api/robot-models/" + id + "/files/../../etc/passwd"))).andExpect(status().is4xxClientError());
    }

    @Test
    void paramsAreCheckedAgainstTheUrdf() throws Exception {
        var id = uploadModel("").get("id").asLong();
        mvc.perform(auth(put("/api/robot-models/" + id + "/params")).contentType(MediaType.APPLICATION_JSON).content("""
                {"baseLink":"world","tipLink":"flange","tcpOffset":[0,0,0,0,0,0],"homePose":[0,0,0],
                 "maxAcceleration":2,"floor":true,"obstacles":[],"allowedCollisions":[]}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("arm has 2 joints")));
        mvc.perform(auth(put("/api/robot-models/" + id + "/params")).contentType(MediaType.APPLICATION_JSON).content("""
                {"baseLink":"world","tipLink":"flange","tcpOffset":[0,0,0.1,0,0,0],"homePose":[0.5,-0.5],
                 "maxAcceleration":3,"floor":false,"obstacles":[{"name":"table","size":[1,1,0.05],"position":[0.6,0,0.2]}],
                 "allowedCollisions":[["base","l1"]]}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.params.obstacles[0].name").value("table"));
    }

    @Test
    void blockProgramRunsOnASimulatedRobot() throws Exception {
        var modelId = uploadModel("home_pose: [0.1, 0.2]\n").get("id").asLong();
        var robot = simulate(modelId);
        try {
            runProgramOn(robot);
        } finally {
            release(robot);
        }
    }

    private void runProgramOn(JsonNode robot) throws Exception {
        var arm = fake.arm(robot.get("baseUrl").asText());
        try (var zip = new ZipInputStream(new ByteArrayInputStream(arm.loadedBundle))) {
            var names = new HashSet<String>();
            for (var e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                names.add(e.getName());
            }
            assertThat(names).containsExactlyInAnyOrder("armops-model.json", "model.urdf", "mini/meshes/base.stl");
        }

        var program = saveProgram("""
                {"body": [
                  {"id": "speed", "op": "set_speed", "percent": {"num": 50}},
                  {"id": "loop", "op": "repeat", "times": {"num": 2}, "body": [
                    {"id": "down", "op": "move_relative", "dx": {"num": 0}, "dy": {"num": 0}, "dz": {"num": -50}, "motion": "LIN"},
                    {"id": "grip", "op": "set_tool", "state": "close"},
                    {"id": "say", "op": "log", "message": {"join": [{"text": "z = "}, {"fn": "round", "a": {"tcp": "z"}}]}}
                  ]},
                  {"id": "home", "op": "move_home", "motion": "PTP"},
                  {"id": "pause", "op": "wait", "seconds": {"num": 0.1}}
                ]}""");
        var run = waitForFinal(startRun(program, robot.get("id").asLong()));
        assertThat(run.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(arm.commands).hasSize(3);
        assertThat(arm.io).containsEntry("tool", 1);
        var logs = read(mvc.perform(auth(get("/api/runs/" + run.get("id").asLong() + "/logs"))));
        assertThat(logs.findValuesAsText("message")).containsExactly("z = 250", "z = 200");
    }

    @Test
    void failingBlockIsReportedAndHighlighted() throws Exception {
        var robot = simulate(uploadModel("").get("id").asLong());
        try {
            expectFailureOn(robot);
        } finally {
            release(robot);
        }
    }

    private void expectFailureOn(JsonNode robot) throws Exception {
        var program = saveProgram("""
                {"body": [{"id": "far", "op": "move_pose", "x": {"num": 2000}, "y": {"num": 0}, "z": {"num": 300},
                           "roll": {"num": 180}, "pitch": {"num": 0}, "yaw": {"num": 0}, "motion": "PTP"}]}""");
        var run = waitForFinal(startRun(program, robot.get("id").asLong()));
        assertThat(run.get("status").asText()).isEqualTo("FAILED");
        assertThat(run.get("message").asText()).contains("out of reach");
        assertThat(run.get("currentBlock").asText()).isEqualTo("far");
    }

    @Test
    void restartedRuntimeGetsItsModelBackAutomatically() throws Exception {
        var robot = simulate(uploadModel("").get("id").asLong());
        var arm = fake.arm(robot.get("baseUrl").asText());
        arm.loadedBundle = null;
        arm.status = "unloaded:";     // the runtime container restarted

        mvc.perform(auth(post("/api/missions/" + saveProgram("{\"body\":[{\"id\":\"h\",\"op\":\"move_home\"}]}") + "/runs"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":" + robot.get("id").asLong() + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("no robot model loaded")));

        waitUntil(() -> arm.loadedBundle != null);
        arm.status = "idle:";
        release(robot);
    }

    /** Disables the robot so its simulation slot is free for the next test. */
    private void release(JsonNode robot) throws Exception {
        mvc.perform(auth(put("/api/robots/" + robot.get("id").asLong() + "/enabled?value=false"))).andExpect(status().isOk());
    }

    @Test
    void invalidProgramsAreRejectedWithTheBlockId() throws Exception {
        mvc.perform(auth(post("/api/missions/programs")).contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"bad-%s","program":{"body":[{"id":"b7","op":"teleport"}]},"workspace":{}}""".formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.blockId").value("b7"));
        mvc.perform(auth(post("/api/missions/programs")).contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"bad-%s","program":{"body":[{"id":"p","op":"move_saved_pose","poseId":999999}]},"workspace":{}}"""
                        .formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("no longer exists")));
    }

    @Test
    void modelInUseCannotBeDeletedAndSlotsRunOut() throws Exception {
        var modelId = uploadModel("").get("id").asLong();
        var robot = simulate(modelId);
        mvc.perform(auth(delete("/api/robot-models/" + modelId))).andExpect(status().isConflict());

        var free = 0;
        for (var slot : read(mvc.perform(auth(get("/api/simulation/runtimes"))))) {
            if (slot.get("robotId").isNull()) {
                free++;
            }
        }
        var extra = new java.util.ArrayList<Long>();
        for (int i = 0; i < free; i++) {
            extra.add(simulate(modelId).get("id").asLong());
        }
        mvc.perform(auth(post("/api/robot-models/" + modelId + "/simulate")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"one-too-many-" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isConflict());

        // free the slots again for the other tests
        extra.add(robot.get("id").asLong());
        for (var id : extra) {
            mvc.perform(auth(put("/api/robots/" + id + "/enabled?value=false"))).andExpect(status().isOk());
        }
    }

    // ---------------------------------------------------------------- helpers

    private JsonNode uploadModel(String robotYaml) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("mini/urdf/mini.urdf"));
            zip.write(URDF.getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("mini/meshes/base.stl"));
            zip.write("solid base".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("mini/meshes/unused.stl"));
            zip.write("solid unused".getBytes(StandardCharsets.UTF_8));
            if (!robotYaml.isEmpty()) {
                zip.putNextEntry(new ZipEntry("mini/robot.yaml"));
                zip.write(robotYaml.getBytes(StandardCharsets.UTF_8));
            }
        }
        var file = new MockMultipartFile("file", "mini.zip", "application/zip", out.toByteArray());
        return read(mvc.perform(auth(multipart("/api/robot-models").file(file).param("name", "mini-" + UUID.randomUUID())))
                .andExpect(status().isCreated()));
    }

    private JsonNode simulate(long modelId) throws Exception {
        var robot = read(mvc.perform(auth(post("/api/robot-models/" + modelId + "/simulate"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"sim-" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isCreated()));
        assertThat(robot.get("modelId").asLong()).isEqualTo(modelId);
        waitUntil(() -> isOnline(robot.get("id").asLong()));
        return robot;
    }

    private long saveProgram(String program) throws Exception {
        return read(mvc.perform(auth(post("/api/missions/programs")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"prog-%s\",\"program\":%s,\"workspace\":{\"blocks\":{}}}".formatted(UUID.randomUUID(), program)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.kind").value("program"))).get("id").asLong();
    }

    private long startRun(long missionId, long robotId) throws Exception {
        return read(mvc.perform(auth(post("/api/missions/" + missionId + "/runs")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"robotId\":" + robotId + "}")).andExpect(status().isAccepted())).get("id").asLong();
    }

    private JsonNode waitForFinal(long runId) throws Exception {
        var deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline) {
            var run = read(mvc.perform(auth(get("/api/runs/" + runId))));
            var status = run.get("status").asText();
            if (!status.equals("QUEUED") && !status.equals("RUNNING")) {
                return run;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Run " + runId + " did not finish");
    }

    private boolean isOnline(long robotId) {
        try {
            var live = read(mvc.perform(auth(get("/api/robots/" + robotId)))).get("live");
            return live != null && !live.isNull() && live.get("online").asBoolean();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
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

    private MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request) {
        return request.header("Authorization", "Bearer " + admin);
    }

    private JsonNode read(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
