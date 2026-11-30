import { useEffect, useRef, useState } from "react";
import * as THREE from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { STLLoader } from "three/examples/jsm/loaders/STLLoader.js";
import { ColladaLoader } from "three/examples/jsm/loaders/ColladaLoader.js";
import { OBJLoader } from "three/examples/jsm/loaders/OBJLoader.js";
import URDFLoader, { type URDFRobot } from "urdf-loader";
import { EMPTY_SCENE, tokenStore, type SceneData } from "../api";

/**
 * 3D view of a scene with (optionally) a robot model standing at the scene's
 * mount pose, driven by joint values.
 *
 * Everything robotic is Z-up (ROS); three.js is Y-up: one "world" group is
 * rotated -90° about X and holds the robot, the scene objects and the TCP
 * trail, all in world-frame metres, exactly like the simulator.
 *
 * URDF and meshes are fetched with the JWT (the default three.js loaders
 * cannot send headers) and parsed in memory. Rendering happens on change only.
 */
interface Props {
  modelId: number | null;
  jointNames?: string[];
  jointValues?: number[] | null; // radians, in jointNames order
  scene?: { id: number | null; data: SceneData } | null; // null = floor only
  trail?: number[][]; // TCP positions [x, y, z], world frame (metres)
  height?: number;
}

type Scene3D = { render: () => void; world: THREE.Group; robot?: URDFRobot; objects: THREE.Group; trail: THREE.Line;
  controls: OrbitControls };

export default function RobotViewer({ modelId, jointNames = [], jointValues = null, scene = null, trail, height = 360 }: Props) {
  const mount = useRef<HTMLDivElement>(null);
  const view = useRef<Scene3D | null>(null);
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(modelId != null);

  // --- renderer, camera, lights, robot: once per model
  useEffect(() => {
    const element = mount.current!;
    const renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true });
    renderer.setPixelRatio(window.devicePixelRatio);
    element.appendChild(renderer.domElement);

    const root = new THREE.Scene();
    const camera = new THREE.PerspectiveCamera(45, 1, 0.01, 100);
    camera.position.set(1.8, 1.5, 1.8);
    root.add(new THREE.HemisphereLight(0xffffff, 0x8899aa, 1.6));
    const sun = new THREE.DirectionalLight(0xffffff, 1.4);
    sun.position.set(2, 4, 3);
    root.add(sun);
    const grid = new THREE.GridHelper(4, 40, 0x8899aa, 0x8899aa);
    (grid.material as THREE.Material).opacity = 0.3;
    (grid.material as THREE.Material).transparent = true;
    root.add(grid);

    const world = new THREE.Group();
    world.rotation.x = -Math.PI / 2; // ROS Z-up -> three.js Y-up
    root.add(world);
    const objects = new THREE.Group();
    world.add(objects);
    const trailLine = new THREE.Line(new THREE.BufferGeometry(), new THREE.LineBasicMaterial({ color: 0xf97316 }));
    world.add(trailLine);

    const controls = new OrbitControls(camera, renderer.domElement);
    controls.target.set(0, 0.4, 0);
    const render = () => renderer.render(root, camera);
    controls.addEventListener("change", render);
    controls.update();
    view.current = { render, world, objects, trail: trailLine, controls };

    const resize = () => {
      const width = element.clientWidth || 300;
      renderer.setSize(width, height);
      camera.aspect = width / height;
      camera.updateProjectionMatrix();
      render();
    };
    const observer = new ResizeObserver(resize);
    observer.observe(element);
    resize();

    let disposed = false;
    setError("");
    setLoading(modelId != null);
    if (modelId != null) {
      loadRobot(modelId)
        .then((robot) => {
          if (disposed) return;
          world.add(robot);
          view.current!.robot = robot;
          setLoading(false);
          render();
        })
        .catch((e) => !disposed && setError(String(e.message ?? e)));
    }
    // meshes arrive asynchronously: re-render a few times while they load
    const timers = [300, 1000, 2500, 5000].map((ms) => window.setTimeout(render, ms));
    return () => {
      disposed = true;
      timers.forEach(clearTimeout);
      observer.disconnect();
      controls.dispose();
      renderer.dispose();
      element.removeChild(renderer.domElement);
      view.current = null;
    };
  }, [modelId, height]);

  // --- joints
  useEffect(() => {
    const v = view.current;
    if (!v?.robot || !jointValues) return;
    jointNames.forEach((name, i) => v.robot!.setJointValue(name, jointValues[i] ?? 0));
    v.render();
  }, [jointNames, jointValues, loading]);

  // --- scene objects and mount pose
  const data = scene?.data ?? EMPTY_SCENE;
  const sceneKey = JSON.stringify([scene?.id ?? null, data]);
  useEffect(() => {
    const v = view.current;
    if (!v) return;
    let disposed = false;
    v.objects.clear();
    if (data.floor) {
      const floor = new THREE.Mesh(new THREE.BoxGeometry(4, 4, 0.01),
        new THREE.MeshStandardMaterial({ color: 0x94a3b8, transparent: true, opacity: 0.22 }));
      floor.position.set(0, 0, -0.006);
      v.objects.add(floor);
    }
    data.objects.forEach((o) => {
      const material = new THREE.MeshStandardMaterial({
        color: o.color ?? (o.shape === "mesh" ? "#94a3b8" : "#f59e0b"), transparent: true, opacity: 0.75 });
      const place = (obj: THREE.Object3D) => {
        obj.position.set(o.position[0], o.position[1], o.position[2]);
        const [r, p, y] = o.rpy ?? [0, 0, 0];
        obj.rotation.set(r, p, y, "ZYX"); // URDF rpy = fixed-axis X, Y, Z
        v.objects.add(obj);
      };
      const size = o.size ?? [];
      if (o.shape === "box") place(new THREE.Mesh(new THREE.BoxGeometry(size[0], size[1], size[2]), material));
      if (o.shape === "sphere") place(new THREE.Mesh(new THREE.SphereGeometry(size[0], 24, 16), material));
      if (o.shape === "cylinder") {
        const geometry = new THREE.CylinderGeometry(size[0], size[0], size[1], 32);
        geometry.rotateX(Math.PI / 2); // three.js cylinders run along Y, URDF ones along Z
        place(new THREE.Mesh(geometry, material));
      }
      if (o.shape === "mesh" && o.mesh && scene?.id != null) {
        loadMesh(`/api/scenes/${scene.id}/files/`, o.mesh, material)
          .then((obj) => {
            if (disposed) return;
            const [sx, sy, sz] = o.scale ?? [1, 1, 1];
            obj.scale.set(sx, sy, sz);
            place(obj);
            v.render();
          })
          .catch((e) => !disposed && setError(String(e.message ?? e)));
      }
    });
    // the arm stands at the mount pose
    const [x, y, z, r, p, yaw] = data.mount;
    const robot = v.robot;
    if (robot) {
      robot.position.set(x, y, z);
      robot.rotation.set(r, p, yaw, "ZYX");
    }
    const marker = new THREE.AxesHelper(0.15);
    marker.position.set(x, y, z);
    marker.rotation.set(r, p, yaw, "ZYX");
    v.objects.add(marker);
    v.controls.target.set(x, z + 0.4, -y);
    v.controls.update();
    v.render();
    return () => { disposed = true; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [sceneKey, loading]);

  // --- TCP trail
  useEffect(() => {
    const v = view.current;
    if (!v) return;
    const points = (trail ?? []).map((p) => new THREE.Vector3(p[0], p[1], p[2]));
    v.trail.geometry.dispose();
    v.trail.geometry = new THREE.BufferGeometry().setFromPoints(points);
    v.render();
  }, [trail]);

  return (
    <div className="viewer" style={{ height }}>
      <div ref={mount} style={{ width: "100%", height }} />
      {loading && !error && <div className="viewer-note">載入模型中…</div>}
      {error && <div className="viewer-note error">{error}</div>}
    </div>
  );
}

const headers = () => ({ Authorization: `Bearer ${tokenStore.get() ?? ""}` });

async function loadMesh(base: string, path: string, material: THREE.Material | null): Promise<THREE.Object3D> {
  const r = await fetch(base + path, { headers: headers() });
  if (!r.ok) throw new Error(`${path}: HTTP ${r.status}`);
  if (/\.stl$/i.test(path)) {
    return new THREE.Mesh(new STLLoader().parse(await r.arrayBuffer()), material ?? new THREE.MeshPhongMaterial({ color: 0xb0b8c4 }));
  }
  if (/\.dae$/i.test(path)) {
    // textures are not fetched (they would need the token too); geometry and colours are
    return new ColladaLoader().parse(await r.text(), "").scene;
  }
  if (/\.obj$/i.test(path)) {
    const group = new OBJLoader().parse(await r.text());
    if (material) group.traverse((c) => { if ((c as THREE.Mesh).isMesh) (c as THREE.Mesh).material = material; });
    return group;
  }
  throw new Error(`unsupported mesh ${path}`);
}

async function loadRobot(modelId: number): Promise<URDFRobot> {
  const base = `/api/robot-models/${modelId}/`;
  const response = await fetch(base + "urdf", { headers: headers() });
  if (!response.ok) throw new Error(`URDF: HTTP ${response.status}`);
  const urdf = await response.text();

  const loader = new URDFLoader();
  loader.loadMeshCb = (path, _manager, material, done) => {
    loadMesh(base + "files/", path, material)
      .then((obj) => done(obj))
      .catch((e) => done(null as never, e));
  };
  return loader.parse(urdf);
}
