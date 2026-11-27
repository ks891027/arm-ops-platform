package com.yang.armops.gateway;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class ArmStatusTest {
    @ParameterizedTest
    @CsvSource({
            "idle:,                          idle,      '',                  false, false, false",
            "executing:joint_target,         executing, joint_target,        true,  false, false",
            "paused:check,                   paused,    check,               true,  false, false",
            "finish:joint_target,            finish,    joint_target,        false, false, true",
            "failed:ethercat_protection,     failed,    ethercat_protection, false, true,  false",
    })
    void parsesStateAndDetail(String raw, String state, String detail, boolean busy, boolean failed, boolean finished) {
        var status = ArmStatus.parse(raw);
        assertThat(status.state()).isEqualTo(state);
        assertThat(status.detail()).isEqualTo(detail);
        assertThat(status.isBusy()).isEqualTo(busy);
        assertThat(status.isFailed()).isEqualTo(failed);
        assertThat(status.isFinished()).isEqualTo(finished);
    }

    @Test
    void emptyStatusIsUnknown() {
        assertThat(ArmStatus.parse("")).isEqualTo(ArmStatus.UNKNOWN);
        assertThat(ArmStatus.parse(null).isBusy()).isFalse();
    }
}
