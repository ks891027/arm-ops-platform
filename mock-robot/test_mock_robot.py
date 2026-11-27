import time
import unittest
from http import HTTPStatus

from mock_robot import HOME, MockArm


def wait_for(arm, prefix, timeout=5.0):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        status = arm.state()["arm_status"]["value"]
        if status.startswith(prefix):
            return status
        time.sleep(0.02)
    raise AssertionError(f"status never became {prefix}, last {status}")


class MockArmTest(unittest.TestCase):
    def setUp(self):
        self.arm = MockArm(speed_scale=20)

    def move(self, joints):
        status, plan = self.arm.plan({"joints": joints, "speed": "high"})
        self.assertEqual(status, HTTPStatus.OK, plan)
        status, body = self.arm.execute({"preview_id": plan["preview_id"]})
        self.assertEqual(status, HTTPStatus.OK, body)

    def test_move_reaches_target_and_reports_finish(self):
        target = [0.5, -1.0, 1.0, -1.0, -1.5, 0.3]
        self.move(target)
        wait_for(self.arm, "executing")
        wait_for(self.arm, "finish:joint_target")
        self.assertEqual(self.arm.state()["joints"]["positions"], target)

    def test_plan_is_refused_while_busy(self):
        self.arm.speed_scale = 0.5
        self.move([1, 1, 1, 1, 1, 1])
        wait_for(self.arm, "executing")
        status, body = self.arm.plan({"joints": HOME, "speed": "low"})
        self.assertEqual(status, HTTPStatus.CONFLICT)
        self.assertFalse(body["ok"])

    def test_collision_target_is_rejected(self):
        status, body = self.arm.plan({"joints": [3.5, 0, 0, 0, 0, 0], "speed": "low"})
        self.assertEqual(status, HTTPStatus.UNPROCESSABLE_ENTITY)

    def test_cancel_stops_motion(self):
        self.arm.speed_scale = 0.5
        self.move([1, 1, 1, 1, 1, 1])
        wait_for(self.arm, "executing")
        self.arm.arm_control({"state": "cancel"})
        self.assertEqual(wait_for(self.arm, "failed"), "failed:cancelled")

    def test_preview_can_only_be_executed_once(self):
        status, plan = self.arm.plan({"joints": HOME, "speed": "low"})
        self.arm.execute({"preview_id": plan["preview_id"]})
        status, _ = self.arm.execute({"preview_id": plan["preview_id"]})
        self.assertEqual(status, HTTPStatus.CONFLICT)

    def test_emergency_stop_is_latched_until_clear(self):
        self.arm.arm_control({"state": "stop"})
        status, _ = self.arm.plan({"joints": HOME, "speed": "low"})
        self.assertEqual(status, HTTPStatus.CONFLICT)
        self.arm.arm_control({"action": "clear"})
        status, _ = self.arm.plan({"joints": HOME, "speed": "low"})
        self.assertEqual(status, HTTPStatus.OK)


if __name__ == "__main__":
    unittest.main()
