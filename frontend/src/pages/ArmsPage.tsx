import { useEffect, useRef, useState, type FormEvent } from "react";
import { api, can, simulating, type Robot, type RobotModel, type Sample, type Scene, type User } from "../api";
import ArmDetail from "./ArmDetail";

/**
 * All arms (robot models) and their simulation status. "Add arm" imports an
 * open-source arm or uploads a URDF package; clicking an arm opens its
 * simulation page.
 */
export default function ArmsPage({ user, robots, onRobotsChanged }: { user: User; robots: Robot[]; onRobotsChanged: () => void }) {
  const [models, setModels] = useState<RobotModel[]>([]);
  const [scenes, setScenes] = useState<Scene[]>([]);
  const [open, setOpen] = useState<number | null>(null);
  const [adding, setAdding] = useState(false);
  const [error, setError] = useState("");
  const addRef = useRef<HTMLDivElement>(null);

  const load = () => api<RobotModel[]>("/api/robot-models").then(setModels).catch((e) => setError(e.message));
  useEffect(() => {
    void load();
    api<Scene[]>("/api/scenes").then(setScenes).catch(() => {});
  }, []);
  useEffect(() => { if (adding) addRef.current?.scrollIntoView({ behavior: "smooth" }); }, [adding]);

  const model = models.find((m) => m.id === open);
  if (model) {
    return (
      <ArmDetail key={model.id} user={user} model={model} robot={robots.find((r) => r.modelId === model.id) ?? null}
        scenes={scenes} onBack={() => setOpen(null)}
        onModelChanged={(m) => setModels((ms) => ms.map((x) => (x.id === m.id ? m : x)))}
        onDeleted={() => { setOpen(null); void load(); onRobotsChanged(); }}
        onRobotsChanged={onRobotsChanged} />
    );
  }

  const sceneName = (id: number | null) => scenes.find((s) => s.id === id)?.name ?? "只有地板";

  return (
    <section>
      <div className="card row">
        <div>
          <h3 style={{ margin: 0 }}>手臂</h3>
          <span className="muted">每支手臂都能在網頁上模擬：點進去可以移動手臂、存姿態、調參數。</span>
        </div>
        {can.operate(user) && <button className="primary" onClick={() => setAdding(true)}>＋ 新增手臂</button>}
      </div>
      {error && <p className="error">{error}</p>}

      <div className="grid">
        {models.map((m) => {
          const robot = robots.find((r) => r.modelId === m.id);
          const on = simulating(robot);
          const status = robot?.live?.armStatus ?? "";
          return (
            <div key={m.id} className="card clickable arm-card" onClick={() => setOpen(m.id)}>
              <div className="row">
                <h3>{m.name}</h3>
                <span className="badge">{m.armJoints.length} 軸</span>
              </div>
              <p className="muted mono">{m.robotName}</p>
              <div className="row" style={{ justifyContent: "flex-start" }}>
                <span className={`badge ${on ? statusClass(status) : ""}`}>{on ? statusText(status) : "未啟動模擬"}</span>
                {on && <span className="muted small">場景：{sceneName(robot!.sceneId)}</span>}
              </div>
              {m.warnings.length > 0 && <p className="warn small">{m.warnings.length} 個檢查提醒</p>}
            </div>
          );
        })}
        {models.length === 0 && <p className="muted">還沒有手臂。按「新增手臂」匯入開源手臂或上傳自己的 URDF。</p>}
      </div>

      {adding && can.operate(user) && (
        <div ref={addRef}>
          <AddArm onAdded={(m) => { void load(); setAdding(false); setOpen(m.id); }} onClose={() => setAdding(false)} />
        </div>
      )}
    </section>
  );
}

export function statusText(status: string) {
  const [state, detail] = status.split(":");
  switch (state) {
    case "idle": return "待命";
    case "finish": return "待命";
    case "executing": return `動作中 ${detail ?? ""}`;
    case "loading": return "載入中";
    case "unloaded": return "重新載入中";
    case "failed": return detail === "model_error" ? "模型載入失敗" : `失敗：${detail}`;
    default: return status || "連線中";
  }
}

export function statusClass(status: string) {
  if (status.startsWith("executing") || status.startsWith("loading") || status.startsWith("unloaded") || !status) return "busy";
  if (status.startsWith("failed")) return "bad";
  return "ok";
}

function AddArm({ onAdded, onClose }: { onAdded: (m: RobotModel) => void; onClose: () => void }) {
  const [samples, setSamples] = useState<Sample[] | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState("");
  const [name, setName] = useState("");
  const [file, setFile] = useState<File | null>(null);

  useEffect(() => {
    api<Sample[]>("/api/robot-models/samples").then(setSamples).catch((e) => { setSamples([]); setError(e.message); });
  }, []);

  async function importSample(sample: Sample) {
    const wanted = prompt("手臂名稱", sample.name);
    if (!wanted) return;
    setBusy(sample.id);
    setError("");
    try {
      onAdded(await api<RobotModel>(`/api/robot-models/samples/${sample.id}`, { method: "POST", json: { name: wanted } }));
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(null);
    }
  }

  async function upload(e: FormEvent) {
    e.preventDefault();
    if (!file) return;
    setBusy("upload");
    setError("");
    const form = new FormData();
    form.append("name", name);
    form.append("file", file);
    try {
      onAdded(await api<RobotModel>("/api/robot-models", { method: "POST", body: form }));
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(null);
    }
  }

  return (
    <div className="card">
      <div className="row">
        <h3>新增手臂</h3>
        <button onClick={onClose}>關閉</button>
      </div>
      {error && <p className="error">{error}</p>}

      <h4>上傳自己的手臂</h4>
      <form onSubmit={upload}>
        <p className="muted">一個 .zip（URDF + mesh 檔，可附 robot.yaml 預先填好參數）或單一 .urdf。
          xacro 請先轉成 URDF：<span className="mono">ros2 run xacro xacro robot.urdf.xacro &gt; robot.urdf</span></p>
        <div className="row" style={{ justifyContent: "flex-start", alignItems: "end" }}>
          <label>名稱<input value={name} onChange={(e) => setName(e.target.value)} required maxLength={100} /></label>
          <label>檔案<input type="file" accept=".zip,.urdf" onChange={(e) => setFile(e.target.files?.[0] ?? null)} required /></label>
          <button type="submit" className="primary" disabled={busy != null}>{busy === "upload" ? "上傳中…" : "上傳"}</button>
        </div>
      </form>

      <h4>或匯入開源手臂</h4>
      <p className="muted">來自 ROS 官方套件的手臂描述（含 mesh），一鍵加入。</p>
      {samples == null && <p className="muted">讀取中…</p>}
      <div className="grid">
        {samples?.map((s) => (
          <div key={s.id} className="card sample">
            <strong>{s.name}</strong>
            <span className="muted small">{s.vendor}{s.package ? ` · ${s.package}` : ""} · {s.license}</span>
            <button onClick={() => void importSample(s)} disabled={busy != null}>{busy === s.id ? "匯入中…" : "匯入"}</button>
          </div>
        ))}
      </div>
    </div>
  );
}
