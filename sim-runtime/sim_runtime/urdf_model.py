"""URDF parsing and rewriting, standard library only (unit-testable without ROS).

The runtime receives a URDF whose mesh filenames are already package-relative
(the backend normalised them on upload), plus the user's parameters. This
module turns that into the URDF that MoveIt and ros2_control will run:

* mesh paths become file:// URLs into the extracted model directory,
* vendor <ros2_control> blocks are replaced by mock hardware,
* a TCP link and static scene geometry (floor, obstacles) are added as fixed links.
"""

from __future__ import annotations

import math
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path

TCP_LINK = "armops_tcp"
FLOOR_LINK = "armops_floor"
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
            joints[j.get("name")] = Joint(
                name=j.get("name"),
                type=j.get("type"),
                parent=j.find("parent").get("link"),
                child=j.find("child").get("link"),
                lower=_float(limit, "lower"),
                upper=_float(limit, "upper"),
                velocity=_float(limit, "velocity"),
                mimic=mimic.get("joint") if mimic is not None else None,
            )
        model = cls(root.get("name") or "robot", links, joints, collision_links)
        model.root_link()  # validates there is exactly one root
        return model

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

    # 4. static scene geometry as fixed links on the root: collides with moving links,
    #    and is automatically "Rigid" (never checked) against the base.
    base = model.root_link()
    for box in scene_boxes(params):
        _add_box_link(root, base, box["name"], box["size"], box["position"])
    return ET.tostring(root, encoding="unicode")


def scene_boxes(params: dict) -> list[dict]:
    boxes = []
    if params.get("floor", True):
        # top surface 1 mm below z = 0 of the root link
        boxes.append({"name": FLOOR_LINK, "size": [3.0, 3.0, 0.02], "position": [0.0, 0.0, -0.011]})
    for i, obstacle in enumerate(params.get("obstacles") or []):
        boxes.append({
            "name": f"armops_obstacle_{i}",
            "size": [float(v) for v in obstacle["size"]],
            "position": [float(v) for v in obstacle["position"]],
        })
    return boxes


def _add_box_link(root, parent: str, name: str, size, position) -> None:
    link = ET.SubElement(root, "link", name=name)
    collision = ET.SubElement(link, "collision")
    ET.SubElement(collision, "origin", xyz="0 0 0", rpy="0 0 0")
    geometry = ET.SubElement(collision, "geometry")
    ET.SubElement(geometry, "box", size=_vec(size))
    joint = ET.SubElement(root, "joint", name=f"{name}_joint", type="fixed")
    ET.SubElement(joint, "parent", link=parent)
    ET.SubElement(joint, "child", link=name)
    ET.SubElement(joint, "origin", xyz=_vec(position), rpy="0 0 0")


def _split6(values) -> tuple[list[float], list[float]]:
    values = list(values or [0, 0, 0, 0, 0, 0])
    if len(values) != 6:
        raise UrdfError("tcpOffset must have 6 values: x y z roll pitch yaw")
    return [float(v) for v in values[:3]], [float(v) for v in values[3:]]


def _vec(values) -> str:
    return " ".join(repr(float(v)) for v in values)


def clamp_to_limits(joint: Joint, value: float) -> float:
    if joint.type == "continuous" or joint.lower is None or joint.upper is None:
        return value
    return min(max(value, joint.lower), joint.upper)


def degrees(values: list[float]) -> list[float]:
    return [round(math.degrees(v), 2) for v in values]
