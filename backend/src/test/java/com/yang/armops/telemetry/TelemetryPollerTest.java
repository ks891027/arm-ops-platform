package com.yang.armops.telemetry;

import com.yang.armops.gateway.ArmStatus;
import com.yang.armops.gateway.RobotCommandRejectedException;
import com.yang.armops.gateway.RobotEndpoint;
import com.yang.armops.gateway.RobotGateway;
import com.yang.armops.gateway.RobotSnapshot;
import com.yang.armops.robots.RobotRepository;
import com.yang.armops.robots.RobotService;
import com.yang.armops.robots.RobotStateRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class TelemetryPollerTest {
    private static final RobotEndpoint ARM = new RobotEndpoint(1L, "arm", "http://arm:8591");

    private final RobotGateway gateway = mock(RobotGateway.class);
    private final RobotService robotService = mock(RobotService.class);
    private final RobotStateRegistry registry = new RobotStateRegistry();
    private TelemetryPoller poller;

    @BeforeEach
    void setUp() {
        poller = new TelemetryPoller(new TelemetryProperties(Duration.ofMillis(500)), mock(RobotRepository.class),
                robotService, gateway, registry, mock(SimpMessagingTemplate.class), new SimpleMeterRegistry(),
                mock(com.yang.armops.models.SimulationService.class));
    }

    private void robotReports(String status) {
        when(gateway.fetchState(ARM)).thenReturn(
                new RobotSnapshot(List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0), ArmStatus.parse(status), 0.01));
    }

    @Test
    void anyBadReadingMarksTheRobotOffline() {
        robotReports("idle:");
        poller.poll(ARM);
        assertThat(registry.get(1L).orElseThrow().online()).isTrue();

        when(gateway.fetchState(ARM)).thenThrow(new RobotCommandRejectedException("arm: 404"));
        poller.poll(ARM);

        assertThat(registry.get(1L).orElseThrow().online()).isFalse();
        verify(robotService).recordEvent(1L, "OFFLINE", "idle:");
    }

    @Test
    void onlyTransitionsAreRecorded() {
        robotReports("idle:");
        poller.poll(ARM);
        poller.poll(ARM);
        robotReports("executing:check");
        poller.poll(ARM);

        verify(robotService, times(2)).recordEvent(anyLong(), any(), any());
        verify(robotService).recordEvent(1L, "executing:check", "idle:");
    }

    @Test
    void transitionIsRetriedWhenSavingTheEventFails() {
        robotReports("idle:");
        poller.poll(ARM);
        robotReports("failed:ethercat_protection");
        doThrow(new RuntimeException("db down")).when(robotService)
                .recordEvent(1L, "failed:ethercat_protection", "idle:");

        assertThatThrownBy(() -> poller.poll(ARM)).hasMessage("db down");
        assertThat(registry.get(1L).orElseThrow().armStatus()).isEqualTo("idle:");

        doNothing().when(robotService).recordEvent(eq(1L), any(), any());
        poller.poll(ARM);
        verify(robotService, times(2)).recordEvent(1L, "failed:ethercat_protection", "idle:");
        assertThat(registry.get(1L).orElseThrow().armStatus()).isEqualTo("failed:ethercat_protection");
    }
}
