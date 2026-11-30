package com.yang.armops.programs;

import com.fasterxml.jackson.databind.JsonNode;
import com.yang.armops.gateway.MotionType;
import com.yang.armops.programs.Program.Expr;
import com.yang.armops.programs.Program.Stmt;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Turns the program JSON sent by the editor into a {@link Program}, checking
 * every node. The JSON comes from the browser, so it is treated as untrusted:
 * unknown operations, wrong types, oversized or too deeply nested programs
 * are rejected with the id of the offending block.
 */
public final class ProgramParser {
    static final int MAX_NODES = 5000;
    static final int MAX_DEPTH = 30;
    private static final Set<String> ARITH = Set.of("+", "-", "*", "/", "%", "^");
    private static final Set<String> COMPARE = Set.of("==", "!=", "<", "<=", ">", ">=");
    private static final Set<String> FUNCTIONS = Set.of("round", "floor", "ceil", "abs", "sqrt", "sin", "cos");

    private int nodes;

    private ProgramParser() {
    }

    public static Program parse(JsonNode json) {
        if (json == null || !json.path("body").isArray()) {
            throw new ProgramException(null, "Program must be an object with a body array");
        }
        return new Program(new ProgramParser().statements(json.path("body"), 0));
    }

    private List<Stmt> statements(JsonNode array, int depth) {
        if (depth > MAX_DEPTH) {
            throw new ProgramException(null, "Blocks are nested more than " + MAX_DEPTH + " levels deep");
        }
        if (array == null || array.isMissingNode() || array.isNull()) {
            return List.of();
        }
        if (!array.isArray()) {
            throw new ProgramException(null, "Expected a list of blocks");
        }
        var result = new ArrayList<Stmt>();
        for (var node : array) {
            result.add(statement(node, depth));
        }
        return result;
    }

    private Stmt statement(JsonNode n, int depth) {
        count(null);
        var id = n.path("id").asText(null);
        if (id == null || id.isBlank() || id.length() > 64) {
            throw new ProgramException(null, "Every block needs an id (max 64 characters)");
        }
        var op = n.path("op").asText("");
        return switch (op) {
            case "move_joints" -> {
                var joints = new ArrayList<Expr>();
                if (!n.path("joints").isArray() || n.path("joints").isEmpty() || n.path("joints").size() > 20) {
                    throw new ProgramException(id, "move_joints needs 1-20 joint values");
                }
                n.path("joints").forEach(j -> joints.add(expr(j, id, depth)));
                yield new Program.MoveJoints(id, joints, motion(n, id));
            }
            case "move_saved_pose" -> {
                if (!n.path("poseId").canConvertToLong()) {
                    throw new ProgramException(id, "Choose a saved pose");
                }
                var target = n.path("target").asText("joints");
                if (!target.equals("joints") && !target.equals("tool")) {
                    throw new ProgramException(id, "target must be joints or tool");
                }
                yield new Program.MoveSavedPose(id, n.path("poseId").asLong(), target.equals("tool"), motion(n, id));
            }
            case "move_pose" -> new Program.MovePose(id, expr(n.get("x"), id, depth), expr(n.get("y"), id, depth),
                    expr(n.get("z"), id, depth), expr(n.get("roll"), id, depth), expr(n.get("pitch"), id, depth),
                    expr(n.get("yaw"), id, depth), motion(n, id));
            case "move_position" -> new Program.MovePosition(id, expr(n.get("x"), id, depth),
                    expr(n.get("y"), id, depth), expr(n.get("z"), id, depth), motion(n, id));
            case "move_relative" -> new Program.MoveRelative(id, expr(n.get("dx"), id, depth),
                    expr(n.get("dy"), id, depth), expr(n.get("dz"), id, depth), motion(n, id));
            case "move_home" -> new Program.MoveHome(id, motion(n, id));
            case "set_speed" -> new Program.SetSpeed(id, expr(n.get("percent"), id, depth));
            case "wait" -> new Program.Wait(id, expr(n.get("seconds"), id, depth));
            case "set_tool" -> {
                var state = n.path("state").asText("");
                if (!state.equals("open") && !state.equals("close")) {
                    throw new ProgramException(id, "Tool state must be open or close");
                }
                yield new Program.SetTool(id, state.equals("close"));
            }
            case "log" -> new Program.Log(id, expr(n.get("message"), id, depth));
            case "set_var" -> new Program.SetVar(id, name(n, id), expr(n.get("value"), id, depth));
            case "change_var" -> new Program.ChangeVar(id, name(n, id), expr(n.get("by"), id, depth));
            case "repeat" -> new Program.Repeat(id, expr(n.get("times"), id, depth), statements(n.get("body"), depth + 1));
            case "for_range" -> new Program.ForRange(id, name(n, id), expr(n.get("from"), id, depth),
                    expr(n.get("to"), id, depth), n.hasNonNull("by") ? expr(n.get("by"), id, depth) : new Program.Num(1),
                    statements(n.get("body"), depth + 1));
            case "if" -> new Program.If(id, expr(n.get("cond"), id, depth), statements(n.get("then"), depth + 1),
                    statements(n.get("else"), depth + 1));
            default -> throw new ProgramException(id, "Unknown block operation: " + op);
        };
    }

    private Expr expr(JsonNode n, String blockId, int depth) {
        count(blockId);
        if (depth > MAX_DEPTH * 2) {
            throw new ProgramException(blockId, "Expression is nested too deeply");
        }
        if (n == null || n.isNull() || n.isMissingNode()) {
            throw new ProgramException(blockId, "An input of this block is empty");
        }
        if (n.has("num")) {
            if (!n.get("num").isNumber() || !Double.isFinite(n.get("num").asDouble())) {
                throw new ProgramException(blockId, "Not a number: " + n.get("num"));
            }
            return new Program.Num(n.get("num").asDouble());
        }
        if (n.has("text")) {
            var text = n.get("text").asText();
            if (text.length() > 500) {
                throw new ProgramException(blockId, "Text is longer than 500 characters");
            }
            return new Program.Text(text);
        }
        if (n.has("bool")) {
            return new Program.Bool(n.get("bool").asBoolean());
        }
        if (n.has("var")) {
            return new Program.Var(checkName(n.get("var").asText(), blockId));
        }
        if (n.has("op")) {
            var op = n.get("op").asText();
            if (!ARITH.contains(op)) {
                throw new ProgramException(blockId, "Unknown operator " + op);
            }
            return new Program.Arith(op, expr(n.get("a"), blockId, depth + 1), expr(n.get("b"), blockId, depth + 1));
        }
        if (n.has("cmp")) {
            var op = n.get("cmp").asText();
            if (!COMPARE.contains(op)) {
                throw new ProgramException(blockId, "Unknown comparison " + op);
            }
            return new Program.Compare(op, expr(n.get("a"), blockId, depth + 1), expr(n.get("b"), blockId, depth + 1));
        }
        if (n.has("logic")) {
            var op = n.get("logic").asText();
            if (!op.equals("and") && !op.equals("or")) {
                throw new ProgramException(blockId, "Unknown logic operator " + op);
            }
            return new Program.Logic(op, expr(n.get("a"), blockId, depth + 1), expr(n.get("b"), blockId, depth + 1));
        }
        if (n.has("not")) {
            return new Program.Not(expr(n.get("not"), blockId, depth + 1));
        }
        if (n.has("fn")) {
            var fn = n.get("fn").asText();
            if (!FUNCTIONS.contains(fn)) {
                throw new ProgramException(blockId, "Unknown function " + fn);
            }
            return new Program.Fn(fn, expr(n.get("a"), blockId, depth + 1));
        }
        if (n.has("tcp")) {
            var axis = n.get("tcp").asText();
            if (!Set.of("x", "y", "z").contains(axis)) {
                throw new ProgramException(blockId, "TCP axis must be x, y or z");
            }
            return new Program.Tcp(axis);
        }
        if (n.has("join")) {
            var parts = new ArrayList<Expr>();
            if (!n.get("join").isArray() || n.get("join").size() > 20) {
                throw new ProgramException(blockId, "join needs at most 20 parts");
            }
            n.get("join").forEach(p -> parts.add(expr(p, blockId, depth + 1)));
            return new Program.Join(parts);
        }
        throw new ProgramException(blockId, "Unknown value block: " + n);
    }

    private static MotionType motion(JsonNode n, String id) {
        var value = n.path("motion").asText("PTP");
        try {
            return MotionType.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new ProgramException(id, "Motion must be PTP, LIN or FREE");
        }
    }

    private static String name(JsonNode n, String id) {
        return checkName(n.path("name").asText(""), id);
    }

    private static String checkName(String name, String id) {
        if (name.isBlank() || name.length() > 50) {
            throw new ProgramException(id, "Variable names must be 1-50 characters");
        }
        return name;
    }

    private void count(String blockId) {
        if (++nodes > MAX_NODES) {
            throw new ProgramException(blockId, "Program is too large (more than " + MAX_NODES + " nodes)");
        }
    }
}
