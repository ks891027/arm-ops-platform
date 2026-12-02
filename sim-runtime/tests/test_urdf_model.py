import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from sim_runtime.urdf_model import TCP_LINK, WORLD_LINK, UrdfError, UrdfModel, build_sim_urdf

DEMO = Path(__file__).resolve().parents[1] / "samples" / "demo-6dof" / "demo_6dof.urdf"

GRIPPER_ARM = """<robot name="r">
  <link name="world"/><link name="base"/><link name="a"/><link name="b"/><link name="flange"/>
  <link name="finger_l"/><link name="finger_r"/>
  <joint name="fix" type="fixed"><parent link="world"/><child link="base"/></joint>
  <joint name="j1" type="revolute"><parent link="base"/><child link="a"/><limit lower="-1" upper="1" velocity="2"/></joint>
  <joint name="j2" type="continuous"><parent link="a"/><child link="b"/></joint>
  <joint name="tool" type="fixed"><parent link="b"/><child link="flange"/></joint>
  <joint name="fl" type="prismatic"><parent link="flange"/><child link="finger_l"/><limit lower="0" upper="0.04" velocity="0.1"/></joint>
  <joint name="fr" type="prismatic"><parent link="flange"/><child link="finger_r"/><limit lower="0" upper="0.04" velocity="0.1"/><mimic joint="fl"/></joint>
</robot>"""


class UrdfModelTest(unittest.TestCase):
    def test_demo_arm_has_six_arm_joints(self):
        model = UrdfModel.parse(DEMO.read_text())
        self.assertEqual(model.root_link(), "base_link")
        self.assertEqual(model.guess_tip("base_link"), "link6")
        self.assertEqual([j.name for j in model.arm_joints("base_link", "link6")],
                         ["joint1", "joint2", "joint3", "joint4", "joint5", "joint6"])

    def test_tip_guess_stops_where_the_gripper_splits(self):
        model = UrdfModel.parse(GRIPPER_ARM.replace('<mimic joint="fl"/>', ""))
        self.assertEqual(model.guess_tip("world"), "flange")

    def test_tip_guess_also_stops_at_a_mimic_gripper(self):
        self.assertEqual(UrdfModel.parse(GRIPPER_ARM).guess_tip("world"), "flange")

    def test_chain_skips_fixed_joints_and_stops_at_tip(self):
        model = UrdfModel.parse(GRIPPER_ARM)
        self.assertEqual([j.name for j in model.arm_joints("world", "flange")], ["j1", "j2"])

    def test_mimic_joints_are_not_movable(self):
        model = UrdfModel.parse(GRIPPER_ARM)
        self.assertEqual({j.name for j in model.movable_joints()}, {"j1", "j2", "fl"})

    def test_tip_must_be_below_base(self):
        model = UrdfModel.parse(GRIPPER_ARM)
        with self.assertRaises(UrdfError):
            model.chain("a", "base")

    def test_two_roots_are_rejected(self):
        with self.assertRaises(UrdfError):
            UrdfModel.parse('<robot name="x"><link name="a"/><link name="b"/></robot>')

    def test_a_link_with_two_parents_is_rejected(self):
        extra = '<joint name="loop" type="fixed"><parent link="a"/><child link="flange"/></joint></robot>'
        with self.assertRaisesRegex(UrdfError, "two parent joints"):
            UrdfModel.parse(GRIPPER_ARM.replace("</robot>", extra))

    def test_a_cycle_detached_from_the_root_is_rejected(self):
        cycle = """<link name="x"/><link name="y"/>
          <joint name="xy" type="fixed"><parent link="x"/><child link="y"/></joint>
          <joint name="yx" type="fixed"><parent link="y"/><child link="x"/></joint></robot>"""
        with self.assertRaisesRegex(UrdfError, "not connected"):
            UrdfModel.parse(GRIPPER_ARM.replace("</robot>", cycle))

    def test_a_joint_to_an_unknown_link_is_rejected(self):
        extra = '<joint name="ghost" type="fixed"><parent link="a"/><child link="nowhere"/></joint></robot>'
        with self.assertRaisesRegex(UrdfError, "unknown link"):
            UrdfModel.parse(GRIPPER_ARM.replace("</robot>", extra))

    def test_not_xml_is_rejected(self):
        with self.assertRaises(UrdfError):
            UrdfModel.parse("<robot")

    def test_only_adjacent_and_rigid_pairs_are_disabled(self):
        pairs = {(a, b): reason for a, b, reason in UrdfModel.parse(GRIPPER_ARM).disabled_collision_pairs()}
        self.assertEqual(pairs[("base", "world")], "Adjacent")
        self.assertEqual(pairs[("a", "base")], "Adjacent")
        # world and base are welded; nothing ties world to the moving link "a"
        self.assertNotIn(("a", "world"), pairs)
        # links two joints apart are still checked
        self.assertNotIn(("a", "flange"), pairs)


class BuildSimUrdfTest(unittest.TestCase):
    def build(self, params=None):
        params = {"tipLink": "flange", **(params or {})}
        vendor = GRIPPER_ARM.replace("</robot>", """
          <ros2_control name="vendor" type="system"><hardware><plugin>vendor/RealArm</plugin></hardware></ros2_control>
          <link name="mesh_link"><visual><geometry><mesh filename="meshes/base.stl"/></geometry></visual></link>
          <joint name="m" type="fixed"><parent link="base"/><child link="mesh_link"/></joint>
        </robot>""")
        return ET.fromstring(build_sim_urdf(vendor, Path("/models/m1"), params, ["j1", "j2"], {"j1": 0.5}))

    def test_vendor_hardware_is_replaced_by_mock(self):
        root = self.build()
        plugins = [p.text for p in root.iter("plugin")]
        self.assertEqual(plugins, ["mock_components/GenericSystem"])
        joints = [j.get("name") for j in root.find("ros2_control").findall("joint")]
        self.assertEqual(sorted(joints), ["fl", "j1", "j2"])

    def test_initial_position_comes_from_home(self):
        root = self.build()
        j1 = next(j for j in root.find("ros2_control").findall("joint") if j.get("name") == "j1")
        self.assertEqual(j1.find("state_interface/param").text, "0.5")

    def test_relative_mesh_paths_become_file_urls(self):
        mesh = next(self.build().iter("mesh"))
        self.assertEqual(mesh.get("filename"), "file:///models/m1/meshes/base.stl")

    def test_tcp_link_floor_and_legacy_obstacles_are_added(self):
        root = self.build({"tcpOffset": [0, 0, 0.1, 0, 0, 0], "obstacles": [{"size": [1, 1, 1], "position": [1, 0, 0]}]})
        links = {link.get("name") for link in root.findall("link")}
        self.assertTrue({TCP_LINK, "armops_floor", "armops_scene_0"} <= links)
        tcp = next(j for j in root.findall("joint") if j.get("name") == f"{TCP_LINK}_joint")
        self.assertEqual(tcp.find("parent").get("link"), "flange")
        self.assertEqual(tcp.find("origin").get("xyz"), "0.0 0.0 0.1")

    def test_floor_can_be_turned_off(self):
        links = {link.get("name") for link in self.build({"scene": {"floor": False}}).findall("link")}
        self.assertNotIn("armops_floor", links)

    def test_world_is_the_new_root_and_arm_hangs_at_the_mount(self):
        root = self.build({"scene": {"mount": [0.5, 0, 0.8, 0, 0, 1.5708]}})
        self.assertEqual(UrdfModel.parse(ET.tostring(root, encoding="unicode")).root_link(), WORLD_LINK)
        mount = next(j for j in root.findall("joint") if j.find("child").get("link") == "world")
        self.assertEqual(mount.find("parent").get("link"), WORLD_LINK)
        self.assertEqual(mount.find("origin").get("xyz"), "0.5 0.0 0.8")
        self.assertEqual(mount.find("origin").get("rpy"), "0.0 0.0 1.5708")

    def test_scene_shapes_become_fixed_links_on_the_world(self):
        root = self.build({"scene": {"floor": False, "objects": [
            {"name": "table", "shape": "box", "size": [1, 0.6, 0.05], "position": [0.6, 0, 0.7]},
            {"name": "post", "shape": "cylinder", "size": [0.05, 1.0], "position": [0, 0.5, 0.5], "rpy": [0, 0, 1]},
            {"name": "ball", "shape": "sphere", "size": [0.1], "position": [0.4, 0.4, 0.1]},
        ]}})
        links = {link.get("name"): link for link in root.findall("link")}
        self.assertEqual(links["armops_scene_0"].find("collision/geometry/box").get("size"), "1.0 0.6 0.05")
        cylinder = links["armops_scene_1"].find("collision/geometry/cylinder")
        self.assertEqual((cylinder.get("radius"), cylinder.get("length")), ("0.05", "1.0"))
        self.assertEqual(links["armops_scene_2"].find("collision/geometry/sphere").get("radius"), "0.1")
        joint = next(j for j in root.findall("joint") if j.get("name") == "armops_scene_1_joint")
        self.assertEqual(joint.find("parent").get("link"), WORLD_LINK)
        self.assertEqual(joint.find("origin").get("rpy"), "0.0 0.0 1.0")

    def test_scene_mesh_must_exist_inside_the_bundle(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            (directory / "scene").mkdir()
            (directory / "scene" / "cell.stl").write_bytes(b"solid x\nendsolid x\n")
            urdf = build_sim_urdf(GRIPPER_ARM, directory, {"tipLink": "flange", "scene": {"objects": [
                {"name": "cell", "shape": "mesh", "mesh": "scene/cell.stl", "scale": [0.001, 0.001, 0.001]}]}},
                ["j1", "j2"], {})
            mesh = ET.fromstring(urdf).find("link[@name='armops_scene_0']/collision/geometry/mesh")
            self.assertTrue(mesh.get("filename").endswith("scene/cell.stl"))
            self.assertEqual(mesh.get("scale"), "0.001 0.001 0.001")
            for bad in ("scene/missing.stl", "../../etc/passwd"):
                with self.assertRaises(UrdfError):
                    build_sim_urdf(GRIPPER_ARM, directory, {"tipLink": "flange", "scene": {"objects": [
                        {"shape": "mesh", "mesh": bad}]}}, ["j1", "j2"], {})

    def test_nulls_from_the_backend_mean_defaults(self):
        root = self.build({"scene": {"mount": None, "floor": True, "objects": [
            {"name": "t", "shape": "box", "size": [1, 1, 1], "position": [0, 0, 0], "rpy": None, "mesh": None,
             "scale": None, "color": None}]}})
        joint = next(j for j in root.findall("joint") if j.get("name") == "armops_scene_0_joint")
        self.assertEqual(joint.find("origin").get("rpy"), "0.0 0.0 0.0")

    def test_bad_scene_objects_are_rejected(self):
        for obj in ({"shape": "cone", "size": [1]}, {"shape": "box", "size": [1, 1]},
                    {"shape": "sphere", "size": [-1]}):
            with self.assertRaises(UrdfError):
                self.build({"scene": {"objects": [obj]}})

if __name__ == "__main__":
    unittest.main()
