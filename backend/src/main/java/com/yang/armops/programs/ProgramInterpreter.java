package com.yang.armops.programs;

import com.yang.armops.gateway.MotionCommand;
import com.yang.armops.programs.Program.Expr;
import com.yang.armops.programs.Program.Stmt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs a {@link Program} statement by statement. Values are numbers, text or
 * booleans; unset variables are 0 (like Scratch). Hard limits stop runaway
 * programs (an endless loop must not keep a robot busy forever).
 */
public class ProgramInterpreter {
    static final long MAX_STATEMENTS = 200_000;
    static final long MAX_MOTIONS = 20_000;
    static final double MAX_REPEAT = 100_000;
    static final double MAX_WAIT_SECONDS = 3_600;

    private final ProgramHost host;
    private final Map<String, Object> variables = new HashMap<>();
    private double speedPercent = 30;
    private long statements;
    private long motions;

    public ProgramInterpreter(ProgramHost host) {
        this.host = host;
    }

    public void run(Program program) {
        execute(program.body());
    }

    public long motions() {
        return motions;
    }

    private void requireJointCount(String blockId, int given, String what) {
        int arm = host.jointCount(blockId);
        if (arm >= 0 && given != arm) {
            throw new ProgramException(blockId, what + " has " + given + " joints but this arm has " + arm
                    + (what.startsWith("Pose") ? "; move to it by tool position instead" : ""));
        }
    }

    private void execute(List<Stmt> body) {
        for (var statement : body) {
            tick(statement.id());
            step(statement);
        }
    }

    /**
     * Counts one step against the budget and gives the host a chance to cancel. Loops call it
     * on every pass too, so a loop with an empty body still uses up steps and can be canceled.
     */
    private void tick(String blockId) {
        if (++statements > MAX_STATEMENTS) {
            throw new ProgramException(blockId, "Program ran more than " + MAX_STATEMENTS + " steps; is there an endless loop?");
        }
        host.beforeStatement(blockId);
    }

    private void step(Stmt s) {
        switch (s) {
            case Program.MoveJoints m -> {
                var joints = new ArrayList<Double>();
                for (var e : m.joints()) {
                    joints.add(Math.toRadians(number(e, m.id())));
                }
                requireJointCount(m.id(), joints.size(), "This block");
                move(m.id(), new MotionCommand.JointMove(joints, m.motion(), velocity()));
            }
            case Program.MoveSavedPose m -> {
                var pose = host.savedPose(m.id(), m.poseId());
                if (m.byTool()) {
                    if (pose.tcp() == null) {
                        throw new ProgramException(m.id(), "Pose " + pose.name()
                                + " has no tool position (it was typed in, not saved on an arm); move to it by joints");
                    }
                    move(m.id(), new MotionCommand.PoseMove(pose.tcp().xyz(), pose.tcp().rpy(), m.motion(), velocity()));
                } else {
                    requireJointCount(m.id(), pose.joints().size(), "Pose " + pose.name());
                    move(m.id(), new MotionCommand.JointMove(pose.joints(), m.motion(), velocity()));
                }
            }
            case Program.MoveHome m ->
                    move(m.id(), new MotionCommand.JointMove(host.homePose(m.id()), m.motion(), velocity()));
            case Program.MovePose m -> move(m.id(), new MotionCommand.PoseMove(
                    List.of(mm(m.x(), m.id()), mm(m.y(), m.id()), mm(m.z(), m.id())),
                    List.of(deg(m.roll(), m.id()), deg(m.pitch(), m.id()), deg(m.yaw(), m.id())),
                    m.motion(), velocity()));
            case Program.MovePosition m -> move(m.id(), new MotionCommand.PoseMove(
                    List.of(mm(m.x(), m.id()), mm(m.y(), m.id()), mm(m.z(), m.id())),
                    host.tcp(m.id()).rpy(), m.motion(), velocity()));
            case Program.MoveRelative m -> move(m.id(), new MotionCommand.RelativeMove(
                    List.of(mm(m.dx(), m.id()), mm(m.dy(), m.id()), mm(m.dz(), m.id())),
                    List.of(0.0, 0.0, 0.0), m.motion(), velocity()));
            case Program.SetSpeed m -> {
                var percent = number(m.percent(), m.id());
                if (percent <= 0 || percent > 100) {
                    throw new ProgramException(m.id(), "Speed must be between 1 and 100 %, got " + format(percent));
                }
                speedPercent = percent;
            }
            case Program.Wait m -> {
                var seconds = number(m.seconds(), m.id());
                if (seconds < 0 || seconds > MAX_WAIT_SECONDS) {
                    throw new ProgramException(m.id(), "Wait must be 0-" + (int) MAX_WAIT_SECONDS + " s, got " + format(seconds));
                }
                host.sleep(m.id(), seconds);
            }
            case Program.SetTool m -> host.setTool(m.id(), m.closed());
            case Program.Log m -> host.log(m.id(), text(eval(m.message(), m.id())));
            case Program.SetVar m -> variables.put(m.name(), eval(m.value(), m.id()));
            case Program.ChangeVar m ->
                    variables.put(m.name(), number(variables.getOrDefault(m.name(), 0.0), m.id()) + number(m.by(), m.id()));
            case Program.Repeat m -> {
                var times = number(m.times(), m.id());
                if (times < 0 || times > MAX_REPEAT) {
                    throw new ProgramException(m.id(), "Repeat count must be 0-" + (int) MAX_REPEAT + ", got " + format(times));
                }
                for (long i = 0; i < Math.round(times); i++) {
                    tick(m.id());
                    execute(m.body());
                }
            }
            case Program.ForRange m -> {
                double from = number(m.from(), m.id()), to = number(m.to(), m.id()), by = Math.abs(number(m.by(), m.id()));
                if (by == 0) {
                    throw new ProgramException(m.id(), "Step of the count loop cannot be 0");
                }
                if (Math.abs(to - from) / by > MAX_REPEAT) {
                    throw new ProgramException(m.id(), "Count loop would run more than " + (int) MAX_REPEAT + " times");
                }
                if (from <= to) {
                    for (double v = from; v <= to + 1e-9; v += by) {
                        tick(m.id());
                        variables.put(m.name(), v);
                        execute(m.body());
                    }
                } else {
                    for (double v = from; v >= to - 1e-9; v -= by) {
                        tick(m.id());
                        variables.put(m.name(), v);
                        execute(m.body());
                    }
                }
            }
            case Program.If m -> execute(truthy(eval(m.condition(), m.id())) ? m.then() : m.otherwise());
        }
    }

    private void move(String id, MotionCommand command) {
        if (++motions > MAX_MOTIONS) {
            throw new ProgramException(id, "Program made more than " + MAX_MOTIONS + " moves");
        }
        host.move(id, command);
    }

    private double velocity() {
        return Math.max(0.01, Math.min(1.0, speedPercent / 100.0));
    }

    // ------------------------------------------------------------------ expressions

    Object eval(Expr e, String id) {
        return switch (e) {
            case Program.Num n -> n.value();
            case Program.Text t -> t.value();
            case Program.Bool b -> b.value();
            case Program.Var v -> variables.getOrDefault(v.name(), 0.0);
            case Program.Arith a -> arith(a, id);
            case Program.Compare c -> compare(c, id);
            case Program.Logic l -> l.op().equals("and")
                    ? truthy(eval(l.a(), id)) && truthy(eval(l.b(), id))
                    : truthy(eval(l.a(), id)) || truthy(eval(l.b(), id));
            case Program.Not n -> !truthy(eval(n.a(), id));
            case Program.Fn f -> function(f, id);
            case Program.Tcp t -> {
                var tcp = host.tcp(id);
                int axis = switch (t.axis()) {
                    case "x" -> 0;
                    case "y" -> 1;
                    default -> 2;
                };
                yield tcp.xyz().get(axis) * 1000.0;
            }
            case Program.Join j -> {
                var sb = new StringBuilder();
                for (var part : j.parts()) {
                    sb.append(text(eval(part, id)));
                }
                yield sb.toString();
            }
        };
    }

    private double arith(Program.Arith a, String id) {
        double x = number(a.a(), id), y = number(a.b(), id);
        var result = switch (a.op()) {
            case "+" -> x + y;
            case "-" -> x - y;
            case "*" -> x * y;
            case "/" -> {
                if (y == 0) {
                    throw new ProgramException(id, "Division by zero");
                }
                yield x / y;
            }
            case "%" -> {
                if (y == 0) {
                    throw new ProgramException(id, "Remainder by zero");
                }
                yield x % y;
            }
            default -> Math.pow(x, y);
        };
        if (!Double.isFinite(result)) {
            throw new ProgramException(id, "Calculation result is not a finite number");
        }
        return result;
    }

    private boolean compare(Program.Compare c, String id) {
        var a = eval(c.a(), id);
        var b = eval(c.b(), id);
        if (a instanceof Double x && b instanceof Double y) {
            return switch (c.op()) {
                case "==" -> Math.abs(x - y) < 1e-9;
                case "!=" -> Math.abs(x - y) >= 1e-9;
                case "<" -> x < y;
                case "<=" -> x <= y;
                case ">" -> x > y;
                default -> x >= y;
            };
        }
        return switch (c.op()) {
            case "==" -> text(a).equals(text(b));
            case "!=" -> !text(a).equals(text(b));
            default -> throw new ProgramException(id, "Only numbers can be compared with " + c.op());
        };
    }

    private double function(Program.Fn f, String id) {
        var x = number(f.a(), id);
        return switch (f.name()) {
            case "round" -> Math.round(x);
            case "floor" -> Math.floor(x);
            case "ceil" -> Math.ceil(x);
            case "abs" -> Math.abs(x);
            case "sqrt" -> {
                if (x < 0) {
                    throw new ProgramException(id, "Square root of a negative number");
                }
                yield Math.sqrt(x);
            }
            case "sin" -> Math.sin(Math.toRadians(x));
            default -> Math.cos(Math.toRadians(x));
        };
    }

    private double number(Expr e, String id) {
        return number(eval(e, id), id);
    }

    private static double number(Object value, String id) {
        double result;
        if (value instanceof Double d) {
            result = d;
        } else if (value instanceof Boolean b) {
            result = b ? 1 : 0;
        } else {
            try {
                result = Double.parseDouble(String.valueOf(value).trim());
            } catch (NumberFormatException ex) {
                throw new ProgramException(id, "Expected a number, got \"" + value + "\"");
            }
        }
        // NaN fails every range check silently (NaN < 0 and NaN > 100 are both false),
        // and text such as "Infinity" or "1e999" parses to an infinite value.
        if (!Double.isFinite(result)) {
            throw new ProgramException(id, "Expected a finite number, got \"" + value + "\"");
        }
        return result;
    }

    private double mm(Expr e, String id) {
        return number(e, id) / 1000.0;
    }

    private double deg(Expr e, String id) {
        return Math.toRadians(number(e, id));
    }

    private static boolean truthy(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Double d) {
            return d != 0;
        }
        return !String.valueOf(value).isEmpty();
    }

    static String text(Object value) {
        return value instanceof Double d ? format(d) : String.valueOf(value);
    }

    static String format(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15) {
            return String.valueOf((long) d);
        }
        return String.valueOf(Math.round(d * 1000.0) / 1000.0);
    }
}
