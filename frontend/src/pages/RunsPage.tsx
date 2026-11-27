import { useEffect, useState } from "react";
import { api, can, download, time, type Attachment, type Page, type Run, type User } from "../api";

export default function RunsPage({ user, update }: { user: User; update: Run | null }) {
  const [runs, setRuns] = useState<Run[]>([]);
  const [selected, setSelected] = useState<Run | null>(null);
  const [error, setError] = useState("");

  useEffect(() => {
    api<Page<Run>>("/api/runs?size=50").then((p) => setRuns(p.content)).catch((e) => setError(e.message));
  }, []);

  // Live updates from /topic/runs: replace the row, or add a new run on top.
  useEffect(() => {
    if (!update) return;
    setRuns((rs) => (rs.some((r) => r.id === update.id) ? rs.map((r) => (r.id === update.id ? update : r)) : [update, ...rs]));
    setSelected((s) => (s && s.id === update.id ? update : s));
  }, [update]);

  async function cancel(run: Run) {
    setError("");
    try {
      await api(`/api/runs/${run.id}/cancel`, { method: "POST" });
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <section>
      {error && <p className="error">{error}</p>}
      <div className="card">
        <table>
          <thead><tr><th>#</th><th>任務</th><th>手臂</th><th>狀態</th><th>進度</th><th>訊息</th><th>開始</th><th /></tr></thead>
          <tbody>
            {runs.map((r) => (
              <tr key={r.id} className={selected?.id === r.id ? "selected" : ""} onClick={() => setSelected(r)}>
                <td>{r.id}</td>
                <td>{r.missionName}</td>
                <td>{r.robotName}</td>
                <td><span className={`badge ${r.status.toLowerCase()}`}>{r.status}</span></td>
                <td>{r.currentStep ?? 0}/{r.totalSteps}</td>
                <td className="muted">{r.message}</td>
                <td>{time(r.startedAt)}</td>
                <td>
                  {can.operate(user) && (r.status === "RUNNING" || r.status === "QUEUED") && (
                    <button onClick={(e) => { e.stopPropagation(); void cancel(r); }}>取消</button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {selected && <Attachments user={user} run={selected} />}
    </section>
  );
}

function Attachments({ user, run }: { user: User; run: Run }) {
  const [items, setItems] = useState<Attachment[]>([]);
  const [error, setError] = useState("");
  const load = () => api<Attachment[]>(`/api/runs/${run.id}/attachments`).then(setItems).catch((e) => setError(e.message));
  useEffect(() => { void load(); }, [run.id]);

  async function upload(file: File) {
    setError("");
    const form = new FormData();
    form.append("file", file);
    try {
      await api(`/api/runs/${run.id}/attachments`, { method: "POST", body: form });
      await load();
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <div className="card">
      <h3>Run #{run.id} 附件（照片、rosbag、log）</h3>
      <ul>
        {items.map((a) => (
          <li key={a.id}>
            <a href="#" onClick={(e) => { e.preventDefault(); void download(`/api/attachments/${a.id}/content`, a.filename); }}>
              {a.filename}
            </a>{" "}
            <span className="muted">{(a.sizeBytes / 1024).toFixed(1)} KB · {time(a.createdAt)}</span>
          </li>
        ))}
        {items.length === 0 && <li className="muted">沒有附件</li>}
      </ul>
      {can.operate(user) && (
        <input type="file" accept=".jpg,.jpeg,.png,.webp,.mcap,.db3,.zip,.log,.txt,.yaml,.yml,.csv"
          onChange={(e) => { const f = e.target.files?.[0]; if (f) void upload(f); e.target.value = ""; }} />
      )}
      {error && <p className="error">{error}</p>}
    </div>
  );
}
