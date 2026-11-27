package com.yang.armops.gateway;

/**
 * Port to one robot arm. The rest of the backend (missions, telemetry) only
 * knows this interface, the same way the store only knows PaymentGateway.
 *
 * <p>Implementations: {@link WebConsoleRobotGateway} (HTTP to the arm's
 * web_console node, or to the mock robot). A rosbridge or gRPC implementation
 * could be added without touching the callers.
 */
public interface RobotGateway {
    /** @throws RobotUnreachableException when the robot cannot be read */
    RobotSnapshot fetchState(RobotEndpoint robot);

    /**
     * Plans and starts a joint-space move. Returns as soon as the robot accepted
     * the command; poll {@link #fetchState} to follow the motion.
     *
     * @throws RobotCommandRejectedException when the robot refuses (busy, collision...)
     * @throws RobotUnreachableException     when the robot cannot be reached
     */
    void startMove(RobotEndpoint robot, JointTarget target);

    /** Stops the current motion without latching an emergency stop. */
    void cancel(RobotEndpoint robot);
}
