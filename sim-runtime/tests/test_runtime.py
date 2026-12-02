import io
import json
import tempfile
import unittest
import zipfile
from http import HTTPStatus
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

from tests import ros_stubs

ros_stubs.install()

from sim_runtime import runtime as runtime_module  # noqa: E402
from sim_runtime.runtime import RequestError, Runtime  # noqa: E402

META = {"warnings": [], "armJoints": ["j1"], "rootLink": "base", "worldLink": "armops_world",
        "tcpLink": "armops_tcp", "homePose": None}


class FakeBridge:
    def __init__(self):
        self.status = None
        self.on_ready = lambda: None

    def set_model(self, meta, status):
        self.status = status

    def set_status(self, status):
        self.status = status

    def wait_until_ready(self, timeout):
        self.on_ready()

    def self_collisions(self, pose):
        return []


def bundle(*names: str) -> bytes:
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w") as z:
        for name in names:
            z.writestr(name, "{}" if name.endswith(".json") else "<robot/>")
    return data.getvalue()


class RuntimeLoadTest(unittest.TestCase):
    def setUp(self):
        self.work = Path(tempfile.mkdtemp())
        self.bridge = FakeBridge()
        self.runtime = Runtime(self.bridge, self.work)

    def fake_generate(self, urdf, model_dir, params, out_dir):
        out_dir.mkdir(parents=True, exist_ok=True)
        (out_dir / "meta.json").write_text(json.dumps(META))
        return SimpleNamespace(directory=out_dir)

    def load(self, generation):
        with mock.patch.object(runtime_module, "generate", self.fake_generate), \
                mock.patch.object(Runtime, "_start_stack"), mock.patch.object(Runtime, "_stop_stack"):
            self.runtime._load(generation, self.work / f"model-{generation}", "<robot/>", {"name": "arm"})

    def test_a_bad_bundle_does_not_take_a_generation_or_leave_files(self):
        with self.assertRaises(RequestError) as caught:
            self.runtime.load_bundle(bundle("model.urdf"))
        self.assertEqual(caught.exception.status, HTTPStatus.BAD_REQUEST)
        self.assertEqual(self.runtime.generation, 0)
        self.assertEqual(list(self.work.iterdir()), [])

    def test_a_superseded_load_does_not_report_ready(self):
        self.runtime.generation = 1

        def newer_upload_arrives():
            self.runtime.generation = 2
        self.bridge.on_ready = newer_upload_arrives

        self.load(1)
        self.assertNotEqual(self.runtime.model_status()["status"], "ready")

    def test_a_load_reports_ready_and_removes_older_folders(self):
        for name in ("model-1", "config-1", "model-2"):
            (self.work / name).mkdir()
        self.runtime.generation = 2

        self.load(2)

        self.assertEqual(self.runtime.model_status()["status"], "ready")
        self.assertEqual(self.bridge.status, "idle:")
        self.assertEqual(sorted(p.name for p in self.work.iterdir()), ["config-2", "model-2"])


if __name__ == "__main__":
    unittest.main()
