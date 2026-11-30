import { lazy, Suspense, useCallback, useEffect, useState } from "react";
import { api, ApiError, can, tokenStore, type LiveState, type Robot, type Run, type User } from "./api";
import { useLiveUpdates } from "./live";
import Login from "./pages/Login";
import RobotsPage from "./pages/RobotsPage";
import PosesPage from "./pages/PosesPage";
import MissionsPage from "./pages/MissionsPage";
import RunsPage from "./pages/RunsPage";
import AuditPage from "./pages/AuditPage";
// Blockly and three.js are large: load them only when these pages open
const ModelsPage = lazy(() => import("./pages/ModelsPage"));
const ProgramEditor = lazy(() => import("./pages/ProgramEditor"));

type Tab = "robots" | "models" | "poses" | "missions" | "runs" | "audit";
const TABS: { id: Tab; label: string; adminOnly?: boolean }[] = [
  { id: "robots", label: "手臂" },
  { id: "models", label: "模型與模擬" },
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
  // undefined = mission list; null = new program; number = edit that program
  const [editing, setEditing] = useState<number | null | undefined>(undefined);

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
            <button key={t.id} className={tab === t.id ? "active" : ""} onClick={() => { setTab(t.id); setEditing(undefined); }}>
              {t.label}
            </button>
          ))}
        </nav>
        <span className="muted">{user.name}（{user.role}）</span>
        <button onClick={logout}>登出</button>
      </header>
      <main>
        <Suspense fallback={<p className="muted">載入中…</p>}>
        {tab === "robots" && <RobotsPage user={user} robots={robots} onChanged={loadRobots} />}
        {tab === "models" && <ModelsPage user={user} robots={robots} onRobotsChanged={loadRobots} />}
        {tab === "poses" && <PosesPage user={user} robots={robots} />}
        {tab === "missions" && editing === undefined &&
          <MissionsPage user={user} robots={robots} onStarted={() => setTab("runs")} onEditProgram={setEditing} />}
        {tab === "missions" && editing !== undefined &&
          <ProgramEditor key={editing ?? "new"} user={user} robots={robots} missionId={editing} runUpdate={runUpdate}
            onClose={() => setEditing(undefined)} />}
        {tab === "runs" && <RunsPage user={user} update={runUpdate} />}
        {tab === "audit" && <AuditPage />}
        </Suspense>
      </main>
    </div>
  );
}
