import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from sim_runtime.samples import SAMPLES, localize_meshes


class SamplesTest(unittest.TestCase):
    def test_package_meshes_become_zip_paths_and_textures_come_along(self):
        with tempfile.TemporaryDirectory() as tmp:
            share = Path(tmp) / "arm_description"
            (share / "meshes").mkdir(parents=True)
            (share / "meshes" / "base.stl").write_bytes(b"solid\n")
            (share / "meshes" / "link.dae").write_text("<COLLADA><init_from>skin.png</init_from></COLLADA>")
            (share / "meshes" / "skin.png").write_bytes(b"png")
            urdf = """<robot name="r"><link name="a">
              <visual><geometry><mesh filename="package://arm_description/meshes/link.dae"/></geometry></visual>
              <collision><geometry><mesh filename="package://arm_description/meshes/base.stl"/></geometry></collision>
              <collision><geometry><mesh filename="package://arm_description/meshes/missing.stl"/></geometry></collision>
            </link></robot>"""
            rewritten, files = localize_meshes(urdf, lambda package: Path(tmp) / package)
            names = [m.get("filename") for m in ET.fromstring(rewritten).iter("mesh")]
            self.assertEqual(names, ["arm_description/meshes/link.dae", "arm_description/meshes/base.stl",
                                     "package://arm_description/meshes/missing.stl"])
            self.assertEqual(sorted(files), ["arm_description/meshes/base.stl", "arm_description/meshes/link.dae",
                                             "arm_description/meshes/skin.png"])

    def test_every_sample_with_a_home_pose_names_its_tip(self):
        for sample_id, sample in SAMPLES.items():
            robot = sample.get("robot")
            if robot:
                self.assertIn("tip_link", robot, sample_id)


if __name__ == "__main__":
    unittest.main()
