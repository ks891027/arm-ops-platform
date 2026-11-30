import math
import unittest

from sim_runtime.geometry import quat_multiply, quat_to_rpy, rpy_to_quat


class GeometryTest(unittest.TestCase):
    def assertAlmost(self, a, b):
        for x, y in zip(a, b):
            self.assertAlmostEqual(x, y, places=6)

    def test_round_trip(self):
        for rpy in ([0.1, -0.2, 0.3], [math.pi - 0.01, 0.0, 0.5], [0, 0, 0]):
            self.assertAlmost(quat_to_rpy(rpy_to_quat(rpy)), rpy)

    def test_composing_yaw_rotations_adds_angles(self):
        q = quat_multiply(rpy_to_quat([0, 0, 0.3]), rpy_to_quat([0, 0, 0.4]))
        self.assertAlmost(quat_to_rpy(q), [0, 0, 0.7])

    def test_identity(self):
        self.assertAlmost(rpy_to_quat([0, 0, 0]), (0, 0, 0, 1))


if __name__ == "__main__":
    unittest.main()
