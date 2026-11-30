import { useEffect, useState, type FormEvent } from "react";
import { api, can, type Mission, type Pose, type Speed, type User } from "../api";
import RunPanel from "../components/RunPanel";

/**
 * Tasks. One entry ("new task"), two kinds: a simple list of saved poses, or a
 * block program (Scratch style). Any task can run on one arm or be compared
 * across several arms in a scene.
 */
export default function MissionsPage({ user, onEditProgram }: { user: User; onEditProgram: (missionId: number | null) => void }) {
  const [missions, setMissions] = useState<Mission[]>([]);
  const [poses, setPoses] = useState<Pose[]>([]);
  const [creating, setCreating] = useState<null | "choose" | "simple">(null);
  const [running, setRunning] = useState<number | null>(null);
  const [error, setError] = useState("");
  const editable = can.operate(user);

  const load = () => api<Mission[]>("/api/missions").then(setMissions).catch((e) => setError(e.message));
  useEffect(() => {
    void load();
    api<Pose[]>("/api/poses").then(setPoses).catch(() => {});
  }, []);

  async function remove(mission: Mission) {
    if (!confirm(`刪除 ${mission.name}？`)) return;
    try {
      await api(`/api/missions/${mission.id}`, { method: "DELETE" });
      await load();
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <section>
      <div className="card row">
        <div>
          <h3 style={{ margin: 0 }}>任務</h3>
          <span className="muted">組合手臂要做的事，在模擬手臂上執行，或一次比較多支手臂做不做得到。</span>
        </div>
        {editable && <button className="primary" onClick={() => setCreating("choose")}>＋ 新增任務</button>}
      </div>
      {error && <p className="error">{error}</p>}

      {creating === "choose" && (
        <div className="card">
          <div className="row"><h3>要建立哪一種任務？</h3><button onClick={() => setCreating(null)}>取消</button></div>
          <div className="choice-grid">
            <button className="choice" onClick={() => setCreating("simple")}>
              <strong>簡易任務</strong>
              <span>依序走過幾個存好的姿態，每步選速度。適合快速驗證。</span>
            </button>
            <button className="choice" onClick={() => { setCreating(null); onEditProgram(null); }}>
              <strong>積木任務</strong>
              <span>像 Scratch 一樣拼積木：移動、直線、夾爪、等待、迴圈、條件、變數。</span>
            </button>
          </div>
        </div>
      )}
      {creating === "simple" && (
        <SimpleMissionForm poses={poses} onCancel={() => setCreating(null)} onSaved={() => { setCreating(null); void load(); }} />
      )}

      <div className="grid">
        {missions.map((m) => (
          <div key={m.id} className="card">
            <div className="row">
              <h3>{m.name}</h3>
              <span className="badge">{m.kind === "program" ? "積木任務" : "簡易任務"}</span>
            </div>
            {m.description && <p className="muted">{m.description}</p>}
            {m.kind === "steps" && <ol>{m.steps.map((s) => <li key={s.order}>{s.poseName} <span className="muted">({s.speed === "HIGH" ? "高速" : "低速"})</span></li>)}</ol>}
            <div className="row" style={{ justifyContent: "flex-start" }}>
              {m.kind === "program" && <button onClick={() => onEditProgram(m.id)}>{editable ? "編輯積木" : "檢視積木"}</button>}
              <button className={running === m.id ? "" : "primary"} onClick={() => setRunning(running === m.id ? null : m.id)}>
                {running === m.id ? "收起" : "執行 / 比較"}</button>
              {editable && <button onClick={() => void remove(m)}>刪除</button>}
            </div>
            {running === m.id && <RunPanel user={user} prepare={async () => m.id} compact />}
          </div>
        ))}
        {missions.length === 0 && <p className="muted">還沒有任務。</p>}
      </div>
    </section>
  );
}

type StepDraft = { poseId: number | ""; speed: Speed };

function SimpleMissionForm({ poses, onSaved, onCancel }: { poses: Pose[]; onSaved: () => void; onCancel: () => void }) {
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [steps, setSteps] = useState<StepDraft[]>([{ poseId: "", speed: "LOW" }]);
  const [error, setError] = useState("");

  const update = (i: number, patch: Partial<StepDraft>) => setSteps(steps.map((s, k) => (k === i ? { ...s, ...patch } : s)));
  const counts = new Set(steps.map((s) => poses.find((p) => p.id === s.poseId)?.joints.length).filter((n) => n != null));

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError("");
    try {
      await api("/api/missions", { method: "POST", json: { name, description, steps } });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <form className="card" onSubmit={submit}>
      <div className="row"><h3>簡易任務</h3><button type="button" onClick={onCancel}>取消</button></div>
      <div className="form-grid">
        <label>名稱<input value={name} onChange={(e) => setName(e.target.value)} required maxLength={100} /></label>
        <label>說明<input value={description} onChange={(e) => setDescription(e.target.value)} maxLength={500} /></label>
      </div>
      <p className="muted small">依關節角移動，所以只能在軸數相同的手臂上執行。要跨手臂比較，請用積木任務的「依工具位置」。</p>
      {steps.map((step, i) => (
        <div key={i} className="row" style={{ justifyContent: "flex-start" }}>
          <span className="muted">{i + 1}.</span>
          <select value={step.poseId} required onChange={(e) => update(i, { poseId: Number(e.target.value) })}>
            <option value="">選擇姿態</option>
            {poses.map((p) => <option key={p.id} value={p.id}>{p.name}（{p.joints.length} 軸）</option>)}
          </select>
          <select value={step.speed} onChange={(e) => update(i, { speed: e.target.value as Speed })}>
            <option value="LOW">低速</option>
            <option value="HIGH">高速</option>
          </select>
          <button type="button" onClick={() => setSteps(steps.filter((_, k) => k !== i))} disabled={steps.length === 1}>移除</button>
        </div>
      ))}
      {counts.size > 1 && <p className="error">這些姿態的軸數不同，沒有一支手臂能全部執行。</p>}
      {poses.length === 0 && <p className="muted">還沒有姿態：到手臂頁移動手臂後按「儲存目前姿態」。</p>}
      <div className="row">
        <button type="button" onClick={() => setSteps([...steps, { poseId: "", speed: "LOW" }])}>加一步</button>
        <button type="submit" className="primary">儲存任務</button>
      </div>
      {error && <p className="error">{error}</p>}
    </form>
  );
}
