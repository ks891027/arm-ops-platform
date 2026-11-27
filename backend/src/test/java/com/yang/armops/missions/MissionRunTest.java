package com.yang.armops.missions;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MissionRunTest {
    @Test
    void longRobotErrorsAreTruncatedToFitTheColumn() {
        var run = new MissionRun();
        run.setMessage("x".repeat(2000));
        assertThat(run.getMessage()).hasSize(500).endsWith("...");
    }
}
