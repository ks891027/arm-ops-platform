package com.yang.armops.missions;

import com.yang.armops.gateway.RobotEndpoint;
import com.yang.armops.programs.Program;

import java.util.List;
import java.util.Map;

/**
 * What the executor needs, loaded once in a transaction and then used without JPA.
 *
 * @param poses joint angles (rad) of every saved pose the program refers to
 * @param home  home pose (rad); null when the robot has none (not simulated)
 */
public record RunPlan(Long runId, RobotEndpoint robot, Program program, Map<Long, List<Double>> poses,
                      List<Double> home) {
}
