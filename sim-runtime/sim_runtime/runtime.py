"""Entry point of the simulation runtime: HTTP server + model loading.

    python3 -m sim_runtime.runtime

One runtime = one simulated arm. POST a model bundle to /api/model and the
runtime generates a MoveIt config (generator.py), (re)starts the ROS stack
(launch_stack.py) and reports diagnostics; the backend then plans/executes
through the HTTP API in bridge.py. Open-source sample arms are served by samples.py.

Environment:
    ARMOPS_PORT            HTTP port (default 8090)
    ARMOPS_WORK_DIR        where bundles are extracted (default /tmp/armops-sim)
    ARMOPS_DEFAULT_MODEL   directory with a URDF + robot.yaml to load at start-up
    ARMOPS_READY_TIMEOUT   seconds to wait for MoveIt to come up (default 90)
    ROS_LOCALHOST_ONLY / ROS_DOMAIN_ID   keep the simulated arm's DDS traffic inside the container
"""

from __future__ import annotations

import io
import json
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
import zipfile
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import rclpy
from rclpy.executors import MultiThreadedExecutor

from .bridge import RequestError, SimBridge, json_body
from . import samples
from .generator import generate

LAUNCH_FILE = Path(__file__).with_name("launch_stack.py")
MAX_BUNDLE_BYTES = 300 * 1024 * 1024
MAX_ENTRIES = 5000
READY_TIMEOUT = float(os.environ.get("ARMOPS_READY_TIMEOUT", "90"))  # seconds; raise on slow machines


class Runtime:
    def __init__(self, bridge: SimBridge, work_dir: Path) -> None:
        self.bridge = bridge
        self.work_dir = work_dir
        self.lock = threading.Lock()
        # one load at a time: two overlapping loads could each start a MoveIt stack
        self.load_lock = threading.Lock()
        self.process: subprocess.Popen | None = None
        self.generation = 0
        self.model = {"status": "none", "name": None, "modelId": None, "error": None, "warnings": [],
                      "armJoints": [], "rootLink": None, "tcpLink": None, "homePose": None, "loadedAt": None}

    # ------------------------------------------------------------- loading

    def load_bundle(self, raw: bytes) -> dict:
        if len(raw) > MAX_BUNDLE_BYTES:
            raise RequestError(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, "model bundle is too large")
        try:
            bundle = zipfile.ZipFile(io.BytesIO(raw))
        except zipfile.BadZipFile as exc:
            raise RequestError(HTTPStatus.BAD_REQUEST, "body must be a zip file") from exc
        # Check the bundle before taking a generation number: a bad upload must not
        # supersede a load in progress, or that load stops and the status stays "loading".
        self.work_dir.mkdir(parents=True, exist_ok=True)
        staging = Path(tempfile.mkdtemp(prefix="incoming-", dir=self.work_dir))
        try:
            extract(bundle, staging)
            params = json.loads((staging / "armops-model.json").read_text())
            urdf = (staging / "model.urdf").read_text()
        except FileNotFoundError as exc:
            shutil.rmtree(staging, ignore_errors=True)
            raise RequestError(HTTPStatus.BAD_REQUEST, f"bundle is missing {Path(exc.filename).name}") from exc
        except ValueError as exc:
            shutil.rmtree(staging, ignore_errors=True)
            raise RequestError(HTTPStatus.BAD_REQUEST, f"bundle is not readable: {exc}") from exc
        except BaseException:
            shutil.rmtree(staging, ignore_errors=True)
            raise
        with self.lock:
            self.generation += 1
            generation = self.generation
            model_dir = self.work_dir / f"model-{generation}"
            shutil.rmtree(model_dir, ignore_errors=True)
            staging.rename(model_dir)
        self._start(generation, model_dir, urdf, params)
        return {"ok": True, "status": "loading", "generation": generation}

    def load_directory(self, directory: Path) -> None:
        """Start-up model from a plain folder (URDF + optional robot.yaml)."""
        import yaml  # available in every ROS 2 install

        settings = yaml.safe_load((directory / "robot.yaml").read_text()) if (directory / "robot.yaml").exists() else {}
        urdf_file = directory / settings.get("urdf", next(p.name for p in directory.glob("*.urdf")))
        params = {
            "name": settings.get("name", directory.name),
            "baseLink": settings.get("base_link"),
            "tipLink": settings.get("tip_link"),
            "tcpOffset": settings.get("tcp_offset"),
            "homePose": settings.get("home_pose"),
        }
        with self.lock:
            self.generation += 1
            generation = self.generation
        self._start(generation, directory, urdf_file.read_text(), params)

    def _start(self, generation: int, model_dir: Path, urdf: str, params: dict) -> None:
        self._set_model(status="loading", name=params.get("name"), modelId=params.get("modelId"),
                        error=None, warnings=[], loadedAt=None)
        self.bridge.set_model(None, "loading:model")
        threading.Thread(target=self._load, args=(generation, model_dir, urdf, params), daemon=True).start()

    def _load(self, generation: int, model_dir: Path, urdf: str, params: dict) -> None:
        with self.load_lock:
            if generation == self.generation:
                self._load_locked(generation, model_dir, urdf, params)

    def _load_locked(self, generation: int, model_dir: Path, urdf: str, params: dict) -> None:
        try:
            self._stop_stack()
            self._prune(below=generation)
            config = generate(urdf, model_dir, params, self.work_dir / f"config-{generation}")
            meta = json.loads((config.directory / "meta.json").read_text())
            if generation != self.generation:
                return  # a newer upload superseded this one
            self.bridge.set_model(meta, "loading:model")
            self._start_stack(config.directory)
            self.bridge.wait_until_ready(READY_TIMEOUT)
            warnings = list(meta["warnings"])
            # the start pose: home if there is one, otherwise all zeros
            label, pose = ("home", meta["homePose"]) if meta["homePose"] else ("zero", [0.0] * len(meta["armJoints"]))
            try:
                contacts = self.bridge.self_collisions(pose)
            except RequestError as exc:  # diagnostics only, never fatal
                warnings.append(f"could not check collisions at the {label} pose: {exc}")
                contacts = []
            if contacts:
                warnings.append(f"links touch at the {label} pose: {', '.join(contacts)} "
                                "(arm links: add them to allowedCollisions only if that contact is harmless; "
                                "scene objects: move the object or the mount)")
            with self.lock:
                if generation != self.generation:
                    return  # a newer upload is waiting for load_lock; it replaces this stack
                self.bridge.set_status("idle:")
                self.model.update(status="ready", warnings=warnings, armJoints=meta["armJoints"],
                                  rootLink=meta["rootLink"], worldLink=meta.get("worldLink"), tcpLink=meta["tcpLink"],
                                  homePose=meta["homePose"], loadedAt=time.time())
            print(f"[runtime] model {params.get('name')!r} ready", flush=True)
        except Exception as exc:  # noqa: BLE001 - reported to the user through /api/model
            print(f"[runtime] loading failed: {exc}", file=sys.stderr, flush=True)
            if generation == self.generation:
                self.bridge.set_model(None, "failed:model_error")
                self._set_model(status="error", error=str(exc))

    def _prune(self, below: int) -> None:
        """Delete the folders of older loads; newer ones may still be in use."""
        for path in self.work_dir.glob("*-*"):
            kind, _, number = path.name.partition("-")
            if kind in ("model", "config") and number.isdigit() and int(number) < below:
                shutil.rmtree(path, ignore_errors=True)

    def _start_stack(self, config_dir: Path) -> None:
        log = open(config_dir / "stack.log", "w")
        self.process = subprocess.Popen(
            ["ros2", "launch", str(LAUNCH_FILE), f"config_dir:={config_dir}"],
            stdout=log, stderr=subprocess.STDOUT, start_new_session=True)

    def _stop_stack(self) -> None:
        process, self.process = self.process, None
        if process is None or process.poll() is not None:
            return
        os.killpg(process.pid, signal.SIGINT)
        try:
            process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL)
            process.wait()
        time.sleep(1.0)  # let the old services disappear before waiting for the new ones

    def shutdown(self) -> None:
        self._stop_stack()

    def _set_model(self, **changes) -> None:
        with self.lock:
            self.model.update(changes)

    def model_status(self) -> dict:
        with self.lock:
            return dict(self.model)


def extract(bundle: zipfile.ZipFile, target: Path) -> None:
    """Extract with zip-slip and zip-bomb protection."""
    entries = bundle.infolist()
    if len(entries) > MAX_ENTRIES:
        raise RequestError(HTTPStatus.BAD_REQUEST, "too many files in the bundle")
    if sum(e.file_size for e in entries) > MAX_BUNDLE_BYTES * 3:
        raise RequestError(HTTPStatus.BAD_REQUEST, "bundle expands to more than the allowed size")
    if target.exists():
        shutil.rmtree(target)
    target.mkdir(parents=True)
    root = target.resolve()
    for entry in entries:
        destination = (target / entry.filename).resolve()
        if not destination.is_relative_to(root):
            raise RequestError(HTTPStatus.BAD_REQUEST, f"unsafe path in bundle: {entry.filename}")
        if entry.is_dir():
            destination.mkdir(parents=True, exist_ok=True)
            continue
        destination.parent.mkdir(parents=True, exist_ok=True)
        with bundle.open(entry) as source, open(destination, "wb") as sink:
            shutil.copyfileobj(source, sink)


def make_handler(bridge: SimBridge, runtime: Runtime):
    class Handler(BaseHTTPRequestHandler):
        server_version = "armops-sim-runtime/1.0"
        # Keep-alive: with HTTP/1.0 the server closes every connection,
        # and an HTTP client reusing pooled connections then hits a closed socket now and then.
        protocol_version = "HTTP/1.1"

        def do_GET(self):
            if self.path.startswith("/api/samples/"):
                try:
                    self._reply_bytes(HTTPStatus.OK, samples.package_zip(self.path.rsplit("/", 1)[1]), "application/zip")
                except RequestError as exc:
                    self._reply(exc.status, {"ok": False, "error": str(exc)})
                except Exception as exc:  # noqa: BLE001
                    self._reply(HTTPStatus.INTERNAL_SERVER_ERROR, {"ok": False, "error": f"sample failed: {exc}"})
                return
            routes = {"/api/state": bridge.state, "/api/model": runtime.model_status,
                      "/api/samples": samples.available, "/healthz": lambda: {"ok": True}}
            self._dispatch(routes.get(self.path))

        def do_POST(self):
            length = int(self.headers.get("Content-Length") or 0)
            if length > MAX_BUNDLE_BYTES:
                self._reply(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"ok": False, "error": "body too large"})
                return
            raw = self.rfile.read(length)
            routes = {
                "/api/plan": lambda: bridge.plan(json_body(raw)),
                "/api/execute": lambda: bridge.execute(json_body(raw)),
                "/api/arm_control": lambda: bridge.arm_control(json_body(raw)),
                "/api/io": lambda: bridge.set_io(json_body(raw)),
                "/api/model": lambda: runtime.load_bundle(raw),
            }
            route = routes.get(self.path)
            status = HTTPStatus.ACCEPTED if self.path == "/api/model" else HTTPStatus.OK
            self._dispatch(route, status)

        def _dispatch(self, route, ok_status=HTTPStatus.OK):
            if route is None:
                self._reply(HTTPStatus.NOT_FOUND, {"ok": False, "error": "not found"})
                return
            try:
                self._reply(ok_status, route())
            except RequestError as exc:
                self._reply(exc.status, {"ok": False, "error": str(exc)})
            except Exception as exc:  # noqa: BLE001
                self._reply(HTTPStatus.INTERNAL_SERVER_ERROR, {"ok": False, "error": f"internal error: {exc}"})

        def _reply(self, status, payload):
            self._reply_bytes(status, json.dumps(payload, ensure_ascii=False).encode(), "application/json; charset=utf-8")

        def _reply_bytes(self, status, data: bytes, content_type: str):
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, fmt, *args):
            if self.command == "POST":
                print(f"[http] {self.command} {self.path} -> {args[1] if len(args) > 1 else ''}", flush=True)

    return Handler


def main() -> None:
    rclpy.init()
    bridge = SimBridge()
    executor = MultiThreadedExecutor()
    executor.add_node(bridge)
    threading.Thread(target=executor.spin, daemon=True).start()

    runtime = Runtime(bridge, Path(os.environ.get("ARMOPS_WORK_DIR", "/tmp/armops-sim")))
    default_model = os.environ.get("ARMOPS_DEFAULT_MODEL")
    if default_model:
        runtime.load_directory(Path(default_model))

    port = int(os.environ.get("ARMOPS_PORT", "8090"))
    server = ThreadingHTTPServer(("0.0.0.0", port), make_handler(bridge, runtime))
    print(f"[runtime] listening on :{port}", flush=True)

    def stop(*_):
        threading.Thread(target=server.shutdown, daemon=True).start()

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    try:
        server.serve_forever()
    finally:
        runtime.shutdown()
        executor.shutdown()
        rclpy.shutdown()


if __name__ == "__main__":
    main()
