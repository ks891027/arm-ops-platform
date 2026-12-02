package com.yang.armops.programs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yang.armops.gateway.MotionCommand;
import com.yang.armops.gateway.MotionType;
import com.yang.armops.gateway.TcpPose;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class ProgramInterpreterTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Records what the program asked for; the tool sits at (100, 0, 300) mm and moves with relative moves. */
    static class RecordingHost implements ProgramHost {
        final List<MotionCommand> moves = new ArrayList<>();
        final List<String> logs = new ArrayList<>();
        final List<String> tool = new ArrayList<>();
        double sleptSeconds;
        double[] tcp = {0.1, 0.0, 0.3};
        int cancelAfterStatements = Integer.MAX_VALUE;
        int statements;

        @Override
        public void beforeStatement(String blockId) {
            if (++statements > cancelAfterStatements) {
                throw new IllegalStateException("canceled");
            }
        }

        @Override
        public void move(String blockId, MotionCommand command) {
            moves.add(command);
            if (command instanceof MotionCommand.RelativeMove r) {
                for (int i = 0; i < 3; i++) {
                    tcp[i] += r.xyz().get(i);
                }
            }
        }

        @Override
        public SavedPose savedPose(String blockId, long poseId) {
            if (poseId == 9) { // typed in by hand: no tool position, and 7 joints
                return new SavedPose("typed", List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0), null);
            }
            return new SavedPose("p" + poseId, List.of(0.1 * poseId, 0.0, 0.0, 0.0, 0.0, 0.0),
                    new TcpPose(List.of(0.4, 0.1, 0.9), List.of(Math.PI, 0.0, 0.0)));
        }

        @Override
        public int jointCount(String blockId) {
            return 6;
        }

        @Override
        public List<Double> homePose(String blockId) {
            return List.of(0.0, 0.5, 1.0, 0.0, 0.0, 0.0);
        }

        @Override
        public TcpPose tcp(String blockId) {
            return new TcpPose(List.of(tcp[0], tcp[1], tcp[2]), List.of(Math.PI, 0.0, 0.0));
        }

        @Override
        public void setTool(String blockId, boolean closed) {
            tool.add(closed ? "close" : "open");
        }

        @Override
        public void sleep(String blockId, double seconds) {
            sleptSeconds += seconds;
        }

        @Override
        public void log(String blockId, String message) {
            logs.add(message);
        }
    }

    private static RecordingHost run(String body) throws Exception {
        var host = new RecordingHost();
        new ProgramInterpreter(host).run(ProgramParser.parse(MAPPER.readTree("{\"body\": " + body + "}")));
        return host;
    }

    @Test
    void poseMoveConvertsMillimetresAndDegrees() throws Exception {
        var host = run("""
                [{"id": "s", "op": "set_speed", "percent": {"num": 50}},
                 {"id": "p", "op": "move_pose", "x": {"num": 450}, "y": {"num": -200}, "z": {"num": 300},
                  "roll": {"num": 180}, "pitch": {"num": 0}, "yaw": {"num": 90}, "motion": "LIN"}]""");
        var move = (MotionCommand.PoseMove) host.moves.get(0);
        assertThat(move.xyz()).containsExactly(0.45, -0.2, 0.3);
        assertThat(move.rpy().get(0)).isCloseTo(Math.PI, within(1e-9));
        assertThat(move.rpy().get(2)).isCloseTo(Math.PI / 2, within(1e-9));
        assertThat(move.motion()).isEqualTo(MotionType.LIN);
        assertThat(move.velocity()).isEqualTo(0.5);
    }

    @Test
    void gridWithNestedCountLoops() throws Exception {
        // a 3 x 2 grid of points, 50 mm apart: the kind of task users build from blocks
        var host = run("""
                [{"id": "f1", "op": "for_range", "name": "row", "from": {"num": 0}, "to": {"num": 2}, "body": [
                   {"id": "f2", "op": "for_range", "name": "col", "from": {"num": 0}, "to": {"num": 1}, "body": [
                     {"id": "m", "op": "move_pose",
                      "x": {"op": "+", "a": {"num": 400}, "b": {"op": "*", "a": {"var": "row"}, "b": {"num": 50}}},
                      "y": {"op": "*", "a": {"var": "col"}, "b": {"num": 50}}, "z": {"num": 200},
                      "roll": {"num": 180}, "pitch": {"num": 0}, "yaw": {"num": 0}, "motion": "PTP"}]}]}]""");
        assertThat(host.moves).hasSize(6);
        var last = (MotionCommand.PoseMove) host.moves.get(5);
        assertThat(last.xyz().get(0)).isCloseTo(0.5, within(1e-9));
        assertThat(last.xyz().get(1)).isCloseTo(0.05, within(1e-9));
    }

    @Test
    void variablesConditionsAndLogs() throws Exception {
        var host = run("""
                [{"id": "a", "op": "set_var", "name": "n", "value": {"num": 0}},
                 {"id": "r", "op": "repeat", "times": {"num": 4}, "body": [
                   {"id": "c", "op": "change_var", "name": "n", "by": {"num": 1}},
                   {"id": "i", "op": "if", "cond": {"cmp": "==", "a": {"op": "%", "a": {"var": "n"}, "b": {"num": 2}}, "b": {"num": 0}},
                    "then": [{"id": "t", "op": "set_tool", "state": "close"}],
                    "else": [{"id": "o", "op": "set_tool", "state": "open"}]}]},
                 {"id": "l", "op": "log", "message": {"join": [{"text": "n = "}, {"var": "n"}]}}]""");
        assertThat(host.tool).containsExactly("open", "close", "open", "close");
        assertThat(host.logs).containsExactly("n = 4");
    }

    @Test
    void relativeMovesAndTcpReporter() throws Exception {
        var host = run("""
                [{"id": "d", "op": "move_relative", "dx": {"num": 0}, "dy": {"num": 0}, "dz": {"num": -50}, "motion": "LIN"},
                 {"id": "l", "op": "log", "message": {"fn": "round", "a": {"tcp": "z"}}}]""");
        assertThat(((MotionCommand.RelativeMove) host.moves.get(0)).xyz()).containsExactly(0.0, 0.0, -0.05);
        assertThat(host.logs).containsExactly("250");
    }

    @Test
    void movePositionKeepsTheCurrentToolOrientation() throws Exception {
        var host = run("""
                [{"id": "p", "op": "move_position", "x": {"num": 300}, "y": {"num": 100}, "z": {"num": 200}, "motion": "PTP"}]""");
        var move = (MotionCommand.PoseMove) host.moves.get(0);
        assertThat(move.xyz()).containsExactly(0.3, 0.1, 0.2);
        assertThat(move.rpy()).containsExactly(Math.PI, 0.0, 0.0);   // what RecordingHost reports as current
    }

    @Test
    void savedPoseAndHomeAreJointMoves() throws Exception {
        var host = run("""
                [{"id": "p", "op": "move_saved_pose", "poseId": 3, "motion": "FREE"},
                 {"id": "h", "op": "move_home"}]""");
        assertThat(((MotionCommand.JointMove) host.moves.get(0)).joints().get(0)).isCloseTo(0.3, within(1e-9));
        assertThat(host.moves.get(0).motion()).isEqualTo(MotionType.FREE);
        assertThat(((MotionCommand.JointMove) host.moves.get(1)).joints()).containsExactly(0.0, 0.5, 1.0, 0.0, 0.0, 0.0);
    }

    @Test
    void savedPoseByToolGoesToItsToolPosition() throws Exception {
        var host = run("[{\"id\": \"p\", \"op\": \"move_saved_pose\", \"poseId\": 3, \"target\": \"tool\", \"motion\": \"LIN\"}]");
        var move = (MotionCommand.PoseMove) host.moves.get(0);
        assertThat(move.xyz()).containsExactly(0.4, 0.1, 0.9);
        assertThat(move.motion()).isEqualTo(MotionType.LIN);
    }

    @Test
    void poseWithOtherJointCountOrNoToolPositionIsAClearError() {
        assertThatThrownBy(() -> run("[{\"id\": \"j\", \"op\": \"move_saved_pose\", \"poseId\": 9}]"))
                .isInstanceOf(ProgramException.class)
                .hasMessageContaining("has 7 joints but this arm has 6");
        assertThatThrownBy(() -> run("[{\"id\": \"t\", \"op\": \"move_saved_pose\", \"poseId\": 9, \"target\": \"tool\"}]"))
                .isInstanceOf(ProgramException.class)
                .hasMessageContaining("no tool position");
    }

    @Test
    void runtimeErrorsNameTheBlock() {
        assertThatThrownBy(() -> run("[{\"id\": \"div\", \"op\": \"log\", \"message\": {\"op\": \"/\", \"a\": {\"num\": 1}, \"b\": {\"num\": 0}}}]"))
                .isInstanceOf(ProgramException.class)
                .extracting(e -> ((ProgramException) e).blockId()).isEqualTo("div");
        assertThatThrownBy(() -> run("[{\"id\": \"sp\", \"op\": \"set_speed\", \"percent\": {\"num\": 150}}]"))
                .hasMessageContaining("Speed must be between 1 and 100");
        assertThatThrownBy(() -> run("[{\"id\": \"w\", \"op\": \"wait\", \"seconds\": {\"num\": 99999}}]"))
                .hasMessageContaining("Wait must be");
        assertThatThrownBy(() -> run("[{\"id\": \"t\", \"op\": \"set_speed\", \"percent\": {\"text\": \"fast\"}}]"))
                .hasMessageContaining("Expected a number");
    }

    @Test
    void endlessLoopIsStopped() {
        assertThatThrownBy(() -> run("""
                [{"id": "r1", "op": "repeat", "times": {"num": 100000}, "body": [
                  {"id": "r2", "op": "repeat", "times": {"num": 100000}, "body": [
                    {"id": "v", "op": "change_var", "name": "x", "by": {"num": 1}}]}]}]"""))
                .isInstanceOf(ProgramException.class)
                .hasMessageContaining("endless loop");
    }

    @Test
    void emptyNestedLoopsStillUseUpSteps() {
        assertThatThrownBy(() -> run("""
                [{"id": "r1", "op": "repeat", "times": {"num": 100000}, "body": [
                  {"id": "r2", "op": "repeat", "times": {"num": 100000}, "body": []}]}]"""))
                .isInstanceOf(ProgramException.class)
                .hasMessageContaining("endless loop");
    }

    @Test
    void countLoopThatCannotAdvanceIsStopped() {
        assertThatThrownBy(() -> run("""
                [{"id": "f", "op": "for_range", "name": "i", "from": {"num": 1e20}, "to": {"num": 1e20},
                  "by": {"num": 1}, "body": []}]"""))
                .isInstanceOf(ProgramException.class)
                .hasMessageContaining("endless loop");
    }

    @Test
    void textThatIsNotAFiniteNumberIsRejected() {
        for (var text : List.of("NaN", "Infinity", "-Infinity", "1e999")) {
            assertThatThrownBy(() -> run("""
                    [{"id": "s", "op": "set_speed", "percent": {"text": "%s"}}]""".formatted(text)))
                    .as(text)
                    .isInstanceOf(ProgramException.class)
                    .hasMessageContaining("finite");
            var host = new RecordingHost();
            assertThatThrownBy(() -> new ProgramInterpreter(host).run(ProgramParser.parse(MAPPER.readTree("""
                    {"body": [{"id": "w", "op": "wait", "seconds": {"text": "%s"}},
                              {"id": "m", "op": "move_joints", "joints": [{"text": "%s"}], "motion": "PTP"}]}"""
                    .formatted(text, text)))))
                    .as(text)
                    .isInstanceOf(ProgramException.class);
            assertThat(host.moves).isEmpty();
        }
    }

    @Test
    void hostCancellationStopsTheProgram() {
        var host = new RecordingHost();
        host.cancelAfterStatements = 2;
        assertThatThrownBy(() -> new ProgramInterpreter(host).run(ProgramParser.parse(MAPPER.readTree("""
                {"body": [{"id": "a", "op": "move_home"}, {"id": "b", "op": "move_home"}, {"id": "c", "op": "move_home"}]}"""))))
                .hasMessage("canceled");
        assertThat(host.moves).hasSize(2);
    }
}
