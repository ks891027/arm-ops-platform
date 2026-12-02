"""URDF parsing and rewriting, standard library only (unit-testable without ROS).

The runtime receives a URDF whose mesh filenames are already package-relative
(the backend normalised them on upload), plus the user's parameters. This
module turns that into the URDF that MoveIt and ros2_control will run:

* mesh paths become file:// URLs into the extracted model directory,
* vendor <ros2_control> blocks are replaced by mock hardware,
* a world link becomes the new root: the arm hangs below it at the scene's
  mount pose, and the scene (floor, boxes, cylinders, spheres, meshes) is
  attached to it with fixed joints. Poses typed by the user and the TCP
  reported back are in this world (scene) frame, so the same program can be
  tried on different arms placed in the same scene.
"""

from __future__ import annotations

import math
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path

TCP_LINK = "armops_tcp"
WORLD_LINK = "armops_world"
FLOOR_LINK = "armops_floor"
SCENE_PREFIX = "armops_scene_"
SHAPES = {"box": 3, "cylinder": 2, "sphere": 1, "mesh": 0}  # shape -> number of size values
MOVABLE_TYPES = {"revolute", "continuous", "prismatic"}


class UrdfError(ValueError):
    """The URDF cannot be used (no root, broken chain, missing joint...)."""


@dataclass
class Joint:
    name: str
    type: str
    parent: str
    child: str
    lower: float | None = None
    upper: float | None = None
    velocity: float | None = None
    mimic: str | None = None

    @property
    def movable(self) -> bool:
        return self.type in MOVABLE_TYPES and self.mimic is None


@dataclass
class UrdfModel:
    name: str
    links: list[str]
    joints: dict[str, Joint]  # by joint name
    collision_links: set[str] = field(default_factory=set)

    # ------------------------------------------------------------------ parsing

    @classmethod
    def parse(cls, xml_text: str) -> "UrdfModel":
        try:
            root = ET.fromstring(xml_text)
        except ET.ParseError as exc:
            raise UrdfError(f"URDF is not valid XML: {exc}") from exc
        if root.tag != "robot":
            raise UrdfError("URDF root element must be <robot>")

        links = [link.get("name") for link in root.findall("link")]
        collision_links = {link.get("name") for link in root.findall("link") if link.find("collision") is not None}
        joints: dict[str, Joint] = {}
        for j in root.findall("joint"):
            limit = j.find("limit")
            mimic = j.find("mimic")
            parent, child = j.find("parent"), j.find("child")
            if parent is None or child is None:
                raise UrdfError(f"joint {j.get('name')!r} needs both <parent> and <child>")
            joints[j.get("name")] = Joint(
                name=j.get("name"),
                type=j.get("type"),
                parent=parent.get("link"),
                child=child.get("link"),
                lower=_float(limit, "lower"),
                upper=_float(limit, "upper"),
                velocity=_float(limit, "velocity"),
                mimic=mimic.get("joint") if mimic is not None else None,
            )
        model = cls(root.get("name") or "robot", links, joints, collision_links)
        model._check_tree()
        return model

    def _check_tree(self) -> None:
        """Reject anything that is not a single tree. chain() and guess_tip() walk
        parent and child links and would loop forever on a cycle."""
        root = self.root_link()
        parent_of: dict[str, str] = {}
        children: dict[str, list[str]] = {}
        for j in self.joints.values():
            for end in (j.parent, j.child):
                if end not in self.links:
                    raise UrdfError(f"joint {j.name!r} refers to unknown link {end!r}")
            if j.child in parent_of:
                raise UrdfError(f"link {j.child!r} has two parent joints: {parent_of[j.child]!r} and {j.name!r}")
            parent_of[j.child] = j.name
            children.setdefault(j.parent, []).append(j.child)
        reached, todo = {root}, [root]
        while todo:
            for child in children.get(todo.pop(), []):
                if child not in reached:
                    reached.add(child)
                    todo.append(child)
        detached = [link for link in self.links if link not in reached]
        if detached:
            raise UrdfError(f"links not connected to root {root!r} (joint cycle?): {detached}")

    # ------------------------------------------------------------------ queries

    def root_link(self) -> str:
        children = {j.child for j in self.joints.values()}
        roots = [link for link in self.links if link not in children]
        if len(roots) != 1:
            raise UrdfError(f"URDF must have exactly one root link, found {roots or 'none'}")
        return roots[0]

    def chain(self, base_link: str, tip_link: str) -> list[Joint]:
        """Joints from base_link down to tip_link (all types), in order."""
        if base_link not in self.links:
            raise UrdfError(f"base link {base_link!r} is not in the URDF")
        if tip_link not in self.links:
            raise UrdfError(f"tip link {tip_link!r} is not in the URDF")
        parent_joint = {j.child: j for j in self.joints.values()}
        path: list[Joint] = []
        link = tip_link
        while link != base_link:
            joint = parent_joint.get(link)
            if joint is None:
                raise UrdfError(f"{tip_link!r} is not below {base_link!r} in the kinematic tree")
            path.append(joint)
            link = joint.parent
        return list(reversed(path))

    def arm_joints(self, base_link: str, tip_link: str) -> list[Joint]:
        joints = [j for j in self.chain(base_link, tip_link) if j.movable]
        if not joints:
            raise UrdfError(f"no movable joint between {base_link!r} and {tip_link!r}")
        return joints

    def movable_joints(self) -> list[Joint]:
        return [j for j in self.joints.values() if j.movable]

    def guess_tip(self, base_link: str) -> str:
        """Follow the only branch that still has movable joints, stop where the tree
        splits (gripper fingers), then follow a single fixed chain (flange -> tool0)."""
        children: dict[str, list[Joint]] = {}
        for j in self.joints.values():
            children.setdefault(j.parent, []).append(j)

        def moves(j: Joint) -> bool:
            return j.type != "fixed"   # mimic fingers count: they still split the tree

        def has_movable_below(link: str) -> bool:
            return any(moves(j) or has_movable_below(j.child) for j in children.get(link, []))

        link = base_link
        while True:
            kids = children.get(link, [])
            moving = [j for j in kids if moves(j) or has_movable_below(j.child)]
            if len(moving) == 1:
                link = moving[0].child
            elif not moving and len(kids) == 1:
                link = kids[0].child
            else:
                return link

    def disabled_collision_pairs(self, extra_rigid_links: list[str] = ()) -> list[tuple[str, str, str]]:
        """Pairs that can never meaningfully collide: links joined by a joint
        ("Adjacent") and links welded together through fixed joints ("Rigid").

        Deliberately NOT included: pairs that merely never collided in random
        sampling (MoveIt Setup Assistant's "Never"). Disabling those can hide
        real self-collisions; they are reported as warnings instead.
        """
        pairs: dict[tuple[str, str], str] = {}

        def add(a: str, b: str, reason: str) -> None:
            if a != b:
                pairs.setdefault(tuple(sorted((a, b))), reason)

        for j in self.joints.values():
            add(j.parent, j.child, "Adjacent")

        # rigid groups: union-find over fixed joints
        group = {link: link for link in self.links + list(extra_rigid_links)}

        def find(x: str) -> str:
            while group[x] != x:
                group[x] = group[group[x]]
                x = group[x]
            return x

        for j in self.joints.values():
            if j.type == "fixed":
                group[find(j.parent)] = find(j.child)
        members: dict[str, list[str]] = {}
        for link in group:
            members.setdefault(find(link), []).append(link)
        for links in members.values():
            for i, a in enumerate(links):
                for b in links[i + 1:]:
                    add(a, b, "Rigid")
        return [(a, b, reason) for (a, b), reason in sorted(pairs.items())]


def _float(element, attr: str) -> float | None:
    if element is None or element.get(attr) is None:
        return None
    return float(element.get(attr))


# ---------------------------------------------------------------------- rewriting

def build_sim_urdf(xml_text: str, model_dir: Path, params: dict, arm_joint_names: list[str],
                   initial_positions: dict[str, float]) -> str:
    """Return the URDF the simulator runs (see module docstring)."""
    root = ET.fromstring(xml_text)

    # 1. meshes -> absolute file:// paths inside the extracted model
    for mesh in root.iter("mesh"):
        filename = mesh.get("filename", "")
        if "://" not in filename:
            mesh.set("filename", (model_dir / filename).resolve().as_uri())

    # 2. drop vendor ros2_control / gazebo blocks, add mock hardware for every movable joint
    for tag in ("ros2_control", "gazebo", "transmission"):
        for element in root.findall(tag):
            root.remove(element)
    model = UrdfModel.parse(ET.tostring(root, encoding="unicode"))
    control = ET.SubElement(root, "ros2_control", name="ArmOpsMockSystem", type="system")
    hardware = ET.SubElement(control, "hardware")
    ET.SubElement(hardware, "plugin").text = "mock_components/GenericSystem"
    for joint in model.movable_joints():
        element = ET.SubElement(control, "joint", name=joint.name)
        ET.SubElement(element, "command_interface", name="position")
        state = ET.SubElement(element, "state_interface", name="position")
        ET.SubElement(state, "param", name="initial_value").text = repr(initial_positions.get(joint.name, 0.0))
        ET.SubElement(element, "state_interface", name="velocity")

    # 3. TCP frame
    tip = params["tipLink"]
    xyz, rpy = _split6(params.get("tcpOffset"))
    ET.SubElement(root, "link", name=TCP_LINK)
    tcp_joint = ET.SubElement(root, "joint", name=f"{TCP_LINK}_joint", type="fixed")
    ET.SubElement(tcp_joint, "parent", link=tip)
    ET.SubElement(tcp_joint, "child", link=TCP_LINK)
    ET.SubElement(tcp_joint, "origin", xyz=_vec(xyz), rpy=_vec(rpy))

    # 4. world root: arm at the mount pose, scene geometry as fixed links. Everything
    #    rigidly attached to the world is "Rigid" against the arm base (never checked)
    #    but collides with the moving links.
    base = model.root_link()
    scene = scene_of(params)
    ET.SubElement(root, "link", name=WORLD_LINK)
    mount_xyz, mount_rpy = _split6(scene.get("mount"), "scene mount")  # None -> origin
    mount = ET.SubElement(root, "joint", name=f"{WORLD_LINK}_to_{base}", type="fixed")
    ET.SubElement(mount, "parent", link=WORLD_LINK)
    ET.SubElement(mount, "child", link=base)
    ET.SubElement(mount, "origin", xyz=_vec(mount_xyz), rpy=_vec(mount_rpy))
    for item in scene_objects(scene, model_dir):
        _add_scene_link(root, item)
    return ET.tostring(root, encoding="unicode")


def scene_of(params: dict) -> dict:
    """The scene from the parameters; older bundles had floor/obstacles on the model."""
    if isinstance(params.get("scene"), dict):
        return params["scene"]
    return {
        "floor": params.get("floor", True),
        "objects": [{"name": o.get("name") or f"obstacle {i + 1}", "shape": "box", "size": o["size"],
                     "position": o["position"]} for i, o in enumerate(params.get("obstacles") or [])],
    }


def scene_objects(scene: dict, model_dir: Path) -> list[dict]:
    """Validated scene geometry, in the world frame, ready to become URDF links."""
    items = []
    if scene.get("floor", True):
        # top surface 1 mm below z = 0 of the world
        items.append({"link": FLOOR_LINK, "shape": "box", "size": [4.0, 4.0, 0.02],
                      "position": [0.0, 0.0, -0.011], "rpy": [0.0, 0.0, 0.0]})
    for i, obj in enumerate(scene.get("objects") or []):
        label = obj.get("name") or f"object {i + 1}"
        shape = obj.get("shape") or "box"
        if shape not in SHAPES:
            raise UrdfError(f"scene object {label!r}: shape must be one of {', '.join(SHAPES)}")
        item = {"link": f"{SCENE_PREFIX}{i}", "label": label, "shape": shape,
                "position": _floats(obj.get("position") or [0, 0, 0], 3, label, "position"),
                "rpy": _floats(obj.get("rpy") or [0, 0, 0], 3, label, "rpy")}
        if shape == "mesh":
            relative = str(obj.get("mesh") or "")
            path = (model_dir / relative).resolve()
            if not relative or not path.is_relative_to(model_dir.resolve()) or not path.is_file():
                raise UrdfError(f"scene object {label!r}: mesh file {relative!r} is missing")
            item["uri"] = path.as_uri()
            item["scale"] = _floats(obj.get("scale") or [1, 1, 1], 3, label, "scale")
        else:
            item["size"] = _floats(obj.get("size"), SHAPES[shape], label, "size")
            if any(v <= 0 for v in item["size"]):
                raise UrdfError(f"scene object {label!r}: size must be positive")
        items.append(item)
    return items


def _add_scene_link(root, item: dict) -> None:
    link = ET.SubElement(root, "link", name=item["link"])
    for tag in ("visual", "collision"):
        element = ET.SubElement(link, tag)
        ET.SubElement(element, "origin", xyz="0 0 0", rpy="0 0 0")
        geometry = ET.SubElement(element, "geometry")
        shape, size = item["shape"], item.get("size")
        if shape == "box":
            ET.SubElement(geometry, "box", size=_vec(size))
        elif shape == "cylinder":
            ET.SubElement(geometry, "cylinder", radius=repr(size[0]), length=repr(size[1]))
        elif shape == "sphere":
            ET.SubElement(geometry, "sphere", radius=repr(size[0]))
        else:
            ET.SubElement(geometry, "mesh", filename=item["uri"], scale=_vec(item["scale"]))
    joint = ET.SubElement(root, "joint", name=f"{item['link']}_joint", type="fixed")
    ET.SubElement(joint, "parent", link=WORLD_LINK)
    ET.SubElement(joint, "child", link=item["link"])
    ET.SubElement(joint, "origin", xyz=_vec(item["position"]), rpy=_vec(item["rpy"]))


def _floats(values, count: int, label: str, what: str) -> list[float]:
    try:
        result = [float(v) for v in values]
    except (TypeError, ValueError) as exc:
        raise UrdfError(f"scene object {label!r}: {what} must be numbers") from exc
    if len(result) != count:
        raise UrdfError(f"scene object {label!r}: {what} needs {count} values")
    return result


def _split6(values, what: str = "tcpOffset") -> tuple[list[float], list[float]]:
    values = list(values or [0, 0, 0, 0, 0, 0])
    if len(values) != 6:
        raise UrdfError(f"{what} must have 6 values: x y z roll pitch yaw")
    return [float(v) for v in values[:3]], [float(v) for v in values[3:]]


def _vec(values) -> str:
    return " ".join(repr(float(v)) for v in values)


def clamp_to_limits(joint: Joint, value: float) -> float:
    if joint.type == "continuous" or joint.lower is None or joint.upper is None:
        return value
    return min(max(value, joint.lower), joint.upper)


def degrees(values: list[float]) -> list[float]:
    return [round(math.degrees(v), 2) for v in values]
