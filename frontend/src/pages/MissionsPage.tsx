import { useEffect, useState, type FormEvent } from "react";
import { api, can, type Mission, type Pose, type Robot, type Speed, type User } from "../api";

export default function MissionsPage({ user, robots, onStarted, onEditProgram }: {
  user: User; robots: Robot[]; onStarted: () => void; onEditProgram: (missionId: number | null) => void;
}) {
  const [missions, setMissions] = useState<Mission[]>([]);
  const [poses, setPoses] = useState<Pose[]>([]);
  const [robotFor, setRobotFor] = useState<Record<number, number>>({});
  const [error, setError] = useState("");

  const load = () => api<Mission[]>("/api/missions").then(setMissions).catch((e) => setError(e.message));
  useEffect(() => {
    void load();
    api<Pose[]>("/api/poses").then(setPoses).catch(() => {});
  }, []);

  async function start(mission: Mission) {
    setError("");
    const robotId = robotFor[mission.id] ?? robots[0]?.id;
    try {
      await api(`/api/missions/${mission.id}/runs`, { method: "POST", json: { robotId } });
      onStarted();
    } catch (e) {
      setError((e as Error).message);
    }
  }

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
      {error && <p className="error">{error}</p>}
      {can.operate(user) && (
        <div className="card row">
          <span className="muted">用積木拼出任務：移動、迴圈、變數、條件、夾爪，在模擬手臂上直接執行。</span>
          <button className="primary" onClick={() => onEditProgram(null)}>＋ 新增積木程式</button>
        </div>
      )}
      <div className="grid">
        {missions.map((m) => (
          <div key={m.id} className="card">
            <div className="row">
              <h3>{m.name}</h3>
              <span className="badge">{m.kind === "program" ? "積木程式" : "姿態清單"}</span>
            </div>
            {m.description && <p className="muted">{m.description}</p>}
            {m.kind === "steps"
              ? <ol>{m.steps.map((s) => <li key={s.order}>{s.poseName} <span className="muted">({s.speed})</span></li>)}</ol>
              : <div className="row" style={{ justifyContent: "flex-start" }}>
                  <button onClick={() => onEditProgram(m.id)}>{can.operate(user) ? "編輯積木" : "檢視積木"}</button>
                  {can.operate(user) && <button onClick={() => void remove(m)}>刪除</button>}
                </div>}
            {can.operate(user) && (
              <div className="row">
                <select value={robotFor[m.id] ?? robots[0]?.id ?? ""}
                  onChange={(e) => setRobotFor({ ...robotFor, [m.id]: Number(e.target.value) })}>
                  {robots.map((r) => (
                    <option key={r.id} value={r.id}>{r.name}{r.live?.online ? "" : "（離線）"}</option>
                  ))}
                </select>
                <button className="primary" onClick={() => start(m)} disabled={robots.length === 0}>執行</button>
              </div>
            )}
          </div>
        ))}
        {missions.length === 0 && <p className="muted">還沒有任務。</p>}
      </div>
      {can.operate(user) && <MissionForm poses={poses} onSaved={load} />}
    </section>
  );
}

type StepDraft = { poseId: number | ""; speed: Speed };

function MissionForm({ poses, onSaved }: { poses: Pose[]; onSaved: () => void }) {
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [steps, setSteps] = useState<StepDraft[]>([{ poseId: "", speed: "LOW" }]);
  const [error, setError] = useState("");

  const update = (i: number, patch: Partial<StepDraft>) =>
    setSteps(steps.map((s, k) => (k === i ? { ...s, ...patch } : s)));

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError("");
    try {
      await api("/api/missions", { method: "POST", json: { name, description, steps } });
      setName("");
      setDescription("");
      setSteps([{ poseId: "", speed: "LOW" }]);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <form className="card" onSubmit={submit}>
      <h3>建立任務</h3>
      <label>名稱<input value={name} onChange={(e) => setName(e.target.value)} required maxLength={100} /></label>
      <label>說明<input value={description} onChange={(e) => setDescription(e.target.value)} maxLength={500} /></label>
      {steps.map((step, i) => (
        <div key={i} className="row">
          <span className="muted">{i + 1}.</span>
          <select value={step.poseId} required onChange={(e) => update(i, { poseId: Number(e.target.value) })}>
            <option value="">選擇姿態</option>
            {poses.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
          </select>
          <select value={step.speed} onChange={(e) => update(i, { speed: e.target.value as Speed })}>
            <option value="LOW">低速</option>
            <option value="HIGH">高速</option>
          </select>
          <button type="button" onClick={() => setSteps(steps.filter((_, k) => k !== i))} disabled={steps.length === 1}>移除</button>
        </div>
      ))}
      <div className="row">
        <button type="button" onClick={() => setSteps([...steps, { poseId: "", speed: "LOW" }])}>加一步</button>
        <button type="submit" className="primary">儲存任務</button>
      </div>
      {error && <p className="error">{error}</p>}
    </form>
  );
}
