import { useEffect, useState, type FormEvent } from "react";
import { api, can, deg, rad, type Obstacle, type Robot, type RobotModel, type RuntimeSlot, type SimParams, type User } from "../api";
import RobotViewer from "../components/RobotViewer";

/**
 * Robot models: upload a URDF package, check it in 3D, tune the simulation
 * parameters, and start a simulated robot that runs it.
 */
export default function ModelsPage({ user, robots, onRobotsChanged }: { user: User; robots: Robot[]; onRobotsChanged: () => void }) {
  const [models, setModels] = useState<RobotModel[]>([]);
  const [selected, setSelected] = useState<number | null>(null);
  const [error, setError] = useState("");
  const load = () => api<RobotModel[]>("/api/robot-models").then(setModels).catch((e) => setError(e.message));
  useEffect(() => { void load(); }, []);

  const model = models.find((m) => m.id === selected) ?? null;

  return (
    <section>
      {error && <p className="error">{error}</p>}
      <div className="grid">
        {models.map((m) => (
          <div key={m.id} className={`card clickable ${m.id === selected ? "selected-card" : ""}`} onClick={() => setSelected(m.id)}>
            <div className="row">
              <h3>{m.name}</h3>
              <span className="badge">{m.armJoints.length} 軸</span>
            </div>
            <p className="muted mono">{m.robotName} · {m.urdfPath}</p>
            <p className="muted">{m.fileCount} 個 mesh · {(m.sizeBytes / 1024 / 1024).toFixed(1)} MB
              {m.warnings.length > 0 && <span className="warn"> · {m.warnings.length} 個警告</span>}
            </p>
          </div>
        ))}
        {models.length === 0 && <p className="muted">還沒有模型。上傳一個 URDF 套件開始。</p>}
      </div>

      {can.operate(user) && <UploadForm onUploaded={(m) => { void load(); setSelected(m.id); }} />}
      {model && (
        <ModelDetail key={model.id} user={user} model={model} robots={robots.filter((r) => r.modelId === model.id)}
          onSaved={(m) => setModels((ms) => ms.map((x) => (x.id === m.id ? m : x)))}
          onDeleted={() => { setSelected(null); void load(); }}
          onRobotsChanged={onRobotsChanged} />
      )}
    </section>
  );
}

function UploadForm({ onUploaded }: { onUploaded: (m: RobotModel) => void }) {
  const [name, setName] = useState("");
  const [file, setFile] = useState<File | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (!file) return;
    setBusy(true);
    setError("");
    const form = new FormData();
    form.append("name", name);
    form.append("file", file);
    try {
      onUploaded(await api<RobotModel>("/api/robot-models", { method: "POST", body: form }));
      setName("");
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <form className="card" onSubmit={submit}>
      <h3>上傳模型</h3>
      <p className="muted">一個 .zip（URDF + meshes，可附 robot.yaml）或單一 .urdf。xacro 請先轉成 URDF：
        <span className="mono"> ros2 run xacro xacro robot.urdf.xacro &gt; robot.urdf</span></p>
      <div className="row">
        <label>名稱<input value={name} onChange={(e) => setName(e.target.value)} required maxLength={100} /></label>
        <label>檔案<input type="file" accept=".zip,.urdf" onChange={(e) => setFile(e.target.files?.[0] ?? null)} required /></label>
        <button type="submit" className="primary" disabled={busy}>{busy ? "上傳中…" : "上傳"}</button>
      </div>
      {error && <p className="error">{error}</p>}
    </form>
  );
}

function ModelDetail({ user, model, robots, onSaved, onDeleted, onRobotsChanged }: {
  user: User; model: RobotModel; robots: Robot[];
  onSaved: (m: RobotModel) => void; onDeleted: () => void; onRobotsChanged: () => void;
}) {
  const [params, setParams] = useState<SimParams>(model.params);
  const [joints, setJoints] = useState<number[]>(model.params.homePose ?? model.armJoints.map(() => 0));
  const [slots, setSlots] = useState<RuntimeSlot[]>([]);
  const [simName, setSimName] = useState(`${model.name} (sim)`);
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const editable = can.operate(user);
  const linkNames = model.structure.links.map((l) => l.name);

  useEffect(() => { api<RuntimeSlot[]>("/api/simulation/runtimes").then(setSlots).catch(() => {}); }, [robots.length]);

  const setTcp = (i: number, v: number) =>
    setParams({ ...params, tcpOffset: params.tcpOffset.map((x, k) => (k === i ? v : x)) });
  const setObstacle = (i: number, o: Obstacle) =>
    setParams({ ...params, obstacles: params.obstacles.map((x, k) => (k === i ? o : x)) });

  async function save() {
    setError("");
    setMessage("");
    try {
      const saved = await api<RobotModel>(`/api/robot-models/${model.id}/params`, { method: "PUT", json: params });
      onSaved(saved);
      setMessage("已儲存。已經在跑的模擬手臂要按「重新載入」才會套用。");
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function simulate() {
    setError("");
    try {
      await api<Robot>(`/api/robot-models/${model.id}/simulate`, { method: "POST", json: { name: simName } });
      setMessage("模擬手臂已建立，正在載入 MoveIt（約 10–20 秒）。");
      onRobotsChanged();
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function reload(robot: Robot) {
    try {
      await api(`/api/robots/${robot.id}/simulation/reload`, { method: "POST" });
      setMessage(`${robot.name} 重新載入中…`);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function remove() {
    if (!confirm(`刪除模型 ${model.name}？`)) return;
    try {
      await api(`/api/robot-models/${model.id}`, { method: "DELETE" });
      onDeleted();
    } catch (e) {
      setError((e as Error).message);
    }
  }

  const freeSlots = slots.filter((s) => s.robotId == null).length;

  return (
    <div className="card">
      <div className="row">
        <h3>{model.name}</h3>
        {can.admin(user) && <button onClick={() => void remove()}>刪除模型</button>}
      </div>
      {error && <p className="error">{error}</p>}
      {message && <p className="muted">{message}</p>}

      <div className="model-grid">
        <div>
          <RobotViewer modelId={model.id} jointNames={model.armJoints.map((j) => j.name)} jointValues={joints} params={params} />
          <h4>關節（拖拉滑桿檢查軸向與極限）</h4>
          {model.armJoints.map((j, i) => {
            const lo = j.lower ?? -Math.PI, hi = j.upper ?? Math.PI;
            return (
              <div key={j.name} className="slider-row">
                <span className="mono">{j.name}</span>
                <input type="range" min={lo} max={hi} step={0.001} value={joints[i] ?? 0}
                  onChange={(e) => setJoints(joints.map((v, k) => (k === i ? Number(e.target.value) : v)))} />
                <span className="mono">{deg(joints[i] ?? 0).toFixed(1)}°</span>
              </div>
            );
          })}
          {editable && <button onClick={() => setParams({ ...params, homePose: joints })}>把目前滑桿設為 Home</button>}
          {model.warnings.length > 0 && (
            <>
              <h4>檢查結果</h4>
              <ul className="warnings">{model.warnings.map((w) => <li key={w}>{w}</li>)}</ul>
            </>
          )}
        </div>

        <div>
          <h4>模擬參數</h4>
          <div className="form-grid">
            <label>Base link
              <select value={params.baseLink} disabled={!editable} onChange={(e) => setParams({ ...params, baseLink: e.target.value })}>
                {linkNames.map((n) => <option key={n}>{n}</option>)}
              </select>
            </label>
            <label>Tip link（法蘭 / tool0）
              <select value={params.tipLink} disabled={!editable} onChange={(e) => setParams({ ...params, tipLink: e.target.value })}>
                {linkNames.map((n) => <option key={n}>{n}</option>)}
              </select>
            </label>
          </div>
          <p className="muted">TCP 偏移（從 tip link 算起）</p>
          <div className="joints">
            {["X mm", "Y mm", "Z mm"].map((label, i) => (
              <label key={label}>{label}<input type="number" step="1" disabled={!editable} value={Math.round(params.tcpOffset[i] * 1000)}
                onChange={(e) => setTcp(i, Number(e.target.value) / 1000)} /></label>
            ))}
            {["R °", "P °", "Y °"].map((label, i) => (
              <label key={label}>{label}<input type="number" step="1" disabled={!editable} value={Math.round(deg(params.tcpOffset[i + 3]))}
                onChange={(e) => setTcp(i + 3, rad(Number(e.target.value)))} /></label>
            ))}
          </div>
          <div className="form-grid">
            <label>最大角加速度 rad/s²
              <input type="number" step="0.1" min={0.1} max={50} disabled={!editable} value={params.maxAcceleration}
                onChange={(e) => setParams({ ...params, maxAcceleration: Number(e.target.value) })} />
            </label>
            <label className="check"><input type="checkbox" disabled={!editable} checked={params.floor}
              onChange={(e) => setParams({ ...params, floor: e.target.checked })} /> 加入地板（防止撞地）</label>
          </div>
          <p className="muted">Home：{params.homePose ? params.homePose.map((v) => deg(v).toFixed(0) + "°").join(", ") : "全部 0°"}</p>

          <h4>障礙物（基座座標系，mm）</h4>
          {params.obstacles.map((o, i) => (
            <div key={i} className="obstacle-row">
              <input value={o.name} placeholder="名稱" disabled={!editable} onChange={(e) => setObstacle(i, { ...o, name: e.target.value })} />
              {[0, 1, 2].map((k) => (
                <input key={`s${k}`} type="number" title={`尺寸 ${"XYZ"[k]}`} disabled={!editable} value={Math.round(o.size[k] * 1000)}
                  onChange={(e) => setObstacle(i, { ...o, size: o.size.map((v, j) => (j === k ? Number(e.target.value) / 1000 : v)) })} />
              ))}
              {[0, 1, 2].map((k) => (
                <input key={`p${k}`} type="number" title={`中心 ${"XYZ"[k]}`} disabled={!editable} value={Math.round(o.position[k] * 1000)}
                  onChange={(e) => setObstacle(i, { ...o, position: o.position.map((v, j) => (j === k ? Number(e.target.value) / 1000 : v)) })} />
              ))}
              {editable && <button onClick={() => setParams({ ...params, obstacles: params.obstacles.filter((_, k) => k !== i) })}>✕</button>}
            </div>
          ))}
          {params.obstacles.length > 0 && <p className="muted">欄位：名稱｜尺寸 X Y Z｜中心 X Y Z</p>}
          {editable && (
            <button onClick={() => setParams({ ...params, obstacles: [...params.obstacles,
              { name: `box${params.obstacles.length + 1}`, size: [0.3, 0.3, 0.3], position: [0.5, 0, 0.15] }] })}>+ 障礙物</button>
          )}

          <h4>允許碰撞的 link 組合</h4>
          <p className="muted">只有在確定那兩個 link 碰在一起無害時才加。自動產生只停用相鄰和剛性連接的 link。</p>
          {params.allowedCollisions.map((pair, i) => (
            <div key={i} className="row" style={{ justifyContent: "flex-start" }}>
              <span className="mono">{pair[0]} ↔ {pair[1]}</span>
              {editable && <button onClick={() => setParams({ ...params, allowedCollisions: params.allowedCollisions.filter((_, k) => k !== i) })}>✕</button>}
            </div>
          ))}
          {editable && <PairPicker links={linkNames} onAdd={(a, b) => setParams({ ...params, allowedCollisions: [...params.allowedCollisions, [a, b]] })} />}

          {editable && <div className="row" style={{ marginTop: 12 }}><button className="primary" onClick={() => void save()}>儲存參數</button></div>}

          <h4>模擬手臂</h4>
          {robots.map((r) => (
            <div key={r.id} className="row">
              <span>{r.name} <span className="muted mono">{r.live?.armStatus ?? (r.enabled ? "…" : "停用")}</span></span>
              {editable && r.enabled && <button onClick={() => void reload(r)}>重新載入</button>}
            </div>
          ))}
          {editable && (
            <div className="row">
              <input value={simName} onChange={(e) => setSimName(e.target.value)} maxLength={100} />
              <button className="primary" onClick={() => void simulate()} disabled={freeSlots === 0}>建立模擬手臂</button>
            </div>
          )}
          <p className="muted">模擬槽位：{freeSlots}/{slots.length} 空閒（停用模擬手臂可釋放槽位）</p>
        </div>
      </div>
    </div>
  );
}

function PairPicker({ links, onAdd }: { links: string[]; onAdd: (a: string, b: string) => void }) {
  const [a, setA] = useState(links[0] ?? "");
  const [b, setB] = useState(links[1] ?? "");
  return (
    <div className="row" style={{ justifyContent: "flex-start" }}>
      <select value={a} onChange={(e) => setA(e.target.value)}>{links.map((n) => <option key={n}>{n}</option>)}</select>
      <select value={b} onChange={(e) => setB(e.target.value)}>{links.map((n) => <option key={n}>{n}</option>)}</select>
      <button onClick={() => a !== b && onAdd(a, b)}>加入</button>
    </div>
  );
}
