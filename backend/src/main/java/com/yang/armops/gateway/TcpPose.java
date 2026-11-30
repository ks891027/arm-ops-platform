package com.yang.armops.gateway;

import java.util.List;

/** Tool centre point in the robot base frame: metres and radians (roll, pitch, yaw). */
public record TcpPose(List<Double> xyz, List<Double> rpy) {
}
