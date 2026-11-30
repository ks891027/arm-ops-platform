package com.yang.armops.programs;

import com.yang.armops.gateway.MotionCommand;
import com.yang.armops.gateway.TcpPose;

import java.util.List;

/**
 * Everything a program can do to the outside world. MissionExecutor
 * implements it with the robot gateway; tests implement it with a fake.
 * Methods that wait (move, sleep) must honour cancellation by throwing.
 */
public interface ProgramHost {
    /** Called before every statement: the place to check for cancellation. */
    void beforeStatement(String blockId);

    /** Moves and waits until the arm arrived. */
    void move(String blockId, MotionCommand command);

    /** Joint angles (rad) of a saved pose. */
    List<Double> savedPose(String blockId, long poseId);

    /** Home pose (rad) of the robot. */
    List<Double> homePose(String blockId);

    TcpPose tcp(String blockId);

    void setTool(String blockId, boolean closed);

    void sleep(String blockId, double seconds);

    void log(String blockId, String message);
}
