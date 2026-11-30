package com.yang.armops.programs;

import com.yang.armops.gateway.MotionType;

import java.util.List;

/**
 * A block program, compiled by the front end from the Blockly workspace.
 * Every statement keeps the id of the block it came from, so the editor can
 * highlight the running block and show errors on the right block.
 *
 * <p>User-facing units: millimetres, degrees, seconds, percent.
 */
public record Program(List<Stmt> body) {

    // ------------------------------------------------------------------ statements

    public sealed interface Stmt {
        String id();
    }

    /** Joint angles in degrees. */
    public record MoveJoints(String id, List<Expr> joints, MotionType motion) implements Stmt {
    }

    /**
     * A saved pose. By joints: the same joint angles (arm must have as many joints).
     * By tool: the tool goes where it was when the pose was saved, any arm can do that.
     */
    public record MoveSavedPose(String id, long poseId, boolean byTool, MotionType motion) implements Stmt {
    }

    /** Tool centre point: x y z in mm, roll pitch yaw in degrees, in the world (scene) frame. */
    public record MovePose(String id, Expr x, Expr y, Expr z, Expr roll, Expr pitch, Expr yaw,
                           MotionType motion) implements Stmt {
    }

    /** Tool centre point to x y z (mm), keeping the tool's current orientation: no RPY convention to know. */
    public record MovePosition(String id, Expr x, Expr y, Expr z, MotionType motion) implements Stmt {
    }

    /** Offset of the tool from where it is now, mm along the base axes. */
    public record MoveRelative(String id, Expr dx, Expr dy, Expr dz, MotionType motion) implements Stmt {
    }

    public record MoveHome(String id, MotionType motion) implements Stmt {
    }

    public record SetSpeed(String id, Expr percent) implements Stmt {
    }

    public record Wait(String id, Expr seconds) implements Stmt {
    }

    public record SetTool(String id, boolean closed) implements Stmt {
    }

    public record Log(String id, Expr message) implements Stmt {
    }

    public record SetVar(String id, String name, Expr value) implements Stmt {
    }

    public record ChangeVar(String id, String name, Expr by) implements Stmt {
    }

    public record Repeat(String id, Expr times, List<Stmt> body) implements Stmt {
    }

    public record ForRange(String id, String name, Expr from, Expr to, Expr by, List<Stmt> body) implements Stmt {
    }

    public record If(String id, Expr condition, List<Stmt> then, List<Stmt> otherwise) implements Stmt {
    }

    // ------------------------------------------------------------------ expressions

    public sealed interface Expr {
    }

    public record Num(double value) implements Expr {
    }

    public record Text(String value) implements Expr {
    }

    public record Bool(boolean value) implements Expr {
    }

    public record Var(String name) implements Expr {
    }

    /** + - * / % ^ */
    public record Arith(String op, Expr a, Expr b) implements Expr {
    }

    /** == != < <= > >= */
    public record Compare(String op, Expr a, Expr b) implements Expr {
    }

    /** and / or */
    public record Logic(String op, Expr a, Expr b) implements Expr {
    }

    public record Not(Expr a) implements Expr {
    }

    /** round, floor, ceil, abs, sqrt, sin, cos (degrees) */
    public record Fn(String name, Expr a) implements Expr {
    }

    /** Current TCP coordinate: x, y, z in mm. */
    public record Tcp(String axis) implements Expr {
    }

    public record Join(List<Expr> parts) implements Expr {
    }
}
