import { lazy, Suspense, useEffect, useState, type FormEvent } from "react";
import { api, can, deg, time, type Page, type Robot, type RobotEvent, type RobotModel, type User } from "../api";
const RobotViewer = lazy(() => import("../components/RobotViewer"));

/** Live 3D view of a simulated robot (its model gives the joint names). */
function SimView({ robot }: { robot: Robot }) {
  const [model, setModel] = useState<RobotModel | null>(null);
  useEffect(() => { api<RobotModel>(`/api/robot-models/${robot.modelId}`).then(setModel).catch(() => {}); }, [robot.modelId]);
  if (!model) return null;
  return (
    <Suspense fallback={<p className="muted">載入 3D…</p>}>
      <RobotViewer modelId={model.id} jointNames={model.armJoints.map((j) => j.name)} params={model.params}
        jointValues={robot.live?.joints?.length ? robot.live.joints : model.params.homePose} height={220} />
    </Suspense>
  );
}

function statusClass(robot: Robot) {
  const live = robot.live;
  if (!live || !live.online) return "bad";
  if (live.armStatus?.startsWith("failed")) return "bad";
  if (live.armStatus?.startsWith("executing") || live.armStatus?.startsWith("paused")) return "busy";
  return "ok";
}

export default function RobotsPage({ user, robots, onChanged }: { user: User; robots: Robot[]; onChanged: () => void }) {
  const [events, setEvents] = useState<{ robot: Robot; items: RobotEvent[] } | null>(null);

  async function showEvents(robot: Robot) {
    const page = await api<Page<RobotEvent>>(`/api/robots/${robot.id}/events?size=20`);
    setEvents({ robot, items: page.content });
  }

  return (
    <section>
      <div className="grid">
        {robots.map((robot) => (
          <div key={robot.id} className="card">
            <div className="row">
              <h3>{robot.name}</h3>
              <span className={`badge ${statusClass(robot)}`}>
                {robot.live?.online ? robot.live.armStatus || "unknown" : "OFFLINE"}
              </span>
            </div>
            <p className="muted mono">{robot.modelId ? "模擬 · " : ""}{robot.baseUrl}</p>
            {robot.modelId && robot.enabled && <SimView robot={robot} />}
            {robot.live?.online ? (
              <p className="mono">{robot.live.joints.map((j) => deg(j).toFixed(1) + "°").join("  ")}</p>
            ) : (
              <p className="error">{robot.live?.error ?? "尚未連線"}</p>
            )}
            <button onClick={() => showEvents(robot)}>狀態紀錄</button>
          </div>
        ))}
        {robots.length === 0 && <p className="muted">還沒有手臂。{can.admin(user) ? "用下面的表單新增。" : "請管理員新增。"}</p>}
      </div>

      {events && (
        <div className="card">
          <div className="row"><h3>{events.robot.name} 狀態紀錄</h3><button onClick={() => setEvents(null)}>關閉</button></div>
          <table>
            <thead><tr><th>時間</th><th>從</th><th>變成</th></tr></thead>
            <tbody>
              {events.items.map((e) => (
                <tr key={e.id}><td>{time(e.createdAt)}</td><td className="mono">{e.previousStatus ?? "—"}</td><td className="mono">{e.status}</td></tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {can.admin(user) && <AddRobotForm onAdded={onChanged} />}
    </section>
  );
}

function AddRobotForm({ onAdded }: { onAdded: () => void }) {
  const [name, setName] = useState("");
  const [baseUrl, setBaseUrl] = useState("http://localhost:8091");
  const [error, setError] = useState("");

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError("");
    try {
      await api("/api/robots", { method: "POST", json: { name, baseUrl } });
      setName("");
      onAdded();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <form className="card" onSubmit={submit}>
      <h3>新增手臂</h3>
      <div className="row">
        <label>名稱<input value={name} onChange={(e) => setName(e.target.value)} required /></label>
        <label>web_console 位址<input value={baseUrl} onChange={(e) => setBaseUrl(e.target.value)} required /></label>
        <button type="submit" className="primary">新增</button>
      </div>
      {error && <p className="error">{error}</p>}
    </form>
  );
}
