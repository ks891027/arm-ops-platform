"""Open-source sample arms, packaged as upload-ready zips.

The descriptions come from ROS packages installed in the image (apt), so the
repository does not carry any vendor meshes. A sample zip looks exactly like
what a user would upload: robot.urdf (xacro already expanded), the meshes it
uses at package-relative paths, and a robot.yaml with sensible parameters.

    GET /api/samples              -> list
    GET /api/samples/<id>.zip     -> the package
"""

from __future__ import annotations

import io
import json
import re
import subprocess
import threading
import xml.etree.ElementTree as ET
import zipfile
from http import HTTPStatus
from pathlib import Path

from .bridge import RequestError

HERE = Path(__file__).resolve().parent
DEG = 3.141592653589793 / 180

# id -> how to get the URDF + the parameters a user would otherwise type in
SAMPLES: dict[str, dict] = {
    "demo-6dof": {
        "name": "Demo 6-DOF arm", "vendor": "Arm Ops (simple shapes, no meshes)",
        "directory": "samples/demo-6dof",
    },
    "ur5e": {
        "name": "Universal Robots UR5e", "vendor": "Universal Robots", "package": "ur_description",
        "xacro": ("urdf/ur.urdf.xacro", ["ur_type:=ur5e", "name:=ur5e"]),
        "robot": {"tip_link": "tool0", "home_pose": [0, -90 * DEG, 90 * DEG, -90 * DEG, -90 * DEG, 0]},
    },
    "ur10e": {
        "name": "Universal Robots UR10e", "vendor": "Universal Robots", "package": "ur_description",
        "xacro": ("urdf/ur.urdf.xacro", ["ur_type:=ur10e", "name:=ur10e"]),
        "robot": {"tip_link": "tool0", "home_pose": [0, -90 * DEG, 90 * DEG, -90 * DEG, -90 * DEG, 0]},
    },
    "kinova-gen3": {
        "name": "Kinova Gen3 (7 axes)", "vendor": "Kinova", "package": "kortex_description",
        "xacro": ("robots/gen3.xacro", ["dof:=7"]),
        "robot": {"tip_link": "tool_frame",
                  "home_pose": [0, 15 * DEG, 180 * DEG, -130 * DEG, 0, 55 * DEG, 90 * DEG]},
    },
    "panda": {
        "name": "Franka Emika Panda (7 axes)", "vendor": "Franka Emika", "package": "moveit_resources_panda_description",
        "urdf": "urdf/panda.urdf",
        "robot": {"tip_link": "panda_hand", "tcp_offset": [0, 0, 0.1034, 0, 0, 0],
                  "home_pose": [0, -45 * DEG, 0, -135 * DEG, 0, 90 * DEG, 45 * DEG],
                  "allowed_collisions": [["panda_leftfinger", "panda_rightfinger"]]},
    },
    "fanuc-m10ia": {
        "name": "FANUC M-10iA", "vendor": "FANUC", "package": "moveit_resources_fanuc_description",
        "urdf": "urdf/fanuc.urdf",
        "robot": {"tip_link": "tool0", "home_pose": [0, 0, 0, 0, -90 * DEG, 0]},
    },
    "pilz-prbt": {
        "name": "Pilz PRBT", "vendor": "Pilz", "package": "moveit_resources_prbt_support",
        "xacro": ("urdf/prbt.xacro", []),
        "robot": {"tip_link": "prbt_tcp", "home_pose": [0, 30 * DEG, -90 * DEG, 0, -60 * DEG, 0]},
    },
}

_cache: dict[str, bytes] = {}
_lock = threading.Lock()


def share_dir(package: str) -> Path:
    from ament_index_python.packages import get_package_share_directory  # ROS only

    return Path(get_package_share_directory(package))


def available() -> list[dict]:
    result = []
    for sample_id, sample in SAMPLES.items():
        entry = {"id": sample_id, "name": sample["name"], "vendor": sample["vendor"]}
        try:
            if "package" in sample:
                directory = share_dir(sample["package"])
                entry["package"] = sample["package"]
                entry["license"] = _license(directory / "package.xml")
            else:
                entry["license"] = "part of this project"
        except Exception:  # noqa: BLE001 - package not installed: not offered
            continue
        result.append(entry)
    return result


def package_zip(sample_id: str) -> bytes:
    sample_id = sample_id.removesuffix(".zip")
    if sample_id not in SAMPLES:
        raise RequestError(HTTPStatus.NOT_FOUND, f"no sample {sample_id!r}")
    with _lock:
        if sample_id not in _cache:
            _cache[sample_id] = _build(SAMPLES[sample_id])
        return _cache[sample_id]


def _build(sample: dict) -> bytes:
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zf:
        if "directory" in sample:
            directory = HERE.parent / sample["directory"]
            for path in sorted(directory.rglob("*")):
                if path.is_file():
                    zf.write(path, path.relative_to(directory).as_posix())
        else:
            _add_package_files(zf, sample)
    return out.getvalue()


def _add_package_files(zf: zipfile.ZipFile, sample: dict) -> None:
    package = sample["package"]
    root = share_dir(package)
    if "xacro" in sample:
        relative, args = sample["xacro"]
        urdf = subprocess.run(["xacro", str(root / relative), *args], check=True, capture_output=True,
                              text=True, timeout=60).stdout
    else:
        urdf = (root / sample["urdf"]).read_text()
    urdf, files = localize_meshes(urdf, share_dir)
    zf.writestr("robot.urdf", urdf)
    for zip_path, source in sorted(files.items()):
        zf.write(source, zip_path)
    robot = {"urdf": "robot.urdf", **sample.get("robot", {})}
    # JSON is valid YAML
    zf.writestr("robot.yaml", "# generated from the ROS package " + package + "\n" + json.dumps(robot, indent=2))
    zf.writestr("SOURCE.txt", f"{sample['name']}\nROS package: {package}\nLicense: "
                              f"{_license(root / 'package.xml')}\n")


def localize_meshes(urdf: str, resolve_package) -> tuple[str, dict[str, Path]]:
    """package:// and file:// mesh paths -> paths inside the zip; returns the files to copy.

    DAE meshes may reference textures next to them; those are copied too.
    """
    root = ET.fromstring(urdf)
    files: dict[str, Path] = {}
    for mesh in root.iter("mesh"):
        filename = mesh.get("filename", "")
        if filename.startswith("package://"):
            package, _, rest = filename[len("package://"):].partition("/")
            source = resolve_package(package) / rest
            zip_path = f"{package}/{rest}"
        elif filename.startswith("file://"):
            source = Path(filename[len("file://"):])
            zip_path = "meshes/" + source.name
        else:
            continue
        if not source.is_file():
            continue  # the backend reports it as a missing mesh
        files[zip_path] = source
        mesh.set("filename", zip_path)
        if source.suffix.lower() == ".dae":
            for texture in re.findall(r"<init_from>([^<]+\.(?:png|jpe?g|tga|bmp))</init_from>", source.read_text(errors="ignore")):
                texture_source = (source.parent / texture).resolve()
                if texture_source.is_file() and texture_source.is_relative_to(source.parent):
                    files[str(Path(zip_path).parent / texture)] = texture_source
    return ET.tostring(root, encoding="unicode"), files


def _license(package_xml: Path) -> str:
    match = re.search(r"<license[^>]*>([^<]*)</license>", package_xml.read_text())
    return match.group(1).strip() if match else "see package.xml"
