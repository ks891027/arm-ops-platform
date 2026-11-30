package com.yang.armops.programs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yang.armops.gateway.MotionType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProgramParserTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Program parse(String json) throws Exception {
        return ProgramParser.parse(MAPPER.readTree(json));
    }

    @Test
    void parsesNestedProgram() throws Exception {
        var program = parse("""
                {"body": [
                  {"id": "a", "op": "set_speed", "percent": {"num": 50}},
                  {"id": "b", "op": "repeat", "times": {"num": 3}, "body": [
                    {"id": "c", "op": "move_relative", "dx": {"num": 0}, "dy": {"num": 10}, "dz": {"num": 0}, "motion": "LIN"},
                    {"id": "d", "op": "if", "cond": {"cmp": ">", "a": {"tcp": "z"}, "b": {"num": 100}},
                     "then": [{"id": "e", "op": "log", "message": {"join": [{"text": "z="}, {"tcp": "z"}]}}]}
                  ]}
                ]}""");
        assertThat(program.body()).hasSize(2);
        var repeat = (Program.Repeat) program.body().get(1);
        assertThat(((Program.MoveRelative) repeat.body().get(0)).motion()).isEqualTo(MotionType.LIN);
        assertThat(((Program.If) repeat.body().get(1)).otherwise()).isEmpty();
    }

    @Test
    void unknownOperationNamesTheBlock() {
        assertThatThrownBy(() -> parse("{\"body\": [{\"id\": \"x1\", \"op\": \"rm_rf\"}]}"))
                .isInstanceOf(ProgramException.class)
                .hasMessageContaining("rm_rf")
                .extracting(e -> ((ProgramException) e).blockId()).isEqualTo("x1");
    }

    @Test
    void emptyInputIsReported() {
        assertThatThrownBy(() -> parse("{\"body\": [{\"id\": \"w\", \"op\": \"wait\"}]}"))
                .isInstanceOf(ProgramException.class)
                .hasMessageContaining("empty");
    }

    @Test
    void badMotionAndOperatorAreRejected() {
        assertThatThrownBy(() -> parse("{\"body\": [{\"id\": \"m\", \"op\": \"move_home\", \"motion\": \"TELEPORT\"}]}"))
                .hasMessageContaining("PTP, LIN or FREE");
        assertThatThrownBy(() -> parse("{\"body\": [{\"id\": \"s\", \"op\": \"set_speed\", \"percent\": {\"op\": \"<<\", \"a\": {\"num\": 1}, \"b\": {\"num\": 2}}}]}"))
                .hasMessageContaining("Unknown operator");
    }

    @Test
    void blocksNeedIds() {
        assertThatThrownBy(() -> parse("{\"body\": [{\"op\": \"move_home\"}]}")).hasMessageContaining("id");
    }

    @Test
    void deeplyNestedProgramIsRejected() {
        var json = new StringBuilder("{\"body\": [");
        for (int i = 0; i < 40; i++) {
            json.append("{\"id\": \"r").append(i).append("\", \"op\": \"repeat\", \"times\": {\"num\": 1}, \"body\": [");
        }
        json.append("]}".repeat(40)).append("]}");
        assertThatThrownBy(() -> parse(json.toString())).hasMessageContaining("nested");
    }
}
