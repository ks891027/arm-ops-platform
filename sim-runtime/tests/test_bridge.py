import threading
import unittest
from http import HTTPStatus
from unittest import mock

from tests import ros_stubs

ros_stubs.install()

from sim_runtime.bridge import RequestError, SimBridge  # noqa: E402


class FakeExecutor:
    """Runs tasks at once instead of on the action-client thread."""

    def create_task(self, fn):
        fn()


class FakeHandle:
    accepted = True

    def __init__(self):
        self.cancelled = False
        self.result_requested = False

    def cancel_goal_async(self):
        self.cancelled = True

    def get_result_async(self):
        self.result_requested = True
        return mock.Mock()


def make_bridge() -> SimBridge:
    bridge = SimBridge.__new__(SimBridge)
    bridge.lock = threading.Lock()
    bridge.meta = {"armJoints": ["j1"]}
    bridge.joints = {"j1": 0.0}
    bridge.status = "idle:"
    bridge.preview = None
    bridge.motion = {"id": 0, "status": "none", "detail": ""}
    bridge.goal_handle = None
    bridge.latched_stop = False
    bridge.action_executor = FakeExecutor()
    bridge.execution_event = mock.Mock()
    return bridge


def start_motion(bridge: SimBridge) -> int:
    bridge.motion = {"id": 1, "status": "executing", "detail": "PTP"}
    bridge.status = "executing:PTP"
    return 1


def goal_response(handle):
    future = mock.Mock()
    future.result.return_value = handle
    return future


class CancelTest(unittest.TestCase):
    def test_cancel_cancels_the_goal_and_stops_execution(self):
        bridge = make_bridge()
        motion_id = start_motion(bridge)
        handle = FakeHandle()
        bridge._on_goal_response(goal_response(handle), motion_id, "PTP")

        bridge.arm_control({"state": "cancel"})

        self.assertTrue(handle.cancelled)
        bridge.execution_event.publish.assert_called_once()
        self.assertEqual(bridge.status, "failed:cancelled")

    def test_a_cancel_before_the_goal_is_accepted_is_not_lost(self):
        bridge = make_bridge()
        motion_id = start_motion(bridge)
        bridge.arm_control({"state": "cancel"})
        handle = FakeHandle()

        bridge._on_goal_response(goal_response(handle), motion_id, "PTP")

        self.assertTrue(handle.cancelled)
        self.assertFalse(handle.result_requested)
        self.assertIsNone(bridge.goal_handle)

    def test_a_cancel_does_not_release_the_emergency_stop(self):
        bridge = make_bridge()
        bridge.arm_control({"state": "stop"})
        bridge.arm_control({"state": "cancel"})

        self.assertTrue(bridge.latched_stop)
        self.assertEqual(bridge.status, "failed:emergency_stop")
        with self.assertRaises(RequestError) as caught:
            bridge.plan({"type": "joint", "joints": [0.1]})
        self.assertEqual(caught.exception.status, HTTPStatus.CONFLICT)

    def test_clear_releases_the_emergency_stop(self):
        bridge = make_bridge()
        bridge.arm_control({"state": "stop"})
        bridge.arm_control({"action": "clear"})

        self.assertFalse(bridge.latched_stop)
        self.assertEqual(bridge.status, "idle:")


if __name__ == "__main__":
    unittest.main()
