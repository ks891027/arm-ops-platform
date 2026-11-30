import json
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from sim_runtime.generator import generate
from sim_runtime.urdf_model import UrdfError

DEMO_DIR = Path(__file__).resolve().parents[1] / "samples" / "demo-6dof"
URDF = (DEMO_DIR / "demo_6dof.urdf").read_text()


class GeneratorTest(unittest.TestCase):
    def setUp(self):
        self.out = Path(tempfile.mkdtemp())

    def run_generator(self, **params):
        return generate(URDF, DEMO_DIR, params, self.out)

    def test_writes_every_config_file(self):
        self.run_generator()
        for name in ("sim.urdf", "sim.srdf", "kinematics.yaml", "joint_limits.yaml", "ros2_controllers.yaml",
                     "moveit_controllers.yaml", "ompl_planning.yaml", "meta.json"):
            self.assertTrue((self.out / name).exists(), name)

    def test_tip_is_guessed_and_group_ends_at_tcp(self):
        config = self.run_generator()
        self.assertEqual(len(config.arm_joints), 6)
        chain = ET.fromstring((self.out / "sim.srdf").read_text()).find("group/chain")
        self.assertEqual((chain.get("base_link"), chain.get("tip_link")), ("base_link", "armops_tcp"))

    def test_home_pose_becomes_group_state_and_is_clamped(self):
        config = self.run_generator(homePose=[0, 0, 0, 0, 0, 9.0])
        srdf = ET.fromstring((self.out / "sim.srdf").read_text())
        values = {j.get("name"): float(j.get("value")) for j in srdf.find("group_state").findall("joint")}
        self.assertEqual(values["joint6"], 6.2832)
        self.assertTrue(any("clamped" in w for w in config.warnings))

    def test_wrong_home_length_is_rejected(self):
        with self.assertRaises(UrdfError):
            self.run_generator(homePose=[0, 0])

    def test_pilz_gets_acceleration_and_cartesian_limits(self):
        self.run_generator(maxAcceleration=1.5)
        limits = json.loads((self.out / "joint_limits.yaml").read_text())
        self.assertEqual(limits["joint_limits"]["joint1"]["max_acceleration"], 1.5)
        self.assertEqual(limits["joint_limits"]["joint1"]["max_velocity"], 2.0)   # from the URDF
        self.assertIn("max_trans_vel", limits["cartesian_limits"])

    def test_user_allowed_collisions_are_added(self):
        self.run_generator(allowedCollisions=[["link1", "link3"]])
        srdf = (self.out / "sim.srdf").read_text()
        self.assertIn('link1="link1" link2="link3" reason="User"', srdf)

    def test_controller_lists_only_arm_joints(self):
        self.run_generator()
        controllers = json.loads((self.out / "ros2_controllers.yaml").read_text())
        self.assertEqual(len(controllers["arm_controller"]["ros__parameters"]["joints"]), 6)


if __name__ == "__main__":
    unittest.main()
