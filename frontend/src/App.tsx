import { useCallback, useEffect, useState } from "react";
import { api, ApiError, can, tokenStore, type LiveState, type Robot, type Run, type User } from "./api";
import { useLiveUpdates } from "./live";
import Login from "./pages/Login";
import RobotsPage from "./pages/RobotsPage";
import PosesPage from "./pages/PosesPage";
import MissionsPage from "./pages/MissionsPage";
import RunsPage from "./pages/RunsPage";
import AuditPage from "./pages/AuditPage";

type Tab = "robots" | "poses" | "missions" | "runs" | "audit";
const TABS: { id: Tab; label: string; adminOnly?: boolean }[] = [
  { id: "robots", label: "手臂" },
  { id: "poses", label: "姿態" },
  { id: "missions", label: "任務" },
  { id: "runs", label: "執行紀錄" },
  { id: "audit", label: "稽核日誌", adminOnly: true },
];

export default function App() {
  const [token, setToken] = useState(tokenStore.get());
  const [user, setUser] = useState<User | null>(null);
  const [tab, setTab] = useState<Tab>("robots");
  const [robots, setRobots] = useState<Robot[]>([]);
  const [runUpdate, setRunUpdate] = useState<Run | null>(null);

  const logout = useCallback(() => {
    tokenStore.clear();
    setToken(null);
    setUser(null);
  }, []);

  const loadRobots = useCallback(() => api<Robot[]>("/api/robots").then(setRobots), []);

  useEffect(() => {
    if (!token) return;
    api<User>("/api/auth/me")
      .then(setUser)
      .then(loadRobots)
      .catch((e) => { if (e instanceof ApiError && e.status === 401) logout(); });
  }, [token, loadRobots, logout]);

  useLiveUpdates(
    user ? token : null,
    robots.map((r) => r.id),
    (live: LiveState) => setRobots((rs) => rs.map((r) => (r.id === live.robotId ? { ...r, live } : r))),
    setRunUpdate,
  );

  if (!token || !user) {
    return <Login onLogin={(t) => { tokenStore.set(t); setToken(t); }} />;
  }

  return (
    <div className="app">
      <header>
        <strong>Arm Ops</strong>
        <nav>
          {TABS.filter((t) => !t.adminOnly || can.admin(user)).map((t) => (
            <button key={t.id} className={tab === t.id ? "active" : ""} onClick={() => setTab(t.id)}>
              {t.label}
            </button>
          ))}
        </nav>
        <span className="muted">{user.name}（{user.role}）</span>
        <button onClick={logout}>登出</button>
      </header>
      <main>
        {tab === "robots" && <RobotsPage user={user} robots={robots} onChanged={loadRobots} />}
        {tab === "poses" && <PosesPage user={user} robots={robots} />}
        {tab === "missions" && <MissionsPage user={user} robots={robots} onStarted={() => setTab("runs")} />}
        {tab === "runs" && <RunsPage user={user} update={runUpdate} />}
        {tab === "audit" && <AuditPage />}
      </main>
    </div>
  );
}
