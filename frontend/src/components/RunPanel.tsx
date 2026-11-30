import { useEffect, useRef, useState } from "react";
import { api, can, type Comparison, type ComparisonEntry, type RobotModel, type Scene, type User } from "../api";

const STATUS_TEXT: Record<ComparisonEntry["status"], string> = {
  PENDING: "等待中", LOADING: "載入中", RUNNING: "執行中", SUCCEEDED: "成功", FAILED: "失敗", CANCELED: "已取消",
};

interface Props {
  user: User;
  /** Saves what needs saving and returns the mission to run (null = abort). */
  prepare: () => Promise<number | null>;
  /** Called with the arm that is running (or null) on every update. */
  onProgress?: (comparison: Comparison, current: ComparisonEntry | null) => void;
  /** Called when the chosen arms or scene change (for previews). */
  onSelection?: (modelIds: number[], sceneId: number | null) => void;
  compact?: boolean;
}

/**
 * Run a mission in a scene on one or more arms. Each arm is loaded into the
 * scene and runs the mission in turn (a "comparison"); with one arm this is
 * simply "run it". The table answers "which arms can do this task here?".
 */
export default function RunPanel({ user, prepare, onProgress, onSelection, compact }: Props) {
  const [models, setModels] = useState<RobotModel[]>([]);
  const [scenes, setScenes] = useState<Scene[]>([]);
  const [sceneId, setSceneId] = useState<number | null>(null);
  const [chosen, setChosen] = useState<number[]>([]);
  const [comparison, setComparison] = useState<Comparison | null>(null);
  const [error, setError] = useState("");
  const progress = useRef(onProgress);
  progress.current = onProgress;

  useEffect(() => {
    api<RobotModel[]>("/api/robot-models").then((ms) => {
      setModels(ms);
      setChosen((c) => (c.length || !ms.length ? c : [ms[0].id]));
    }).catch((e) => setError(e.message));
    api<Scene[]>("/api/scenes").then(setScenes).catch(() => {});
  }, []);

  useEffect(() => { onSelection?.(chosen, sceneId); }, [chosen, sceneId]); // eslint-disable-line react-hooks/exhaustive-deps

  // follow the comparison until it is over
  const active = comparison?.status === "QUEUED" || comparison?.status === "RUNNING";
  useEffect(() => {
    if (!comparison || !active) return;
    const timer = window.setInterval(async () => {
      try {
        const next = await api<Comparison>(`/api/comparisons/${comparison.id}`);
        setComparison(next);
        progress.current?.(next, next.entries.find((e) => e.status === "RUNNING" || e.status === "LOADING") ?? null);
      } catch (e) {
        setError((e as Error).message);
      }
    }, 800);
    return () => window.clearInterval(timer);
  }, [comparison?.id, active]); // eslint-disable-line react-hooks/exhaustive-deps

  async function run() {
    setError("");
    if (!chosen.length) { setError("至少選一支手臂"); return; }
    const missionId = await prepare();
    if (missionId == null) return;
    try {
      const started = await api<Comparison>("/api/comparisons", { method: "POST", json: { missionId, sceneId, modelIds: chosen } });
      setComparison(started);
      progress.current?.(started, null);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function stop() {
    if (comparison) await api(`/api/comparisons/${comparison.id}/cancel`, { method: "POST" }).catch((e) => setError(e.message));
  }

  const toggle = (id: number) => setChosen((c) => (c.includes(id) ? c.filter((x) => x !== id) : [...c, id]));
  const editable = can.operate(user);

  return (
    <div className="run-panel">
      <label>場景
        <select value={sceneId ?? ""} onChange={(e) => setSceneId(e.target.value ? Number(e.target.value) : null)} disabled={active}>
          <option value="">只有地板</option>
          {scenes.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
        </select>
      </label>
      <div>
        <div className="muted small">手臂（可多選：依序載入、執行、比較結果）</div>
        <div className={compact ? "arm-checks compact" : "arm-checks"}>
          {models.map((m) => (
            <label key={m.id} className="check">
              <input type="checkbox" checked={chosen.includes(m.id)} disabled={active} onChange={() => toggle(m.id)} />
              {m.name} <span className="muted">{m.armJoints.length} 軸</span>
            </label>
          ))}
          {models.length === 0 && <span className="muted">還沒有手臂，先到「手臂」頁新增。</span>}
        </div>
      </div>
      {editable && (
        <div className="row" style={{ justifyContent: "flex-start" }}>
          <button className="primary" onClick={() => void run()} disabled={active || !chosen.length}>
            ▶ {chosen.length > 1 ? `在 ${chosen.length} 支手臂上執行並比較` : "執行"}
          </button>
          <button onClick={() => void stop()} disabled={!active}>■ 停止</button>
        </div>
      )}
      {error && <p className="error">{error}</p>}
      {comparison && (
        <table className="results">
          <thead><tr><th>手臂</th><th>結果</th><th>動作</th><th>秒</th><th>說明</th></tr></thead>
          <tbody>
            {comparison.entries.map((e) => (
              <tr key={e.modelId}>
                <td>{e.modelName}</td>
                <td><span className={`badge ${e.status.toLowerCase()}`}>{STATUS_TEXT[e.status]}</span></td>
                <td>{e.moves ?? "—"}</td>
                <td>{e.seconds != null ? e.seconds.toFixed(1) : "—"}</td>
                <td className="small">{e.message ?? ""}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
}
