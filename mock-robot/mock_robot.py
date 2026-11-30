#!/usr/bin/env python3
"""A fake 6-axis arm that speaks the same HTTP API as arm_interface's web_console.

Lets the arm-ops backend (and its tests, CI and demos) run without a robot,
ROS 2 or MoveIt. Only the part of the API the backend uses is implemented:

    GET  /api/state         {"joints": {"names", "positions", "age"},
                             "arm_status": {"value": "state:detail", "age"}}
    POST /api/plan          {"joints": [6 rad], "speed": "low"|"high"}
                            -> {"ok": true, "preview_id": "...", "duration": s}
    POST /api/execute       {"preview_id": "..."}
    POST /api/arm_control   {"state": "cancel"|"stop"} or {"action": "clear"}

Status strings follow ARM_STATUS_LIST.md: idle:, executing:joint_target,
finish:joint_target, failed:cancelled, failed:emergency_stop (latched until
"clear"), failed:motion_unavailable.

Behaviour knobs (environment variables):
    MOCK_PORT          default 8090
    MOCK_NAME          shown in logs
    MOCK_FAIL_RATE     0..1, chance that a move fails half-way (default 0)
    MOCK_SPEED_SCALE   >1 makes motions faster (handy in tests)
Any joint beyond +-3.0 rad is "in collision" and the plan is refused (HTTP 422),
so failure handling can be demonstrated on purpose.
"""

import json
import os
import random
import threading
import time
import uuid
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

JOINT_NAMES = [
    "shoulder_pan_joint", "shoulder_lift_joint", "elbow_joint",
    "wrist_1_joint", "wrist_2_joint", "wrist_3_joint",
]
HOME = [0.0, -1.57, 1.57, -1.57, -1.57, 0.0]
# rad/s of the fastest joint, roughly like mission_node's 0.1 / 0.3 scaling
JOINT_SPEED = {"low": 0.3, "high": 0.9}
COLLISION_LIMIT = 3.0
PREVIEW_TIMEOUT = 30.0


class MockArm:
    def __init__(self, fail_rate=0.0, speed_scale=1.0):
        self.lock = threading.Lock()
        self.joints = list(HOME)
        self.status = "idle:"
        self.status_at = time.monotonic()
        self.preview = None
        self.motion_id = 0
        self.fail_rate = fail_rate
        self.speed_scale = speed_scale

    # ---- helpers (call with lock held) ----
    def _set_status(self, value):
        self.status = value
        self.status_at = time.monotonic()

    def _busy(self):
        return self.status.startswith(("executing", "paused"))

    # ---- API ----
    def state(self):
        now = time.monotonic()
        with self.lock:
            return {
                "joints": {"names": JOINT_NAMES, "positions": [round(j, 5) for j in self.joints], "age": 0.02},
                "arm_status": {"value": self.status, "age": round(now - self.status_at, 2)},
            }

    def plan(self, body):
        joints, speed, error = parse_target(body)
        if error:
            return HTTPStatus.BAD_REQUEST, {"ok": False, "error": error}
        with self.lock:
            if self._busy():
                return HTTPStatus.CONFLICT, {"ok": False, "error": f"手臂正在執行（{self.status}），等它結束再預覽"}
            if self.status == "failed:emergency_stop":
                return HTTPStatus.CONFLICT, {"ok": False, "error": "急停中，請先 clear"}
            if any(abs(j) > COLLISION_LIMIT for j in joints):
                return HTTPStatus.UNPROCESSABLE_ENTITY, {"ok": False, "error": "目標姿態會碰撞（mock: |joint| > 3.0 rad）"}
            distance = max(abs(a - b) for a, b in zip(self.joints, joints))
            duration = max(0.5, distance / (JOINT_SPEED[speed] * self.speed_scale))
            self.preview = {"id": uuid.uuid4().hex, "joints": joints, "duration": duration,
                            "start": list(self.joints), "at": time.monotonic()}
            return HTTPStatus.OK, {"ok": True, "preview_id": self.preview["id"], "duration": round(duration, 2),
                                   "valid_for": PREVIEW_TIMEOUT}

    def execute(self, body):
        preview_id = body.get("preview_id") if isinstance(body, dict) else None
        with self.lock:
            preview = self.preview
            if not preview or preview["id"] != preview_id:
                return HTTPStatus.CONFLICT, {"ok": False, "error": "這個預覽已經失效，請重新預覽"}
            if time.monotonic() - preview["at"] > PREVIEW_TIMEOUT:
                return HTTPStatus.CONFLICT, {"ok": False, "error": "預覽過期，請重新預覽"}
            if self._busy():
                return HTTPStatus.CONFLICT, {"ok": False, "error": f"手臂正在執行（{self.status}）"}
            self.preview = None
            self.motion_id += 1
            motion_id = self.motion_id
        # Like mission_node, the status flips to "executing" a moment after the command.
        threading.Thread(target=self._move, args=(motion_id, preview), daemon=True).start()
        return HTTPStatus.OK, {"ok": True, "subscribers": 1}

    def arm_control(self, body):
        if not isinstance(body, dict):
            return HTTPStatus.BAD_REQUEST, {"ok": False, "error": "body must be a JSON object"}
        state = body.get("state", "start")
        with self.lock:
            if state == "cancel":
                self.motion_id += 1  # stops the running motion thread
                self._set_status("failed:cancelled")
            elif state == "stop":
                self.motion_id += 1
                self._set_status("failed:emergency_stop")
            elif body.get("action") == "clear":
                self._set_status("idle:")
            else:
                return HTTPStatus.BAD_REQUEST, {"ok": False, "error": f"mock does not support {body}"}
        return HTTPStatus.OK, {"ok": True, "subscribers": 1}

    def _move(self, motion_id, preview):
        time.sleep(0.15)
        with self.lock:
            if motion_id != self.motion_id:
                return
            self._set_status("executing:joint_target")
            start = list(self.joints)
        target, duration = preview["joints"], preview["duration"]
        fail_at = random.uniform(0.3, 0.7) if random.random() < self.fail_rate else None
        t0 = time.monotonic()
        while True:
            time.sleep(0.05)
            fraction = min(1.0, (time.monotonic() - t0) / duration)
            with self.lock:
                if motion_id != self.motion_id:
                    return  # canceled or e-stopped
                self.joints = [a + (b - a) * fraction for a, b in zip(start, target)]
                if fail_at is not None and fraction >= fail_at:
                    self._set_status("failed:motion_unavailable")
                    return
                if fraction >= 1.0:
                    self.joints = list(target)
                    self._set_status("finish:joint_target")
                    return


def parse_target(body):
    if not isinstance(body, dict):
        return None, None, "body must be a JSON object"
    joints = body.get("joints")
    if not isinstance(joints, list) or len(joints) != 6 or not all(isinstance(j, (int, float)) for j in joints):
        return None, None, "joints must be 6 numbers (rad)"
    speed = body.get("speed", "low")
    if speed not in JOINT_SPEED:
        return None, None, "speed must be low or high"
    return [float(j) for j in joints], speed, ""


def make_handler(arm, name):
    class Handler(BaseHTTPRequestHandler):
        server_version = "mock-web-console/1.0"
        protocol_version = "HTTP/1.1"   # keep-alive, like the real web_console

        def do_GET(self):
            if self.path == "/api/state":
                self._reply(HTTPStatus.OK, arm.state())
            elif self.path == "/healthz":
                self._reply(HTTPStatus.OK, {"ok": True, "name": name})
            else:
                self._reply(HTTPStatus.NOT_FOUND, {"ok": False, "error": "not found"})

        def do_POST(self):
            routes = {"/api/plan": arm.plan, "/api/execute": arm.execute, "/api/arm_control": arm.arm_control}
            route = routes.get(self.path)
            if route is None:
                self._reply(HTTPStatus.NOT_FOUND, {"ok": False, "error": "not found"})
                return
            try:
                length = int(self.headers.get("Content-Length") or 0)
                body = json.loads(self.rfile.read(length) or b"null")
            except (ValueError, json.JSONDecodeError):
                self._reply(HTTPStatus.BAD_REQUEST, {"ok": False, "error": "invalid JSON"})
                return
            status, payload = route(body)
            self._reply(status, payload)

        def _reply(self, status, payload):
            data = json.dumps(payload, ensure_ascii=False).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, fmt, *args):
            if self.command == "POST":  # /api/state is polled several times per second
                print(f"[{name}] {self.command} {self.path} -> {args[1] if len(args) > 1 else ''}", flush=True)

    return Handler


def main():
    port = int(os.environ.get("MOCK_PORT", "8090"))
    name = os.environ.get("MOCK_NAME", "mock-arm")
    arm = MockArm(fail_rate=float(os.environ.get("MOCK_FAIL_RATE", "0")),
                  speed_scale=float(os.environ.get("MOCK_SPEED_SCALE", "1")))
    server = ThreadingHTTPServer(("0.0.0.0", port), make_handler(arm, name))
    print(f"[{name}] mock web_console listening on :{port}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
