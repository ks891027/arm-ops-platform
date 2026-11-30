"""ROS 2 launch file for one simulated arm, built only from generator.py output.

    ros2 launch sim_runtime/launch_stack.py config_dir:=/models/current/config

No ROS package is needed for the robot: every parameter is passed inline,
which is what lets the runtime load an arbitrary uploaded URDF.
"""

import json
from pathlib import Path

from launch import LaunchDescription
from launch.actions import DeclareLaunchArgument, OpaqueFunction
from launch.substitutions import LaunchConfiguration
from launch_ros.actions import Node


def _load(path: Path):
    return json.loads(path.read_text())   # generator writes YAML files as JSON


def _nodes(context):
    config = Path(LaunchConfiguration("config_dir").perform(context))
    meta = _load(config / "meta.json")
    robot_description = {"robot_description": (config / "sim.urdf").read_text()}
    robot_description_semantic = {"robot_description_semantic": (config / "sim.srdf").read_text()}
    kinematics = {"robot_description_kinematics": _load(config / "kinematics.yaml")}
    planning = {"robot_description_planning": _load(config / "joint_limits.yaml")}

    pipelines = {
        "planning_pipelines": ["pilz_industrial_motion_planner", "ompl"],
        "default_planning_pipeline": "pilz_industrial_motion_planner",
        "pilz_industrial_motion_planner": {
            "planning_plugin": "pilz_industrial_motion_planner/CommandPlanner",
            "request_adapters": (
                "default_planner_request_adapters/FixWorkspaceBounds "
                "default_planner_request_adapters/FixStartStateBounds "
                "default_planner_request_adapters/FixStartStateCollision "
                "default_planner_request_adapters/FixStartStatePathConstraints"
            ),
            "default_planner_config": "PTP",
        },
        "ompl": {
            "planning_plugin": "ompl_interface/OMPLPlanner",
            "request_adapters": (
                "default_planner_request_adapters/AddTimeOptimalParameterization "
                "default_planner_request_adapters/FixWorkspaceBounds "
                "default_planner_request_adapters/FixStartStateBounds "
                "default_planner_request_adapters/FixStartStateCollision "
                "default_planner_request_adapters/FixStartStatePathConstraints"
            ),
            "start_state_max_bounds_error": 0.1,
            **_load(config / "ompl_planning.yaml"),
        },
    }

    move_group = Node(
        package="moveit_ros_move_group",
        executable="move_group",
        output="screen",
        parameters=[
            robot_description,
            robot_description_semantic,
            kinematics,
            planning,
            pipelines,
            _load(config / "moveit_controllers.yaml"),
            {
                "capabilities": "pilz_industrial_motion_planner/MoveGroupSequenceAction "
                                "pilz_industrial_motion_planner/MoveGroupSequenceService",
                "moveit_manage_controllers": False,
                "trajectory_execution.allowed_execution_duration_scaling": 1.5,
                "trajectory_execution.allowed_goal_duration_margin": 1.0,
                "trajectory_execution.allowed_start_tolerance": 0.02,
                "publish_planning_scene": True,
                "publish_geometry_updates": True,
                "publish_state_updates": True,
                "publish_transforms_updates": True,
            },
        ],
    )

    return [
        Node(package="robot_state_publisher", executable="robot_state_publisher",
             output="log", parameters=[robot_description]),
        Node(package="controller_manager", executable="ros2_control_node", output="log",
             parameters=[robot_description, str(config / "ros2_controllers.yaml")]),
        Node(package="controller_manager", executable="spawner", output="log",
             arguments=["joint_state_broadcaster", "--controller-manager", "/controller_manager"]),
        Node(package="controller_manager", executable="spawner", output="log",
             arguments=[meta["controller"], "--controller-manager", "/controller_manager"]),
        move_group,
    ]


def generate_launch_description():
    return LaunchDescription([
        DeclareLaunchArgument("config_dir", description="directory written by generator.py"),
        OpaqueFunction(function=_nodes),
    ])
