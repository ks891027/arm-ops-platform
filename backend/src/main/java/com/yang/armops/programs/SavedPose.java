package com.yang.armops.programs;

import com.yang.armops.gateway.TcpPose;

import java.util.List;

/** A saved pose as a program sees it: joint angles (rad) and, if known, the tool pose (world frame). */
public record SavedPose(String name, List<Double> joints, TcpPose tcp) {
}
