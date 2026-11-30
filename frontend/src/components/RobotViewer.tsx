import { useEffect, useRef, useState } from "react";
import * as THREE from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { STLLoader } from "three/examples/jsm/loaders/STLLoader.js";
import { ColladaLoader } from "three/examples/jsm/loaders/ColladaLoader.js";
import { OBJLoader } from "three/examples/jsm/loaders/OBJLoader.js";
import URDFLoader, { type URDFRobot } from "urdf-loader";
import { tokenStore, type SimParams } from "../api";

/**
 * 3D view of a robot model, driven by joint values.
 *
 * The URDF comes from /api/robot-models/{id}/urdf with mesh paths relative to
 * /api/robot-models/{id}/files/. Meshes are fetched with the JWT (the default
 * three.js loaders cannot send headers), then parsed in memory.
 *
 * ROS is Z-up and three.js is Y-up: the robot is rotated -90° about X, and
 * floor / obstacles / TCP trail are children of the robot so they share its frame.
 * Rendering happens only when something changed (joints, camera), not every frame.
 */
interface Props {
  modelId: number;
  jointNames: string[];
  jointValues: number[] | null; // radians, in jointNames order
  params?: Pick<SimParams, "floor" | "obstacles"> | null;
  trail?: number[][]; // TCP positions [x, y, z] in metres, base frame
  height?: number;
}

export default function RobotViewer({ modelId, jointNames, jointValues, params, trail, height = 360 }: Props) {
  const mount = useRef<HTMLDivElement>(null);
  const scene = useRef<{ render: () => void; robot?: URDFRobot; extras: THREE.Group; trail: THREE.Line } | null>(null);
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(true);

  // --- scene setup, once per model
  useEffect(() => {
    const element = mount.current!;
    const renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true });
    renderer.setPixelRatio(window.devicePixelRatio);
    element.appendChild(renderer.domElement);

    const world = new THREE.Scene();
    const camera = new THREE.PerspectiveCamera(45, 1, 0.01, 50);
    camera.position.set(1.4, 1.1, 1.4);
    world.add(new THREE.HemisphereLight(0xffffff, 0x8899aa, 1.6));
    const sun = new THREE.DirectionalLight(0xffffff, 1.4);
    sun.position.set(2, 4, 3);
    world.add(sun);
    const grid = new THREE.GridHelper(2, 20, 0x8899aa, 0x8899aa);
    (grid.material as THREE.Material).opacity = 0.35;
    (grid.material as THREE.Material).transparent = true;
    world.add(grid);

    const controls = new OrbitControls(camera, renderer.domElement);
    controls.target.set(0, 0.35, 0);
    const render = () => renderer.render(world, camera);
    controls.addEventListener("change", render);
    controls.update();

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

    // base-frame helpers: floor, obstacles, TCP trail (re-parented under the robot once loaded)
    const extras = new THREE.Group();
    extras.rotation.x = -Math.PI / 2;
    world.add(extras);
    const trailLine = new THREE.Line(new THREE.BufferGeometry(), new THREE.LineBasicMaterial({ color: 0xf97316 }));
    extras.add(trailLine);
    scene.current = { render, extras, trail: trailLine };

    let disposed = false;
    setLoading(true);
    setError("");
    loadRobot(modelId)
      .then((robot) => {
        if (disposed) return;
        robot.rotation.x = -Math.PI / 2; // ROS Z-up -> three.js Y-up
        world.add(robot);
        scene.current!.robot = robot;
        setLoading(false);
        render();
      })
      .catch((e) => !disposed && setError(String(e.message ?? e)));

    // meshes arrive asynchronously: re-render a few times while they load
    const timers = [300, 1000, 2500].map((ms) => window.setTimeout(render, ms));
    return () => {
      disposed = true;
      timers.forEach(clearTimeout);
      observer.disconnect();
      controls.dispose();
      renderer.dispose();
      element.removeChild(renderer.domElement);
      scene.current = null;
    };
  }, [modelId, height]);

  // --- joints
  useEffect(() => {
    const s = scene.current;
    if (!s?.robot || !jointValues) return;
    jointNames.forEach((name, i) => s.robot!.setJointValue(name, jointValues[i] ?? 0));
    s.render();
  }, [jointNames, jointValues, loading]);

  // --- floor and obstacles
  useEffect(() => {
    const s = scene.current;
    if (!s) return;
    s.extras.children.filter((c) => c !== s.trail).forEach((c) => s.extras.remove(c));
    if (params?.floor) {
      const floor = new THREE.Mesh(new THREE.BoxGeometry(1.6, 1.6, 0.01),
        new THREE.MeshStandardMaterial({ color: 0x94a3b8, transparent: true, opacity: 0.25 }));
      floor.position.set(0, 0, -0.006);
      s.extras.add(floor);
    }
    for (const box of params?.obstacles ?? []) {
      const mesh = new THREE.Mesh(new THREE.BoxGeometry(box.size[0], box.size[1], box.size[2]),
        new THREE.MeshStandardMaterial({ color: 0xef4444, transparent: true, opacity: 0.45 }));
      mesh.position.set(box.position[0], box.position[1], box.position[2]);
      s.extras.add(mesh);
    }
    s.render();
  }, [params, loading]);

  // --- TCP trail
  useEffect(() => {
    const s = scene.current;
    if (!s) return;
    const points = (trail ?? []).map((p) => new THREE.Vector3(p[0], p[1], p[2]));
    s.trail.geometry.dispose();
    s.trail.geometry = new THREE.BufferGeometry().setFromPoints(points);
    s.render();
  }, [trail]);

  return (
    <div className="viewer" style={{ height }}>
      <div ref={mount} style={{ width: "100%", height }} />
      {loading && !error && <div className="viewer-note">載入模型中…</div>}
      {error && <div className="viewer-note error">{error}</div>}
    </div>
  );
}

async function loadRobot(modelId: number): Promise<URDFRobot> {
  const base = `/api/robot-models/${modelId}/`;
  const headers = { Authorization: `Bearer ${tokenStore.get() ?? ""}` };
  const response = await fetch(base + "urdf", { headers });
  if (!response.ok) throw new Error(`URDF: HTTP ${response.status}`);
  const urdf = await response.text();

  const loader = new URDFLoader();
  loader.loadMeshCb = (path, _manager, material, done) => {
    fetch(base + "files/" + path, { headers })
      .then(async (r) => {
        if (!r.ok) throw new Error(`${path}: HTTP ${r.status}`);
        if (/\.stl$/i.test(path)) {
          const geometry = new STLLoader().parse(await r.arrayBuffer());
          done(new THREE.Mesh(geometry, material ?? new THREE.MeshPhongMaterial({ color: 0xb0b8c4 })));
        } else if (/\.dae$/i.test(path)) {
          // textures are not fetched (they would need the token too); geometry and colours are
          done(new ColladaLoader().parse(await r.text(), "").scene);
        } else if (/\.obj$/i.test(path)) {
          const group = new OBJLoader().parse(await r.text());
          if (material) group.traverse((c) => { if ((c as THREE.Mesh).isMesh) (c as THREE.Mesh).material = material; });
          done(group);
        } else {
          done(null as never, new Error(`unsupported mesh ${path}`));
        }
      })
      .catch((e) => done(null as never, e));
  };
  return loader.parse(urdf);
}
