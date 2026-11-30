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
              <link name="l1"><visual><geometry><box size="0.1 0.1 0.3"/></geometry></visual></link><link name="flange"/>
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
        assertThat(model.get("warnings").toString()).contains("l1 has a visual mesh but no collision geometry")
                .doesNotContain("flange has");   // a frame without geometry is normal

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
                 "maxAcceleration":2,"allowedCollisions":[]}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("arm has 2 joints")));
        mvc.perform(auth(put("/api/robot-models/" + id + "/params")).contentType(MediaType.APPLICATION_JSON).content("""
                {"baseLink":"world","tipLink":"flange","tcpOffset":[0,0,0.1,0,0,0],"homePose":[0.5,-0.5],
                 "maxAcceleration":3,"allowedCollisions":[["base","l1"]]}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.params.allowedCollisions[0][1]").value("l1"));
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
        arm.commands.clear();   // runtimes are pooled: earlier tests used this fake arm too
        arm.tcp = java.util.List.of(0.4, 0.0, 0.3);
        try (var zip = new ZipInputStream(new ByteArrayInputStream(arm.loadedBundle))) {
            var names = new HashSet<String>();
            for (var e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                names.add(e.getName());
            }
            assertThat(names).containsExactlyInAnyOrder("armops-model.json", "model.urdf", "mini/meshes/base.stl");
            assertThat(fake.loadedBundle(robot.get("baseUrl").asText()).get("params").toString())
                    .contains("\"scene\":{\"mount\":[0.0,0.0,0.0,0.0,0.0,0.0],\"floor\":true,\"objects\":[]");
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
        var robotId = robot.get("id").asLong();
        waitUntil(() -> liveStatus(robotId).matches("(unloaded|loading).*"));   // the poller noticed

        // refused: no model yet, or already loading it again
        mvc.perform(auth(post("/api/missions/" + saveProgram("{\"body\":[{\"id\":\"h\",\"op\":\"move_home\"}]}") + "/runs"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":" + robotId + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.anyOf(
                        org.hamcrest.Matchers.containsString("no robot model loaded"),
                        org.hamcrest.Matchers.containsString("loading"))));

        waitUntil(() -> arm.loadedBundle != null);
        arm.status = "idle:";
        release(robot);
    }

    /** Stops the simulation so its runtime is free for the next test. */
    private void release(JsonNode robot) throws Exception {
        mvc.perform(auth(post("/api/robots/" + robot.get("id").asLong() + "/simulation/stop"))).andExpect(status().isOk());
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
    void runtimesArePooledAndTheLeastRecentlyUsedIdleArmIsTakenOver() throws Exception {
        var runtimes = read(mvc.perform(auth(get("/api/simulation/runtimes")))).size();
        var robots = new java.util.ArrayList<JsonNode>();
        for (int i = 0; i <= runtimes; i++) {
            robots.add(simulate(uploadModel("").get("id").asLong()));
        }
        // the last arm took over a runtime: the arm that had it is no longer simulating
        var last = robots.get(runtimes);
        var previousOwner = robots.subList(0, runtimes).stream()
                .filter(r -> r.get("baseUrl").asText().equals(last.get("baseUrl").asText()))
                .reduce((a, b) -> b).orElseThrow();
        var stopped = read(mvc.perform(auth(get("/api/robots/" + previousOwner.get("id").asLong()))));
        assertThat(stopped.get("enabled").asBoolean()).isFalse();
        assertThat(stopped.get("baseUrl").isNull()).isTrue();
        // and it was the least recently used of them: the first one started by this test
        assertThat(previousOwner.get("id").asLong()).isEqualTo(robots.get(0).get("id").asLong());

        // starting the same arm again is a no-op; the robot row is reused
        assertThat(simulate(last.get("modelId").asLong()).get("id").asLong()).isEqualTo(last.get("id").asLong());

        // deleting a model keeps its robot (run history) but detaches it
        mvc.perform(auth(delete("/api/robot-models/" + last.get("modelId").asLong()))).andExpect(status().isNoContent());
        var detached = read(mvc.perform(auth(get("/api/robots/" + last.get("id").asLong()))));
        assertThat(detached.get("modelId").isNull()).isTrue();
        assertThat(detached.get("enabled").asBoolean()).isFalse();
    }

    @Test
    void sceneObjectsAndMeshesAreSentWithTheArm() throws Exception {
        var scene = read(mvc.perform(auth(post("/api/scenes")).contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"cell-%s","data":{"mount":[0,0,0.75,0,0,0],"floor":true,
                 "objects":[{"name":"table","shape":"box","size":[1,1,0.05],"position":[0.5,0,0.725]}]}}"""
                        .formatted(UUID.randomUUID()))).andExpect(status().isCreated()));
        var sceneId = scene.get("id").asLong();
        var withMesh = """
                {"name":"%s","data":{"mount":[0,0,0.75,0,0,0],"floor":true,"objects":[
                  {"name":"table","shape":"box","size":[1,1,0.05],"position":[0.5,0,0.725]},
                  {"name":"fixture","shape":"mesh","mesh":"cell.stl","position":[0.5,0.3,0.75],"scale":[0.001,0.001,0.001]}]}}"""
                .formatted(scene.get("name").asText());
        mvc.perform(auth(put("/api/scenes/" + sceneId)).contentType(MediaType.APPLICATION_JSON).content(withMesh))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("upload the mesh file")));
        mvc.perform(auth(multipart("/api/scenes/" + sceneId + "/files")
                        .file(new MockMultipartFile("file", "cell.stl", "model/stl", "solid cell".getBytes(StandardCharsets.UTF_8)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.files[0].name").value("cell.stl"));
        mvc.perform(auth(multipart("/api/scenes/" + sceneId + "/files")
                        .file(new MockMultipartFile("file", "evil.exe", "application/octet-stream", new byte[]{1}))))
                .andExpect(status().isBadRequest());
        mvc.perform(auth(put("/api/scenes/" + sceneId)).contentType(MediaType.APPLICATION_JSON).content(withMesh))
                .andExpect(status().isOk());

        var robot = simulate(uploadModel("").get("id").asLong(), sceneId);
        try {
            assertThat(robot.get("sceneId").asLong()).isEqualTo(sceneId);
            var bundle = fake.loadedBundle(robot.get("baseUrl").asText());
            var params = (JsonNode) bundle.get("params");
            assertThat(params.at("/scene/mount/2").asDouble()).isEqualTo(0.75);
            assertThat(params.at("/scene/objects/1/mesh").asText()).isEqualTo("scene/cell.stl");
            assertThat(bundle.get("files").toString()).contains("scene/cell.stl");

            mvc.perform(auth(delete("/api/scenes/" + sceneId + "/files/cell.stl"))).andExpect(status().isConflict());
            mvc.perform(auth(get("/api/scenes/" + sceneId + "/files/cell.stl"))).andExpect(status().isOk());

            // back to the bare floor: pushed again without the scene
            simulate(robot.get("modelId").asLong(), null);
            var floorOnly = (JsonNode) fake.loadedBundle(robot.get("baseUrl").asText()).get("params");
            assertThat(floorOnly.at("/scene/objects").size()).isZero();
        } finally {
            release(robot);
        }
    }

    @Test
    void sharedPosesWorkByToolOnAnyArmAndByJointsOnlyWithTheSameJointCount() throws Exception {
        var robot = simulate(uploadModel("home_pose: [0.1, 0.2]\n").get("id").asLong());
        try {
            // the fake arm reports 6 joints while the model has 2: like a pose taught on another arm
            fake.arm(robot.get("baseUrl").asText()).joints = java.util.List.of(0.0, -1.57, 1.57, -1.57, -1.57, 0.0);
            waitUntil(() -> liveJointCount(robot.get("id").asLong()) == 6);
            var pose = read(mvc.perform(auth(post("/api/poses/teach")).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"pick-%s\",\"robotId\":%d}".formatted(UUID.randomUUID(), robot.get("id").asLong())))
                    .andExpect(status().isCreated()));
            assertThat(pose.get("tcp").get("xyz").size()).isEqualTo(3);
            assertThat(pose.get("modelId").asLong()).isEqualTo(robot.get("modelId").asLong());
            var poseId = pose.get("id").asLong();

            var byTool = waitForFinal(startRun(saveProgram("""
                    {"body":[{"id":"t","op":"move_saved_pose","poseId":%d,"target":"tool","motion":"LIN"}]}""".formatted(poseId)),
                    robot.get("id").asLong()));
            assertThat(byTool.get("status").asText()).isEqualTo("SUCCEEDED");

            var byJoints = waitForFinal(startRun(saveProgram("""
                    {"body":[{"id":"j","op":"move_saved_pose","poseId":%d}]}""".formatted(poseId)), robot.get("id").asLong()));
            assertThat(byJoints.get("status").asText()).isEqualTo("FAILED");
            assertThat(byJoints.get("message").asText()).contains("has 6 joints but this arm has 2");
            assertThat(byJoints.get("currentBlock").asText()).isEqualTo("j");
        } finally {
            release(robot);
        }
    }

    @Test
    void armCanBeMovedByHandButNotWhileATaskRuns() throws Exception {
        var robot = simulate(uploadModel("").get("id").asLong());
        var arm = fake.arm(robot.get("baseUrl").asText());
        try {
            mvc.perform(auth(post("/api/robots/" + robot.get("id").asLong() + "/move")).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"type\":\"relative\",\"xyz\":[0,0,-0.05],\"motion\":\"LIN\",\"velocity\":20}"))
                    .andExpect(status().isOk());
            waitUntil(() -> arm.commands.stream().anyMatch(c -> c instanceof com.yang.armops.gateway.MotionCommand.RelativeMove));
            waitUntil(() -> liveStatus(robot.get("id").asLong()).startsWith("finish"));

            arm.moveMillis = 1500;
            var runId = startRun(saveProgram("{\"body\":[{\"id\":\"d\",\"op\":\"move_relative\",\"dx\":{\"num\":0},"
                    + "\"dy\":{\"num\":0},\"dz\":{\"num\":-10},\"motion\":\"LIN\"}]}"), robot.get("id").asLong());
            mvc.perform(auth(post("/api/robots/" + robot.get("id").asLong() + "/move")).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"type\":\"joint\",\"joints\":[0,0],\"motion\":\"PTP\",\"velocity\":20}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("running a task")));
            waitForFinal(runId);
        } finally {
            arm.moveMillis = 200;
            release(robot);
        }
    }

    @Test
    void comparisonRunsTheMissionOnEachArmInTurn() throws Exception {
        var samples = read(mvc.perform(auth(get("/api/robot-models/samples"))).andExpect(status().isOk()));
        assertThat(samples.findValuesAsText("id")).contains("demo-6dof");
        var demo = read(mvc.perform(auth(post("/api/robot-models/samples/demo-6dof")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"demo-%s\"}".formatted(UUID.randomUUID()))).andExpect(status().isCreated()));
        assertThat(demo.get("armJoints")).hasSize(6);
        var mini = uploadModel("home_pose: [0.1, 0.2]\n");

        // two joint values: fine for the 2-joint arm, a clear error for the 6-joint one
        var mission = saveProgram("{\"body\":[{\"id\":\"j\",\"op\":\"move_joints\",\"joints\":[{\"num\":10},{\"num\":20}]}]}");
        var comparison = read(mvc.perform(auth(post("/api/comparisons")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"missionId\":%d,\"modelIds\":[%d,%d]}".formatted(mission, mini.get("id").asLong(), demo.get("id").asLong())))
                .andExpect(status().isAccepted()));
        var id = comparison.get("id").asLong();
        JsonNode result = null;
        var deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) {
            result = read(mvc.perform(auth(get("/api/comparisons/" + id))));
            if (result.get("status").asText().equals("DONE")) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(result.get("status").asText()).isEqualTo("DONE");
        var entries = result.get("entries");
        assertThat(entries.get(0).get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(entries.get(0).get("moves").asInt()).isEqualTo(1);
        assertThat(entries.get(1).get("status").asText()).isEqualTo("FAILED");
        assertThat(entries.get(1).get("message").asText()).contains("has 2 joints but this arm has 6");
        assertThat(entries.get(1).get("failedBlock").asText()).isEqualTo("j");
        var run = read(mvc.perform(auth(get("/api/runs/" + entries.get(0).get("runId").asLong()))));
        assertThat(run.get("comparisonId").asLong()).isEqualTo(id);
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
        var result = mvc.perform(auth(multipart("/api/robot-models").file(file).param("name", "mini-" + UUID.randomUUID())));
        return read(result.andExpect(status().isCreated()));
    }

    private JsonNode simulate(long modelId) throws Exception {
        return simulate(modelId, null);
    }

    private JsonNode simulate(long modelId, Long sceneId) throws Exception {
        var robot = read(mvc.perform(auth(post("/api/robot-models/" + modelId + "/simulate"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"sceneId\":" + sceneId + "}"))
                .andExpect(status().isOk()));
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
        // The poller reports the arm state every 50 ms; right after a previous run or move the
        // last report can still say "executing", and starting would be refused as busy.
        waitUntil(() -> !liveStatus(robotId).matches("(executing|loading).*"));
        var result = mvc.perform(auth(post("/api/missions/" + missionId + "/runs")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"robotId\":" + robotId + "}"));
        return read(result.andExpect(status().isAccepted())).get("id").asLong();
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
            return live != null && !live.isNull() && live.get("online").asBoolean()
                    && !live.get("armStatus").asText().startsWith("loading");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String liveStatus(long robotId) {
        try {
            return read(mvc.perform(auth(get("/api/robots/" + robotId)))).at("/live/armStatus").asText();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private int liveJointCount(long robotId) {
        try {
            return read(mvc.perform(auth(get("/api/robots/" + robotId)))).at("/live/joints").size();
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
