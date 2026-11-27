package com.yang.armops.missions;

import com.yang.armops.gateway.JointTarget;
import com.yang.armops.gateway.RobotEndpoint;

import java.util.List;

/** What the executor needs, loaded once in a transaction and then used without JPA. */
public record RunPlan(Long runId, RobotEndpoint robot, List<JointTarget> targets) {
}
