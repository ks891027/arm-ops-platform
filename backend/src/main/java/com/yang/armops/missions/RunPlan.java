package com.yang.armops.missions;

import com.yang.armops.gateway.RobotEndpoint;
import com.yang.armops.programs.Program;
import com.yang.armops.programs.SavedPose;

import java.util.List;
import java.util.Map;

/**
 * What the executor needs, loaded once in a transaction and then used without JPA.
 *
 * @param poses every saved pose the program refers to
 * @param home  home pose (rad), one value per arm joint; null for a robot without a model
 */
public record RunPlan(Long runId, RobotEndpoint robot, Program program, Map<Long, SavedPose> poses,
                      List<Double> home) {
}
