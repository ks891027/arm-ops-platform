import { useEffect, useState } from "react";
import { api, can, deg, EMPTY_SCENE, mm, rad, type RobotModel, type Scene, type SceneData, type SceneObject, type Shape, type User } from "../api";
import RobotViewer from "../components/RobotViewer";

const SIZE_LABELS: Record<Shape, string[]> = {
  box: ["長 X", "寬 Y", "高 Z"], cylinder: ["半徑", "長度"], sphere: ["半徑"], mesh: [],
};
const DEFAULT_SIZE: Record<Shape, number[] | null> = {
  box: [0.4, 0.4, 0.4], cylinder: [0.1, 0.5], sphere: [0.1], mesh: null,
};
const SHAPE_TEXT: Record<Shape, string> = { box: "方塊", cylinder: "圓柱", sphere: "球", mesh: "匯入模型" };

/**
 * Scenes: the environment shared by all arms (floor, tables, fixtures, CAD
 * meshes) and where the arm stands. Pick a scene on an arm's page or when
 * running a task, to see whether different arms can do the same job.
 */
export default function ScenesPage({ user }: { user: User }) {
  const [scenes, setScenes] = useState<Scene[]>([]);
  const [open, setOpen] = useState<number | null>(null);
  const [error, setError] = useState("");
  const load = () => api<Scene[]>("/api/scenes").then(setScenes).catch((e) => setError(e.message));
  useEffect(() => { void load(); }, []);

  async function create() {
    const name = prompt("場景名稱", `場景 ${scenes.length + 1}`);
    if (!name) return;
    try {
      const scene = await api<Scene>("/api/scenes", { method: "POST", json: { name, data: EMPTY_SCENE } });
      await load();
      setOpen(scene.id);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  const scene = scenes.find((s) => s.id === open);
  if (scene) {
    return <SceneEditor key={scene.id} user={user} scene={scene} onBack={() => { setOpen(null); void load(); }}
      onSaved={(s) => setScenes((all) => all.map((x) => (x.id === s.id ? s : x)))} />;
  }
  return (
    <section>
      <div className="card row">
        <div>
          <h3 style={{ margin: 0 }}>場景</h3>
          <span className="muted">手臂工作的環境：桌子、治具、障礙物、匯入的 CAD 模型，以及手臂裝在哪裡。所有手臂共用，方便比較。</span>
        </div>
        {can.operate(user) && <button className="primary" onClick={() => void create()}>＋ 新增場景</button>}
      </div>
      {error && <p className="error">{error}</p>}
      <div className="grid">
        {scenes.map((s) => (
          <div key={s.id} className="card clickable" onClick={() => setOpen(s.id)}>
            <h3>{s.name}</h3>
            {s.description && <p className="muted">{s.description}</p>}
            <p className="muted small">{s.data.objects.length} 個物件 · 手臂裝在 ({s.data.mount.slice(0, 3).map(mm).join(", ")}) mm
              {s.data.floor ? " · 有地板" : ""}</p>
          </div>
        ))}
        {scenes.length === 0 && <p className="muted">還沒有場景。沒有場景時，手臂站在原點，只有地板。</p>}
      </div>
    </section>
  );
}

function SceneEditor({ user, scene, onBack, onSaved }: { user: User; scene: Scene; onBack: () => void; onSaved: (s: Scene) => void }) {
  const editable = can.operate(user);
  const [name, setName] = useState(scene.name);
  const [description, setDescription] = useState(scene.description ?? "");
  const [data, setData] = useState<SceneData>(scene.data);
  const [files, setFiles] = useState(scene.files);
  const [models, setModels] = useState<RobotModel[]>([]);
  const [preview, setPreview] = useState<number | null>(null);
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");

  useEffect(() => {
    api<RobotModel[]>("/api/robot-models").then((ms) => { setModels(ms); if (ms.length) setPreview(ms[0].id); }).catch(() => {});
  }, []);
  const previewModel = models.find((m) => m.id === preview) ?? null;

  const setObject = (i: number, patch: Partial<SceneObject>) =>
    setData({ ...data, objects: data.objects.map((o, k) => (k === i ? { ...o, ...patch } : o)) });
  const add = (shape: Shape) => setData({ ...data, objects: [...data.objects, {
    name: `${SHAPE_TEXT[shape]} ${data.objects.length + 1}`, shape, size: DEFAULT_SIZE[shape],
    position: [0.6, 0, shape === "mesh" ? 0 : 0.2], rpy: [0, 0, 0],
    mesh: shape === "mesh" ? files[0]?.name ?? null : null, scale: shape === "mesh" ? [0.001, 0.001, 0.001] : null, color: null,
  }] });

  async function save() {
    setError("");
    setMessage("");
    try {
      const saved = await api<Scene>(`/api/scenes/${scene.id}`, { method: "PUT", json: { name, description, data } });
      onSaved(saved);
      setMessage("已儲存。正在用這個場景的模擬手臂，要重新載入（手臂頁的「重新載入」）才會套用。");
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function upload(file: File) {
    setError("");
    const form = new FormData();
    form.append("file", file);
    try {
      const saved = await api<Scene>(`/api/scenes/${scene.id}/files`, { method: "POST", body: form });
      setFiles(saved.files);
      setMessage(`${file.name} 已上傳，可以加一個「匯入模型」物件使用它。`);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function remove() {
    if (!confirm(`刪除場景 ${scene.name}？`)) return;
    try {
      await api(`/api/scenes/${scene.id}`, { method: "DELETE" });
      onBack();
    } catch (e) {
      setError((e as Error).message);
    }
  }

  const num = (v: number) => (Number.isFinite(v) ? v : 0);

  return (
    <section>
      <div className="card row">
        <div className="row" style={{ justifyContent: "flex-start" }}>
          <button onClick={onBack}>← 所有場景</button>
          <input value={name} onChange={(e) => setName(e.target.value)} disabled={!editable} maxLength={100} />
          <input value={description} onChange={(e) => setDescription(e.target.value)} disabled={!editable} placeholder="說明（選填）" maxLength={500} style={{ minWidth: 260 }} />
        </div>
        <div className="row">
          {editable && <button className="primary" onClick={() => void save()}>儲存場景</button>}
          {editable && <button onClick={() => void remove()}>刪除</button>}
        </div>
      </div>
      {error && <p className="error">{error}</p>}
      {message && <p className="muted">{message}</p>}

      <div className="model-grid">
        <div className="card">
          <RobotViewer modelId={preview} jointNames={previewModel?.armJoints.map((j) => j.name) ?? []}
            jointValues={previewModel ? previewModel.params.homePose ?? previewModel.armJoints.map(() => 0) : null}
            scene={{ id: scene.id, data }} height={460} />
          <label className="inline">預覽手臂（Home 姿態）
            <select value={preview ?? ""} onChange={(e) => setPreview(e.target.value ? Number(e.target.value) : null)}>
              <option value="">不顯示手臂</option>
              {models.map((m) => <option key={m.id} value={m.id}>{m.name}</option>)}
            </select>
          </label>
          <p className="muted small">座標：Z 朝上，單位 mm 與度。積木裡的位置也是這個座標（場景座標），所以同一個程式可以拿到不同手臂上比較。</p>
        </div>

        <div className="stack">
          <div className="card">
            <h4>手臂安裝位置</h4>
            <div className="joints">
              {["X mm", "Y mm", "Z mm"].map((label, i) => (
                <label key={label}>{label}<input type="number" disabled={!editable} value={mm(data.mount[i])}
                  onChange={(e) => setData({ ...data, mount: data.mount.map((v, k) => (k === i ? num(Number(e.target.value)) / 1000 : v)) })} /></label>
              ))}
              {["R °", "P °", "Y °"].map((label, i) => (
                <label key={label}>{label}<input type="number" disabled={!editable} value={Math.round(deg(data.mount[i + 3]))}
                  onChange={(e) => setData({ ...data, mount: data.mount.map((v, k) => (k === i + 3 ? rad(num(Number(e.target.value))) : v)) })} /></label>
              ))}
            </div>
            <label className="check"><input type="checkbox" disabled={!editable} checked={data.floor}
              onChange={(e) => setData({ ...data, floor: e.target.checked })} /> 地板（Z = 0，手臂不能穿過）</label>
            <p className="muted small">例：手臂裝在 75 cm 高的桌上 → Z = 750，再加一個桌面方塊。倒吊安裝 → R = 180。</p>
          </div>

          <div className="card">
            <h4>物件</h4>
            {data.objects.map((o, i) => (
              <div key={i} className="scene-object">
                <div className="row">
                  <input value={o.name} disabled={!editable} onChange={(e) => setObject(i, { name: e.target.value })} maxLength={50} />
                  <span className="badge">{SHAPE_TEXT[o.shape]}</span>
                  <input type="color" disabled={!editable} value={o.color ?? (o.shape === "mesh" ? "#94a3b8" : "#f59e0b")}
                    onChange={(e) => setObject(i, { color: e.target.value })} title="顏色" />
                  {editable && <button onClick={() => setData({ ...data, objects: data.objects.filter((_, k) => k !== i) })}>✕</button>}
                </div>
                <div className="vec">
                  {SIZE_LABELS[o.shape].map((label, k) => (
                    <label key={label}>{label} mm<input type="number" min={1} disabled={!editable} value={mm(o.size?.[k] ?? 0)}
                      onChange={(e) => setObject(i, { size: (o.size ?? []).map((v, j) => (j === k ? num(Number(e.target.value)) / 1000 : v)) })} /></label>
                  ))}
                  {o.shape === "mesh" && (
                    <>
                      <label>檔案
                        <select disabled={!editable} value={o.mesh ?? ""} onChange={(e) => setObject(i, { mesh: e.target.value })}>
                          <option value="">選擇…</option>
                          {files.map((f) => <option key={f.name}>{f.name}</option>)}
                        </select>
                      </label>
                      <label>縮放
                        <select disabled={!editable} value={o.scale?.[0] ?? 1}
                          onChange={(e) => { const s = Number(e.target.value); setObject(i, { scale: [s, s, s] }); }}>
                          <option value={0.001}>mm（CAD 匯出）</option><option value={0.01}>cm</option><option value={1}>m</option>
                        </select>
                      </label>
                    </>
                  )}
                </div>
                <div className="vec">
                  {["X", "Y", "Z"].map((label, k) => (
                    <label key={label}>中心 {label} mm<input type="number" disabled={!editable} value={mm(o.position[k])}
                      onChange={(e) => setObject(i, { position: o.position.map((v, j) => (j === k ? num(Number(e.target.value)) / 1000 : v)) })} /></label>
                  ))}
                  {["R", "P", "Y"].map((label, k) => (
                    <label key={label}>{label} °<input type="number" disabled={!editable} value={Math.round(deg(o.rpy?.[k] ?? 0))}
                      onChange={(e) => setObject(i, { rpy: (o.rpy ?? [0, 0, 0]).map((v, j) => (j === k ? rad(num(Number(e.target.value))) : v)) })} /></label>
                  ))}
                </div>
              </div>
            ))}
            {data.objects.length === 0 && <p className="muted">還沒有物件。</p>}
            {editable && (
              <div className="row" style={{ justifyContent: "flex-start" }}>
                <button onClick={() => add("box")}>+ 方塊</button>
                <button onClick={() => add("cylinder")}>+ 圓柱</button>
                <button onClick={() => add("sphere")}>+ 球</button>
                <button onClick={() => add("mesh")} disabled={!files.length} title={files.length ? "" : "先上傳模型檔"}>+ 匯入模型</button>
              </div>
            )}
          </div>

          <div className="card">
            <h4>模型檔（STL / OBJ / DAE）</h4>
            <p className="muted small">工作站、治具、輸送帶的 CAD 匯出檔，最大 100 MB。檔案越細，碰撞檢查越慢。</p>
            <ul>{files.map((f) => <li key={f.name} className="mono">{f.name} <span className="muted">{(f.sizeBytes / 1024).toFixed(0)} KB</span></li>)}</ul>
            {editable && <input type="file" accept=".stl,.obj,.dae" onChange={(e) => e.target.files?.[0] && void upload(e.target.files[0])} />}
          </div>
        </div>
      </div>
    </section>
  );
}
