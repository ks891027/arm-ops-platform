package com.yang.armops.gateway;

/** How the arm travels to the goal. */
public enum MotionType {
    /** Point-to-point: straight line in joint space (Pilz PTP). Fast, path not obvious in Cartesian space. */
    PTP,
    /** Straight line of the tool in Cartesian space (Pilz LIN). */
    LIN,
    /** Collision-free path found by a sampling planner (OMPL); goes around obstacles. */
    FREE
}
