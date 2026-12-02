"""Minimal stand-ins for the ROS 2 modules bridge.py and runtime.py import, so their
pure-Python logic can be tested without a ROS install. Real modules win when present."""

import sys
import types


def _module(name: str, **attrs) -> None:
    module = types.ModuleType(name)
    module.__dict__.update(attrs)
    sys.modules.setdefault(name, module)


class _Anything:
    def __init__(self, *args, **kwargs):
        self.__dict__.update(kwargs)


class _Message(_Anything):
    Goal = _Anything


class _ErrorCodes:
    SUCCESS = 1
    FAILURE = 99999
    PLANNING_FAILED = -1


def install() -> None:
    try:
        import rclpy  # noqa: F401
        return
    except ImportError:
        pass
    _module("rclpy", create_node=lambda name: _Anything(), init=lambda *a, **k: None)
    _module("rclpy.action", ActionClient=_Anything)
    _module("rclpy.executors", SingleThreadedExecutor=_Anything, MultiThreadedExecutor=_Anything)
    _module("rclpy.node", Node=_Anything)
    _module("action_msgs")
    _module("action_msgs.msg", GoalStatus=types.SimpleNamespace(STATUS_SUCCEEDED=4))
    _module("builtin_interfaces")
    _module("builtin_interfaces.msg", Duration=_Anything)
    _module("geometry_msgs")
    _module("geometry_msgs.msg", PoseStamped=_Anything)
    _module("moveit_msgs")
    _module("moveit_msgs.action", ExecuteTrajectory=_Message)
    _module("moveit_msgs.msg", Constraints=_Anything, JointConstraint=_Anything, MoveItErrorCodes=_ErrorCodes)
    _module("moveit_msgs.srv", GetMotionPlan=_Message, GetPositionIK=_Message, GetStateValidity=_Message)
    _module("sensor_msgs")
    _module("sensor_msgs.msg", JointState=_Anything)
    _module("std_msgs")
    _module("std_msgs.msg", String=_Anything)
    _module("tf2_ros", Buffer=_Anything, TransformListener=_Anything)
