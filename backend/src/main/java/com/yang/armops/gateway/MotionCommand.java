package com.yang.armops.gateway;

import java.util.List;

/**
 * One motion for the arm. Units on the wire: metres and radians.
 * {@code velocity} is the scaling factor of the arm's maximum speed, 0 < v <= 1.
 */
public sealed interface MotionCommand {
    MotionType motion();

    double velocity();

    /** Move to joint angles (rad). */
    record JointMove(List<Double> joints, MotionType motion, double velocity) implements MotionCommand {
        public JointMove {
            joints = List.copyOf(joints);
        }
    }

    /** Move the tool centre point to a pose in the robot's base frame. */
    record PoseMove(List<Double> xyz, List<Double> rpy, MotionType motion, double velocity) implements MotionCommand {
        public PoseMove {
            xyz = List.copyOf(xyz);
            rpy = List.copyOf(rpy);
        }
    }

    /** Move the tool by an offset from where it is now (base-frame axes). */
    record RelativeMove(List<Double> xyz, List<Double> rpy, MotionType motion, double velocity) implements MotionCommand {
        public RelativeMove {
            xyz = List.copyOf(xyz);
            rpy = List.copyOf(rpy);
        }
    }

    static MotionCommand of(JointTarget target) {
        return new JointMove(target.joints(), MotionType.PTP, target.speed() == Speed.HIGH ? 0.3 : 0.1);
    }
}
