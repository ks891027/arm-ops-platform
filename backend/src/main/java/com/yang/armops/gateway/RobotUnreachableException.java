package com.yang.armops.gateway;

/** Network error, timeout or 5xx: we do not know what the robot did. */
public class RobotUnreachableException extends RuntimeException {
    public RobotUnreachableException(String message, Throwable cause) {
        super(message, cause);
    }
}
