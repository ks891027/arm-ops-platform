import { useEffect, useState } from "react";
import { api, time, type AuditLog, type Page } from "../api";

export default function AuditPage() {
  const [logs, setLogs] = useState<AuditLog[]>([]);
  const [action, setAction] = useState("");
  const [error, setError] = useState("");

  useEffect(() => {
    const query = action ? `&action=${encodeURIComponent(action)}` : "";
    api<Page<AuditLog>>(`/api/audit-logs?size=100${query}`).then((p) => setLogs(p.content)).catch((e) => setError(e.message));
  }, [action]);

  return (
    <section className="card">
      <div className="row">
        <h3>稽核日誌</h3>
        <select value={action} onChange={(e) => setAction(e.target.value)}>
          <option value="">全部動作</option>
          {["LOGIN", "LOGIN_FAILED", "RUN_STARTED", "RUN_CANCEL_REQUESTED", "RUN_SUCCEEDED", "RUN_FAILED",
            "RUN_CANCELED", "POSE_CREATED", "MISSION_CREATED", "ROBOT_CREATED", "FILE_UPLOADED", "USER_CREATED"]
            .map((a) => <option key={a}>{a}</option>)}
        </select>
      </div>
      {error && <p className="error">{error}</p>}
      <table>
        <thead><tr><th>時間</th><th>誰</th><th>動作</th><th>對象</th><th>細節</th></tr></thead>
        <tbody>
          {logs.map((l) => (
            <tr key={l.id}>
              <td>{time(l.createdAt)}</td>
              <td>{l.actorEmail}</td>
              <td className="mono">{l.action}</td>
              <td className="mono">{l.targetType ? `${l.targetType}#${l.targetId ?? ""}` : ""}</td>
              <td className="muted">{l.detail}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}
