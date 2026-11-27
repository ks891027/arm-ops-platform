import { useEffect, useState, type FormEvent } from "react";
import { api, can, deg, rad, time, type Pose, type Robot, type User } from "../api";

const JOINT_LABELS = ["J1 底座", "J2 肩", "J3 肘", "J4 腕1", "J5 腕2", "J6 腕3"];

export default function PosesPage({ user, robots }: { user: User; robots: Robot[] }) {
  const [poses, setPoses] = useState<Pose[]>([]);
  const [error, setError] = useState("");
  const load = () => api<Pose[]>("/api/poses").then(setPoses).catch((e) => setError(e.message));
  useEffect(() => { void load(); }, []);

  async function remove(pose: Pose) {
    if (!confirm(`刪除姿態 ${pose.name}？`)) return;
    try {
      await api(`/api/poses/${pose.id}`, { method: "DELETE" });
      await load();
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <section>
      {error && <p className="error">{error}</p>}
      <div className="card">
        <h3>姿態</h3>
        <table>
          <thead><tr><th>名稱</th><th>關節角（度）</th><th>建立時間</th><th /></tr></thead>
          <tbody>
            {poses.map((p) => (
              <tr key={p.id}>
                <td>{p.name}</td>
                <td className="mono">{p.joints.map((j) => deg(j).toFixed(1)).join(", ")}</td>
                <td>{time(p.createdAt)}</td>
                <td>{can.operate(user) && <button onClick={() => remove(p)}>刪除</button>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {can.operate(user) && (
        <div className="grid">
          <TypedPoseForm onSaved={load} />
          <TeachPoseForm robots={robots} onSaved={load} />
        </div>
      )}
    </section>
  );
}

function TypedPoseForm({ onSaved }: { onSaved: () => void }) {
  const [name, setName] = useState("");
  const [joints, setJoints] = useState(["0", "-90", "90", "-90", "-90", "0"]);
  const [error, setError] = useState("");

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError("");
    try {
      await api("/api/poses", { method: "POST", json: { name, joints: joints.map((j) => rad(Number(j))) } });
      setName("");
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <form className="card" onSubmit={submit}>
      <h3>輸入關節角</h3>
      <label>名稱<input value={name} onChange={(e) => setName(e.target.value)} required maxLength={100} /></label>
      <div className="joints">
        {JOINT_LABELS.map((label, i) => (
          <label key={label}>{label}
            <input type="number" step="0.1" min={-360} max={360} value={joints[i]} required
              onChange={(e) => setJoints(joints.map((v, k) => (k === i ? e.target.value : v)))} />
          </label>
        ))}
      </div>
      {error && <p className="error">{error}</p>}
      <button type="submit" className="primary">儲存</button>
    </form>
  );
}

function TeachPoseForm({ robots, onSaved }: { robots: Robot[]; onSaved: () => void }) {
  const [name, setName] = useState("");
  const [robotId, setRobotId] = useState<number | "">("");
  const [error, setError] = useState("");

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError("");
    try {
      await api("/api/poses/teach", { method: "POST", json: { name, robotId } });
      setName("");
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <form className="card" onSubmit={submit}>
      <h3>記錄手臂目前位置</h3>
      <p className="muted">示教模式把手臂移到位後按記錄，存下 6 軸關節角。</p>
      <label>名稱<input value={name} onChange={(e) => setName(e.target.value)} required maxLength={100} /></label>
      <label>手臂
        <select value={robotId} onChange={(e) => setRobotId(Number(e.target.value))} required>
          <option value="">選擇手臂</option>
          {robots.map((r) => <option key={r.id} value={r.id}>{r.name}</option>)}
        </select>
      </label>
      {error && <p className="error">{error}</p>}
      <button type="submit" className="primary">記錄</button>
    </form>
  );
}
