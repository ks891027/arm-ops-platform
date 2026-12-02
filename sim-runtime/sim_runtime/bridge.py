"""HTTP <-> ROS 2 bridge of the simulation runtime.

The JSON API the Arm Ops backend drives a simulated arm with. Its core
(state / plan / execute / arm_control) follows the common "plan a preview,
then execute exactly that trajectory" pattern of robot web consoles:

    GET  /api/state         joints, arm_status, tcp pose, current motion, model status, io
    POST /api/plan          {"type": "joint"|"pose"|"relative", "motion": "PTP"|"LIN"|"FREE", ...}
    POST /api/execute       {"preview_id": ...} -> {"motion_id": n}
    POST /api/arm_control   {"state": "cancel"|"stop"} | {"action": "clear"}
    POST /api/io            {"pin": "tool", "state": 0|1}
    POST /api/model         body = model bundle zip -> loads a new robot (202)
    GET  /api/model         load status, warnings, frames
    GET  /api/samples       open-source sample arms (samples.py)

Planning uses MoveIt's /plan_kinematic_path (Pilz PTP/LIN or OMPL), execution
/execute_trajectory, both on the mock-hardware stack started by runtime.py.
"""

from __future__ import annotations

import json
import threading
import time
import uuid
from http import HTTPStatus

import rclpy
from action_msgs.msg import GoalStatus
from builtin_interfaces.msg import Duration
from geometry_msgs.msg import PoseStamped
from moveit_msgs.action import ExecuteTrajectory
from moveit_msgs.msg import Constraints, JointConstraint, MoveItErrorCodes
from moveit_msgs.srv import GetMotionPlan, GetPositionIK, GetStateValidity
from rclpy.action import ActionClient
from rclpy.executors import SingleThreadedExecutor
from rclpy.node import Node
from sensor_msgs.msg import JointState
from std_msgs.msg import String
from tf2_ros import Buffer, TransformListener

from .errors import RequestError  # noqa: F401 - re-exported for runtime.py
from .geometry import quat_multiply, quat_to_rpy, rpy_to_quat

SPEEDS = {"low": 0.1, "high": 0.3}
PREVIEW_TIMEOUT = 60.0
START_TOLERANCE = 0.02  # rad: the arm must still be where the preview started
ERROR_NAMES = {v: k.lower() for k, v in vars(MoveItErrorCodes).items() if isinstance(v, int) and k.isupper()}


class SimBridge(Node):
    def __init__(self) -> None:
        super().__init__("armops_sim_bridge")
        self.lock = threading.Lock()
        self.meta: dict | None = None
        self.joints: dict[str, float] = {}
        self.joints_at = 0.0
        self.status = "unloaded:"
        self.preview: dict | None = None
        self.motion = {"id": 0, "status": "none", "detail": ""}
        self.goal_handle = None
        self.io = {"tool": 0}
        self.latched_stop = False

        self.create_subscription(JointState, "/joint_states", self._on_joint_states, 10)
        self.tf_buffer = Buffer()
        self.tf_listener = TransformListener(self.tf_buffer, self)
        self.plan_client = self.create_client(GetMotionPlan, "/plan_kinematic_path")
        self.validity_client = self.create_client(GetStateValidity, "/check_state_validity")
        self.ik_client = self.create_client(GetPositionIK, "/compute_ik")
        # The action client lives on its own node + single-threaded executor, and goals and
        # cancels are sent from that executor's thread. rclpy's ActionClient (Humble) is not
        # thread-safe: sending from another thread while the executor processes responses can
        # drop the goal response, and the motion then never reports finished.
        self.action_node = rclpy.create_node("armops_sim_bridge_actions")
        self.execute_client = ActionClient(self.action_node, ExecuteTrajectory, "/execute_trajectory")
        # "stop" on this topic makes move_group's TrajectoryExecutionManager halt the
        # controllers right away; cancelling the ExecuteTrajectory goal alone may not.
        self.execution_event = self.action_node.create_publisher(String, "/trajectory_execution_event", 10)
        self.action_executor = SingleThreadedExecutor()
        self.action_executor.add_node(self.action_node)
        threading.Thread(target=self.action_executor.spin, daemon=True, name="action-client").start()

    # ------------------------------------------------------------- lifecycle

    def set_model(self, meta: dict | None, status: str) -> None:
        with self.lock:
            self.meta = meta
            self.status = status
            self.preview = None
            self.goal_handle = None
            self.latched_stop = False
            self.joints = {}

    def set_status(self, status: str) -> None:
        with self.lock:
            self.status = status

    def wait_until_ready(self, timeout: float) -> None:
        deadline = time.monotonic() + timeout
        for client, name in ((self.plan_client, "planning"), (self.validity_client, "collision checking"),
                             (self.ik_client, "inverse kinematics")):
            if not client.wait_for_service(timeout_sec=max(0.1, deadline - time.monotonic())):
                raise TimeoutError(f"MoveIt {name} service did not come up")
        if not self.execute_client.wait_for_server(timeout_sec=max(0.1, deadline - time.monotonic())):
            raise TimeoutError("MoveIt execute_trajectory action did not come up")
        while time.monotonic() < deadline:
            with self.lock:
                have = self.meta and all(j in self.joints for j in self.meta["armJoints"])
            if have:
                return
            time.sleep(0.1)
        raise TimeoutError("no /joint_states for the arm joints (controllers not running?)")

    # ------------------------------------------------------------- state

    def _on_joint_states(self, msg: JointState) -> None:
        with self.lock:
            for name, position in zip(msg.name, msg.position):
                self.joints[name] = position
            self.joints_at = time.monotonic()

    def state(self) -> dict:
        with self.lock:
            meta = self.meta
            names = meta["armJoints"] if meta else []
            positions = [self.joints[n] for n in names] if names and all(n in self.joints for n in names) else None
            age = round(time.monotonic() - self.joints_at, 2) if self.joints_at else None
            body = {
                "joints": {"names": names, "positions": positions, "age": age},
                "arm_status": {"value": self.status},
                "motion": dict(self.motion),
                "io": {"pins": dict(self.io)},
            }
        body["tcp"] = self.tcp_pose() if positions else None
        return body

    def tcp_pose(self) -> dict | None:
        meta = self.meta
        if not meta:
            return None
        try:
            t = self.tf_buffer.lookup_transform(frame_of(meta), meta["tcpLink"], rclpy.time.Time())
        except Exception:  # noqa: BLE001 - TF not ready yet
            return None
        p, q = t.transform.translation, t.transform.rotation
        return {"xyz": [round(p.x, 5), round(p.y, 5), round(p.z, 5)],
                "rpy": [round(v, 5) for v in quat_to_rpy((q.x, q.y, q.z, q.w))]}

    # ------------------------------------------------------------- planning

    def plan(self, body: dict) -> dict:
        meta = self._require_model()
        with self.lock:
            if self.latched_stop:
                raise RequestError(HTTPStatus.CONFLICT, "Emergency stop is latched, send {\"action\": \"clear\"} first")
            if self.status.startswith(("executing", "loading")):
                raise RequestError(HTTPStatus.CONFLICT, f"Arm is busy ({self.status})")
            start = [self.joints.get(n) for n in meta["armJoints"]]
        if None in start:
            raise RequestError(HTTPStatus.CONFLICT, "No joint states yet")

        kind = body.get("type", "joint")
        motion = str(body.get("motion", "PTP")).upper()
        if motion not in ("PTP", "LIN", "FREE"):
            raise RequestError(HTTPStatus.BAD_REQUEST, "motion must be PTP, LIN or FREE")
        scaling = speed_scaling(body)

        request = GetMotionPlan.Request()
        mp = request.motion_plan_request
        mp.group_name = meta["group"]
        mp.num_planning_attempts = 1
        mp.allowed_planning_time = 5.0
        mp.max_velocity_scaling_factor = scaling
        mp.max_acceleration_scaling_factor = scaling
        mp.start_state.is_diff = True
        if motion == "FREE":
            mp.pipeline_id, mp.planner_id = "ompl", "RRTConnectkConfigDefault"
        else:
            mp.pipeline_id, mp.planner_id = "pilz_industrial_motion_planner", motion

        if kind == "joint":
            joints = body.get("joints")
            if not isinstance(joints, list) or len(joints) != len(meta["armJoints"]):
                raise RequestError(HTTPStatus.BAD_REQUEST, f"joints must have {len(meta['armJoints'])} values (rad)")
            joints = [float(v) for v in joints]
            target = {"joints": joints}
        elif kind in ("pose", "relative"):
            xyz, rpy = self._target_pose(kind, body)
            # Solve IK ourselves (seeded with the current pose, collision-aware, generous
            # timeout) and hand Pilz a joint goal: Pilz LIN only tries one IK from the start
            # state, which KDL often misses. LIN stays a straight line in Cartesian space,
            # because Pilz derives the goal pose from the joint goal by FK.
            joints = self._solve_ik(meta, xyz, rpy)
            target = {"xyz": xyz, "rpy": rpy, "joints": joints}
        else:
            raise RequestError(HTTPStatus.BAD_REQUEST, "type must be joint, pose or relative")
        mp.goal_constraints = [Constraints(joint_constraints=[
            JointConstraint(joint_name=n, position=v, tolerance_above=1e-3, tolerance_below=1e-3, weight=1.0)
            for n, v in zip(meta["armJoints"], joints)])]

        response = self._call(self.plan_client, request, timeout=15.0)
        code = response.motion_plan_response.error_code.val
        if code != MoveItErrorCodes.SUCCESS:
            message = plan_error_message(code, motion, kind)
            try:
                contacts = self.self_collisions(start)
            except RequestError:
                contacts = []
            if contacts:
                message = f"The arm is in collision where it stands now ({', '.join(contacts)}); move it free first"
            raise RequestError(HTTPStatus.UNPROCESSABLE_ENTITY, message)
        trajectory = response.motion_plan_response.trajectory
        points = trajectory.joint_trajectory.points
        duration = points[-1].time_from_start.sec + points[-1].time_from_start.nanosec * 1e-9 if points else 0.0
        preview = {"id": uuid.uuid4().hex, "trajectory": trajectory, "start": start,
                   "at": time.monotonic(), "motion": motion.lower(), "target": target}
        with self.lock:
            self.preview = preview
        step = max(1, len(points) // 50)
        return {"ok": True, "preview_id": preview["id"], "duration": round(duration, 3), "target": target,
                "points": [list(p.positions) for p in points[::step]], "valid_for": PREVIEW_TIMEOUT}

    def _target_pose(self, kind: str, body: dict) -> tuple[list[float], list[float]]:
        try:
            if kind == "pose":
                xyz = [float(v) for v in body["pose"]["xyz"]]
                rpy = [float(v) for v in body["pose"]["rpy"]]
            else:
                current = self.tcp_pose()
                if current is None:
                    raise RequestError(HTTPStatus.CONFLICT, "Current TCP pose is not available yet")
                offset = body.get("offset") or {}
                dxyz = [float(v) for v in offset.get("xyz", [0, 0, 0])]
                drpy = [float(v) for v in offset.get("rpy", [0, 0, 0])]
                xyz = [c + d for c, d in zip(current["xyz"], dxyz)]
                # rotation offset applied in the world frame: q = dq * q_current
                q = quat_multiply(rpy_to_quat(drpy), rpy_to_quat(current["rpy"]))
                rpy = list(quat_to_rpy(q))
        except (KeyError, TypeError, ValueError) as exc:
            raise RequestError(HTTPStatus.BAD_REQUEST, f"bad pose: {exc}") from exc
        if len(xyz) != 3 or len(rpy) != 3:
            raise RequestError(HTTPStatus.BAD_REQUEST, "pose needs xyz[3] (m) and rpy[3] (rad)")
        return xyz, rpy

    def _solve_ik(self, meta: dict, xyz, rpy) -> list[float]:
        request = GetPositionIK.Request()
        ik = request.ik_request
        ik.group_name = meta["group"]
        ik.ik_link_name = meta["tcpLink"]
        ik.avoid_collisions = True
        ik.robot_state.is_diff = True          # seed = current state -> nearest solution, no flips
        ik.timeout = Duration(sec=0, nanosec=500_000_000)
        target = PoseStamped()
        target.header.frame_id = frame_of(meta)
        target.pose.position.x, target.pose.position.y, target.pose.position.z = xyz
        q = rpy_to_quat(rpy)
        target.pose.orientation.x, target.pose.orientation.y, target.pose.orientation.z, target.pose.orientation.w = q
        ik.pose_stamped = target
        response = self._call(self.ik_client, request, timeout=5.0)
        if response.error_code.val != MoveItErrorCodes.SUCCESS:
            raise RequestError(HTTPStatus.UNPROCESSABLE_ENTITY,
                               "Target pose is out of reach or in collision (no collision-free IK solution)")
        solution = dict(zip(response.solution.joint_state.name, response.solution.joint_state.position))
        return [float(solution[n]) for n in meta["armJoints"]]

    # ------------------------------------------------------------- execution

    def execute(self, body: dict) -> dict:
        preview_id = body.get("preview_id") if isinstance(body, dict) else None
        with self.lock:
            preview = self.preview
            if not preview or preview["id"] != preview_id:
                raise RequestError(HTTPStatus.CONFLICT, "Preview is no longer valid, plan again")
            if time.monotonic() - preview["at"] > PREVIEW_TIMEOUT:
                raise RequestError(HTTPStatus.CONFLICT, "Preview expired, plan again")
            if self.status.startswith(("executing", "loading")) or self.latched_stop:
                raise RequestError(HTTPStatus.CONFLICT, f"Arm is busy ({self.status})")
            current = [self.joints.get(n) for n in self.meta["armJoints"]]
            moved = max(abs(a - b) for a, b in zip(current, preview["start"]))
            if moved > START_TOLERANCE:
                raise RequestError(HTTPStatus.CONFLICT, "Arm moved since the preview, plan again")
            self.preview = None
            self.motion = {"id": self.motion["id"] + 1, "status": "executing", "detail": preview["motion"]}
            motion_id = self.motion["id"]
            self.status = f"executing:{preview['motion']}"

        goal = ExecuteTrajectory.Goal(trajectory=preview["trajectory"])

        def send():
            future = self.execute_client.send_goal_async(goal)
            future.add_done_callback(lambda f: self._on_goal_response(f, motion_id, preview["motion"]))

        self.action_executor.create_task(send)
        return {"ok": True, "motion_id": motion_id}

    def _on_goal_response(self, future, motion_id: int, motion: str) -> None:
        handle = future.result()
        if not handle.accepted:
            self._finish(motion_id, "failed", "goal_rejected")
            return
        with self.lock:
            live = self.motion["id"] == motion_id and self.motion["status"] == "executing"
            if live:
                self.goal_handle = handle
        if not live:
            # cancel or stop arrived before the goal was accepted: there was no handle to
            # cancel then, so cancel it now instead of letting the trajectory run
            handle.cancel_goal_async()
            self._stop_execution()
            return
        handle.get_result_async().add_done_callback(lambda f: self._on_result(f, motion_id, motion))

    def _stop_execution(self) -> None:
        self.execution_event.publish(String(data="stop"))

    def _on_result(self, future, motion_id: int, motion: str) -> None:
        wrapped = future.result()
        code = wrapped.result.error_code.val
        if wrapped.status == GoalStatus.STATUS_SUCCEEDED and code == MoveItErrorCodes.SUCCESS:
            self._finish(motion_id, "finish", motion)
        else:
            self._finish(motion_id, "failed", ERROR_NAMES.get(code, f"error_{code}"))

    def _finish(self, motion_id: int, state: str, detail: str) -> None:
        with self.lock:
            if self.motion["id"] != motion_id or self.motion["status"] != "executing":
                return  # superseded (e.g. already marked cancelled)
            self.motion = {"id": motion_id, "status": state, "detail": detail}
            self.status = f"{state}:{detail}"
            self.goal_handle = None

    def arm_control(self, body: dict) -> dict:
        if not isinstance(body, dict):
            raise RequestError(HTTPStatus.BAD_REQUEST, "body must be a JSON object")
        state = body.get("state", "start")
        with self.lock:
            handle = self.goal_handle
            if state in ("cancel", "stop"):
                if state == "stop":
                    self.latched_stop = True
                # a cancel must not release an emergency stop; only "clear" does
                reason = "emergency_stop" if self.latched_stop else "cancelled"
                if self.motion["status"] == "executing":
                    self.motion = {**self.motion, "status": "failed", "detail": reason}
                self.status = f"failed:{reason}"
                self.preview = None
                self.goal_handle = None
            elif body.get("action") == "clear":
                self.latched_stop = False
                self.status = "idle:"
                handle = None
            else:
                raise RequestError(HTTPStatus.BAD_REQUEST, "supported: state cancel|stop, action clear")
        if state in ("cancel", "stop"):
            if handle is not None:
                self.action_executor.create_task(handle.cancel_goal_async)
            self.action_executor.create_task(self._stop_execution)
        return {"ok": True}

    def set_io(self, body: dict) -> dict:
        pin, value = body.get("pin"), body.get("state")
        if not isinstance(pin, str) or value not in (0, 1):
            raise RequestError(HTTPStatus.BAD_REQUEST, "need {\"pin\": name, \"state\": 0|1}")
        with self.lock:
            self.io[pin] = value
        return {"ok": True}

    # ------------------------------------------------------------- diagnostics

    def self_collisions(self, positions: list[float]) -> list[str]:
        """Robot links in contact at the given arm pose (reported, never auto-disabled)."""
        with self.lock:
            meta = self.meta
        if meta is None:
            raise RequestError(HTTPStatus.CONFLICT, "No robot model")
        request = GetStateValidity.Request(group_name=meta["group"])
        request.robot_state.joint_state.name = meta["armJoints"]
        request.robot_state.joint_state.position = [float(v) for v in positions]
        # the first check loads every collision mesh: allow time for detailed arms
        response = self._call(self.validity_client, request, timeout=30.0)
        labels = meta.get("linkLabels") or {}
        named = lambda link: labels.get(link, link)  # noqa: E731
        return sorted({" <-> ".join(sorted((named(c.contact_body_1), named(c.contact_body_2))))
                       for c in response.contacts})

    # ------------------------------------------------------------- helpers

    def _require_model(self) -> dict:
        with self.lock:
            meta, status = self.meta, self.status
        if meta is None or status.startswith(("unloaded", "loading")):
            raise RequestError(HTTPStatus.CONFLICT, f"No robot model ready ({status})")
        return meta

    def _call(self, client, request, timeout: float):
        if not client.service_is_ready():
            raise RequestError(HTTPStatus.SERVICE_UNAVAILABLE, f"{client.srv_name} is not available")
        done = threading.Event()
        future = client.call_async(request)
        future.add_done_callback(lambda _: done.set())
        if not done.wait(timeout):
            raise RequestError(HTTPStatus.GATEWAY_TIMEOUT, f"{client.srv_name} timed out")
        return future.result()


# ------------------------------------------------------------------ pure helpers

def frame_of(meta: dict) -> str:
    """Poses are in the world (scene) frame; bundles without a world use the URDF root."""
    return meta.get("worldLink") or meta["rootLink"]


def speed_scaling(body: dict) -> float:
    if "velocity" in body:
        value = float(body["velocity"])
        if not 0.0 < value <= 1.0:
            raise RequestError(HTTPStatus.BAD_REQUEST, "velocity must be in (0, 1]")
        return value
    speed = body.get("speed", "low")
    if speed not in SPEEDS:
        raise RequestError(HTTPStatus.BAD_REQUEST, "speed must be low or high")
    return SPEEDS[speed]


def plan_error_message(code: int, motion: str, kind: str) -> str:
    name = ERROR_NAMES.get(code, str(code))
    if code == MoveItErrorCodes.NO_IK_SOLUTION:
        return "Target pose is out of reach (no IK solution)"
    if code in (MoveItErrorCodes.INVALID_MOTION_PLAN, MoveItErrorCodes.PLANNING_FAILED) and motion != "FREE":
        return (f"{motion} path is blocked or leaves the workspace ({name}); "
                "try FREE motion to plan around obstacles")
    if code == MoveItErrorCodes.GOAL_IN_COLLISION:
        return "Target is in collision"
    if code == MoveItErrorCodes.START_STATE_IN_COLLISION:
        return "Arm is currently in collision"
    return f"Planning failed: {name}"


def json_body(raw: bytes):
    try:
        return json.loads(raw or b"null")
    except json.JSONDecodeError as exc:
        raise RequestError(HTTPStatus.BAD_REQUEST, "invalid JSON") from exc
