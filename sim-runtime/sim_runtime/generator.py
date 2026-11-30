"""Generates a complete MoveIt 2 + ros2_control configuration from a URDF and
a handful of parameters, i.e. what MoveIt Setup Assistant would produce, but
without a GUI so it can run automatically on upload.

Output (written to one directory, read by launch_stack.py):

    sim.urdf               URDF + mock hardware + TCP link + world root + scene
    sim.srdf               planning group "arm", home state, disabled collisions
    kinematics.yaml        KDL for the arm group
    joint_limits.yaml      velocity/acceleration limits (+ Pilz cartesian limits)
    ros2_controllers.yaml  joint_state_broadcaster + JointTrajectoryController
    moveit_controllers.yaml
    ompl_planning.yaml
    meta.json              what the bridge needs (group, joints, frames)

Standard library only, so it is unit-tested without ROS.
"""

from __future__ import annotations

import json
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

from .urdf_model import (FLOOR_LINK, TCP_LINK, WORLD_LINK, UrdfError, UrdfModel, build_sim_urdf, clamp_to_limits,
                         scene_objects, scene_of)

GROUP = "arm"
CONTROLLER = "arm_controller"
DEFAULT_VELOCITY = 1.0        # rad/s (or m/s) when the URDF gives none
DEFAULT_ACCELERATION = 2.0    # rad/s^2; URDF has no acceleration limits, Pilz needs them


@dataclass
class GeneratedConfig:
    directory: Path
    arm_joints: list[str]
    all_joints: list[str]
    base_link: str
    warnings: list[str]


def generate(urdf_text: str, model_dir: Path, params: dict, out_dir: Path) -> GeneratedConfig:
    model = UrdfModel.parse(urdf_text)
    warnings: list[str] = []

    base = params.get("baseLink") or model.root_link()
    tip = params.get("tipLink") or model.guess_tip(base)
    params = {**params, "baseLink": base, "tipLink": tip}
    arm = model.arm_joints(base, tip)
    for joint in model.joints.values():
        if joint.mimic:
            warnings.append(f"mimic joint {joint.name!r} is ignored by the mock hardware")
    for joint in arm:
        if joint.type != "continuous" and (joint.lower is None or joint.upper is None):
            raise UrdfError(f"joint {joint.name!r} has no position limits")
        if not joint.velocity:
            warnings.append(f"joint {joint.name!r} has no velocity limit, using {DEFAULT_VELOCITY}")

    home = params.get("homePose")
    if home is not None and len(home) != len(arm):
        raise UrdfError(f"homePose has {len(home)} values but the arm has {len(arm)} joints")
    initial = {}
    for i, joint in enumerate(arm):
        wanted = float(home[i]) if home is not None else 0.0
        initial[joint.name] = clamp_to_limits(joint, wanted)
        if home is not None and initial[joint.name] != wanted:
            warnings.append(f"home value of {joint.name!r} is outside its limits and was clamped")

    sim_urdf = build_sim_urdf(urdf_text, model_dir, params, [j.name for j in arm], initial)
    sim_model = UrdfModel.parse(sim_urdf)

    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "sim.urdf").write_text(sim_urdf)
    (out_dir / "sim.srdf").write_text(_srdf(sim_model, base, arm, initial if home is not None else None, params))
    _write_yaml(out_dir / "kinematics.yaml", {
        GROUP: {
            "kinematics_solver": "kdl_kinematics_plugin/KDLKinematicsPlugin",
            "kinematics_solver_search_resolution": 0.005,
            "kinematics_solver_timeout": 0.1,
            "kinematics_solver_attempts": 3,
        }
    })
    _write_yaml(out_dir / "joint_limits.yaml", _joint_limits(arm, params))
    _write_yaml(out_dir / "ros2_controllers.yaml", _ros2_controllers(arm))
    _write_yaml(out_dir / "moveit_controllers.yaml", {
        "moveit_controller_manager": "moveit_simple_controller_manager/MoveItSimpleControllerManager",
        "moveit_simple_controller_manager": {
            "controller_names": [CONTROLLER],
            CONTROLLER: {
                "type": "FollowJointTrajectory",
                "action_ns": "follow_joint_trajectory",
                "default": True,
                "joints": [j.name for j in arm],
            },
        },
    })
    _write_yaml(out_dir / "ompl_planning.yaml", {
        "planner_configs": {"RRTConnectkConfigDefault": {"type": "geometric::RRTConnect", "range": 0.0}},
        GROUP: {"planner_configs": ["RRTConnectkConfigDefault"], "default_planner_config": "RRTConnectkConfigDefault"},
    })
    meta = {
        "group": GROUP,
        "controller": CONTROLLER,
        "baseLink": base,
        "rootLink": model.root_link(),
        "worldLink": WORLD_LINK,
        # link name -> what the user called it, to make collision reports readable
        "linkLabels": {FLOOR_LINK: "floor", **{i["link"]: i["label"] for i in scene_objects(scene_of(params), model_dir)
                                                if "label" in i}},
        "tipLink": tip,
        "tcpLink": TCP_LINK,
        "armJoints": [j.name for j in arm],
        "allJoints": [j.name for j in sim_model.movable_joints()],
        "homePose": [initial[j.name] for j in arm] if home is not None else None,
        "warnings": warnings,
    }
    (out_dir / "meta.json").write_text(json.dumps(meta, indent=2))
    return GeneratedConfig(out_dir, meta["armJoints"], meta["allJoints"], base, warnings)


def _srdf(model: UrdfModel, base: str, arm, home: dict | None, params: dict) -> str:
    robot = ET.Element("robot", name=model.name)
    group = ET.SubElement(robot, "group", name=GROUP)
    ET.SubElement(group, "chain", base_link=base, tip_link=TCP_LINK)
    if home is not None:
        state = ET.SubElement(robot, "group_state", name="home", group=GROUP)
        for joint in arm:
            ET.SubElement(state, "joint", name=joint.name, value=repr(home[joint.name]))
    pairs = model.disabled_collision_pairs()
    for a, b in params.get("allowedCollisions") or []:
        pairs.append((a, b, "User"))
    seen = set()
    for a, b, reason in pairs:
        key = tuple(sorted((a, b)))
        if key not in seen:
            seen.add(key)
            ET.SubElement(robot, "disable_collisions", link1=key[0], link2=key[1], reason=reason)
    ET.indent(robot)
    return '<?xml version="1.0"?>\n' + ET.tostring(robot, encoding="unicode") + "\n"


def _joint_limits(arm, params: dict) -> dict:
    acceleration = float(params.get("maxAcceleration") or DEFAULT_ACCELERATION)
    limits = {}
    for joint in arm:
        limits[joint.name] = {
            "has_velocity_limits": True,
            "max_velocity": float(joint.velocity or params.get("maxVelocity") or DEFAULT_VELOCITY),
            "has_acceleration_limits": True,
            "max_acceleration": acceleration,
            "has_deceleration_limits": True,
            "max_deceleration": -acceleration,
        }
    cartesian = params.get("cartesian") or {}
    return {
        "default_velocity_scaling_factor": 0.3,
        "default_acceleration_scaling_factor": 0.3,
        "joint_limits": limits,
        # Pilz LIN/CIRC need cartesian limits
        "cartesian_limits": {
            "max_trans_vel": float(cartesian.get("maxTransVel", 0.5)),
            "max_trans_acc": float(cartesian.get("maxTransAcc", 1.0)),
            "max_trans_dec": -float(cartesian.get("maxTransAcc", 1.0)),
            "max_rot_vel": float(cartesian.get("maxRotVel", 1.57)),
        },
    }


def _ros2_controllers(arm) -> dict:
    return {
        "controller_manager": {"ros__parameters": {
            "update_rate": 100,
            "joint_state_broadcaster": {"type": "joint_state_broadcaster/JointStateBroadcaster"},
            CONTROLLER: {"type": "joint_trajectory_controller/JointTrajectoryController"},
        }},
        CONTROLLER: {"ros__parameters": {
            "joints": [j.name for j in arm],
            "command_interfaces": ["position"],
            "state_interfaces": ["position", "velocity"],
        }},
    }


def _write_yaml(path: Path, data) -> None:
    """YAML is a superset of JSON, so JSON output needs no extra dependency."""
    path.write_text(json.dumps(data, indent=2))
