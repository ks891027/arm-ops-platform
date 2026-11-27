package com.yang.armops.missions;

import org.junit.jupiter.api.Test;

import static com.yang.armops.missions.MissionStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class MissionStatusTest {
    @Test
    void queuedRunsCanStartOrBeStoppedBeforeStarting() {
        assertThat(QUEUED.allowedNext()).containsExactlyInAnyOrder(RUNNING, FAILED, CANCELED);
    }

    @Test
    void runningRunsEndInExactlyOneFinalState() {
        assertThat(RUNNING.allowedNext()).containsExactlyInAnyOrder(SUCCEEDED, FAILED, CANCELED);
    }

    @Test
    void finalStatesAreFinal() {
        for (var status : new MissionStatus[]{SUCCEEDED, FAILED, CANCELED}) {
            assertThat(status.allowedNext()).isEmpty();
            assertThat(status.isActive()).isFalse();
        }
    }

    @Test
    void cannotGoBackToRunning() {
        assertThat(SUCCEEDED.canTransitionTo(RUNNING)).isFalse();
        assertThat(RUNNING.canTransitionTo(QUEUED)).isFalse();
    }
}
