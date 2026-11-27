package com.yang.armops.gateway;

/** The robot answered and said no (busy, target in collision, preview expired...). */
public class RobotCommandRejectedException extends RuntimeException {
    public RobotCommandRejectedException(String message) {
        super(message);
    }
}
