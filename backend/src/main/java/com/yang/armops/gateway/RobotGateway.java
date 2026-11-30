package com.yang.armops.gateway;

/**
 * Port to one robot arm. The rest of the backend (missions, telemetry) only
 * knows this interface, the same way the store only knows PaymentGateway.
 *
 * <p>Implementation: {@link SimRuntimeGateway}, HTTP to a simulation runtime.
 * Tests use an in-memory fake; another arm backend (a real controller, a
 * different simulator) would be one more implementation.
 */
public interface RobotGateway {
    /** @throws RobotUnreachableException when the robot cannot be read */
    RobotSnapshot fetchState(RobotEndpoint robot);

    /**
     * Plans and starts a motion. Returns as soon as the robot accepted it;
     * poll {@link #fetchState} to follow it.
     *
     * @throws RobotCommandRejectedException when the robot refuses (busy, unreachable pose, collision...)
     * @throws RobotUnreachableException     when the robot cannot be reached
     */
    MoveHandle startMove(RobotEndpoint robot, MotionCommand command);

    /** Legacy joint-target missions. */
    default void startMove(RobotEndpoint robot, JointTarget target) {
        startMove(robot, MotionCommand.of(target));
    }

    /** Stops the current motion without latching an emergency stop. */
    void cancel(RobotEndpoint robot);

    /** Sets a digital output, e.g. the simulated tool ("tool", 1 = closed). */
    void setIo(RobotEndpoint robot, String pin, int state);

    /** Replaces the simulated robot with the model (and scene) in this bundle. */
    void loadModel(RobotEndpoint robot, byte[] bundleZip);

    /** Loading status, warnings and frames of the current model. */
    com.fasterxml.jackson.databind.JsonNode modelStatus(RobotEndpoint robot);

    /** Open-source sample arms a runtime can package. */
    com.fasterxml.jackson.databind.JsonNode samples(RobotEndpoint runtime);

    /** One sample arm as an upload-ready zip (URDF + meshes + robot.yaml). */
    byte[] sample(RobotEndpoint runtime, String sampleId);
}
