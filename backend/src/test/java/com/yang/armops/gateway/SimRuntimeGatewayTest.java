package com.yang.armops.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

/** Pins the HTTP contract with the simulation runtime (see sim-runtime/sim_runtime/bridge.py). */
class SimRuntimeGatewayTest {
    private static final RobotEndpoint ARM = new RobotEndpoint(1L, "amr100", "http://arm:8591");

    private MockRestServiceServer server;
    private SimRuntimeGateway gateway;

    @BeforeEach
    void setUp() {
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        gateway = new SimRuntimeGateway(builder.build(), new ObjectMapper());
    }

    @Test
    void readsJointsAndStatusFromState() {
        server.expect(requestTo("http://arm:8591/api/state")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"joints": {"names": ["a","b","c","d","e","f"], "positions": [0.1,0.2,0.3,0.4,0.5,0.6], "age": 0.03},
                         "arm_status": {"value": "executing:check", "age": 1.2}}""", MediaType.APPLICATION_JSON));

        var snapshot = gateway.fetchState(ARM);

        assertThat(snapshot.joints()).containsExactly(0.1, 0.2, 0.3, 0.4, 0.5, 0.6);
        assertThat(snapshot.status().isBusy()).isTrue();
        assertThat(snapshot.jointsAgeSeconds()).isEqualTo(0.03);
    }

    @Test
    void stateWithoutJointStatesGivesEmptyJoints() {
        server.expect(requestTo("http://arm:8591/api/state")).andRespond(withSuccess("""
                {"joints": {"positions": null, "age": null}, "arm_status": {"value": "idle:"}}""",
                MediaType.APPLICATION_JSON));

        assertThat(gateway.fetchState(ARM).joints()).isEmpty();
    }

    @Test
    void startMovePlansThenExecutesThePreview() {
        server.expect(requestTo("http://arm:8591/api/plan")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.joints.length()").value(6))
                .andExpect(jsonPath("$.speed").value("low"))
                .andRespond(withSuccess("{\"ok\": true, \"preview_id\": \"abc123\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://arm:8591/api/execute"))
                .andExpect(jsonPath("$.preview_id").value("abc123"))
                .andRespond(withSuccess("{\"ok\": true}", MediaType.APPLICATION_JSON));

        gateway.startMove(ARM, new JointTarget(List.of(0.0, -1.57, 1.57, -1.57, -1.57, 0.0), Speed.LOW));

        server.verify();
    }

    @Test
    void robotRefusalBecomesRejectedWithItsMessage() {
        server.expect(requestTo("http://arm:8591/api/plan")).andRespond(withStatus(HttpStatus.CONFLICT)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"ok\": false, \"error\": \"手臂正在執行（executing:check），等它結束再預覽\"}"));

        assertThatThrownBy(() -> gateway.startMove(ARM,
                new JointTarget(List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0), Speed.HIGH)))
                .isInstanceOf(RobotCommandRejectedException.class)
                .hasMessageContaining("手臂正在執行");
    }

    @Test
    void serverErrorBecomesUnreachable() {
        server.expect(requestTo("http://arm:8591/api/state")).andRespond(withServerError());

        assertThatThrownBy(() -> gateway.fetchState(ARM)).isInstanceOf(RobotUnreachableException.class);
    }

    @Test
    void cancelSendsNonLatchingCancel() {
        server.expect(requestTo("http://arm:8591/api/arm_control"))
                .andExpect(jsonPath("$.state").value("cancel"))
                .andRespond(withSuccess("{\"ok\": true}", MediaType.APPLICATION_JSON));

        gateway.cancel(ARM);

        server.verify();
    }
}
