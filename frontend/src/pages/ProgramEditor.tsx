import { useEffect, useMemo, useRef, useState } from "react";
import * as Blockly from "blockly/core";
import { api, ApiError, can, time, tokenStore, type Mission, type Pose, type Robot, type RobotModel, type Run, type RunLog, type User } from "../api";
import { compile, setPoseOptions, starterWorkspace, toolbox } from "../blocks";
import { useRunLogs } from "../live";
import RobotViewer from "../components/RobotViewer";

interface Props {
  user: User;
  robots: Robot[];
  missionId: number | null;   // null = new program
  runUpdate: Run | null;      // latest /topic/runs message from App
  onClose: () => void;
}

/**
 * Block editor (Blockly, Scratch look) + run panel. While a run is active the
 * executing block is highlighted, the simulated arm moves in 3D with its TCP
 * trail, and "log" blocks print to the console.
 */
export default function ProgramEditor({ user, robots, missionId, runUpdate, onClose }: Props) {
  const area = useRef<HTMLDivElement>(null);
  const workspace = useRef<Blockly.WorkspaceSvg | null>(null);
  const [id, setId] = useState<number | null>(missionId);
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const [ready, setReady] = useState(false);
  const [robotId, setRobotId] = useState<number | null>(null);
  const [run, setRun] = useState<Run | null>(null);
  const [logs, setLogs] = useState<RunLog[]>([]);
  const [trail, setTrail] = useState<number[][]>([]);
  const [model, setModel] = useState<RobotModel | null>(null);
  const editable = can.operate(user);

  // --- workspace: load poses (for the dropdown), the program, then inject Blockly
  useEffect(() => {
    let disposed = false;
    (async () => {
      try {
        const poses = await api<Pose[]>("/api/poses");
        setPoseOptions(poses);
        let state: object = starterWorkspace;
        if (missionId != null) {
          const mission = await api<Mission>(`/api/missions/${missionId}`);
          setName(mission.name);
          setDescription(mission.description ?? "");
          if (mission.workspace) state = mission.workspace;
        } else {
          setName(`新程式 ${new Date().toLocaleString()}`);
        }
        if (disposed) return;
        const ws = Blockly.inject(area.current!, {
          toolbox,
          media: "/blockly-media/",     // served by us (public/), not fetched from the internet
          renderer: "zelos",            // the Scratch look
          readOnly: !editable,
          grid: { spacing: 24, length: 3, colour: "#d6dde6", snap: true },
          zoom: { controls: true, wheel: true, startScale: 0.8 },
          trashcan: true,
          move: { scrollbars: true, drag: true, wheel: false },
        });
        Blockly.serialization.workspaces.load(state, ws);
        workspace.current = ws;
        setReady(true);
      } catch (e) {
        setError((e as Error).message);
      }
    })();
    return () => {
      disposed = true;
      workspace.current?.dispose();
      workspace.current = null;
    };
  }, [missionId, editable]);

  // Blockly needs to be told when its container changes size
  useEffect(() => {
    if (!area.current) return;
    const observer = new ResizeObserver(() => workspace.current && Blockly.svgResize(workspace.current));
    observer.observe(area.current);
    return () => observer.disconnect();
  }, []);

  // --- robot to run on: prefer simulated ones
  const runnable = useMemo(() => robots.filter((r) => r.enabled), [robots]);
  useEffect(() => {
    if (robotId == null && runnable.length) setRobotId((runnable.find((r) => r.modelId) ?? runnable[0]).id);
  }, [runnable, robotId]);
  const robot = robots.find((r) => r.id === robotId) ?? null;

  useEffect(() => {
    setModel(null);
    if (robot?.modelId) api<RobotModel>(`/api/robot-models/${robot.modelId}`).then(setModel).catch(() => {});
  }, [robot?.modelId]);

  // --- live updates of the run we started
  useEffect(() => {
    if (!runUpdate || !run || runUpdate.id !== run.id) return;
    setRun(runUpdate);
    const ws = workspace.current;
    if (!ws) return;
    const block = runUpdate.currentBlock?.split("#")[0] ?? null;
    if (runUpdate.status === "RUNNING") {
      ws.highlightBlock(block);
    } else {
      ws.highlightBlock(null);
      if (runUpdate.status === "FAILED" && block) {
        ws.getBlockById(block)?.setWarningText(runUpdate.message ?? "失敗");
        ws.getBlockById(block)?.select();
      }
    }
  }, [runUpdate, run?.id]);

  useRunLogs(tokenStore.get(), run?.id ?? null, (log) => setLogs((ls) => [...ls, log]));

  // TCP trail while the run is active
  useEffect(() => {
    const tcp = robot?.live?.tcp;
    if (run?.status === "RUNNING" && tcp) {
      setTrail((t) => {
        const last = t[t.length - 1];
        if (last && Math.hypot(last[0] - tcp.xyz[0], last[1] - tcp.xyz[1], last[2] - tcp.xyz[2]) < 0.002) return t;
        return [...t.slice(-2000), tcp.xyz];
      });
    }
  }, [robot?.live, run?.status]);

  // --- actions
  function clearWarnings(ws: Blockly.WorkspaceSvg) {
    ws.getAllBlocks(false).forEach((b) => b.setWarningText(null));
  }

  async function save(): Promise<number | null> {
    const ws = workspace.current;
    if (!ws) return null;
    setError("");
    setMessage("");
    clearWarnings(ws);
    const { program, errors } = compile(ws);
    if (errors.length) {
      errors.forEach((e) => e.blockId && ws.getBlockById(e.blockId)?.setWarningText(e.message));
      if (errors[0].blockId) ws.getBlockById(errors[0].blockId)?.select();
      setError(`有 ${errors.length} 個積木需要修正：${errors[0].message}`);
      return null;
    }
    const body = { name, description, program, workspace: Blockly.serialization.workspaces.save(ws) };
    try {
      const saved = id == null
        ? await api<Mission>("/api/missions/programs", { method: "POST", json: body })
        : await api<Mission>(`/api/missions/${id}/program`, { method: "PUT", json: body });
      setId(saved.id);
      setMessage(`已儲存 ${time(saved.updatedAt)}`);
      return saved.id;
    } catch (e) {
      const err = e as ApiError;
      if (err.blockId) {
        ws.getBlockById(err.blockId.split("#")[0])?.setWarningText(err.message);
        ws.getBlockById(err.blockId.split("#")[0])?.select();
      }
      setError(err.message);
      return null;
    }
  }

  async function saveAndRun() {
    const missionId = await save();
    if (missionId == null || robotId == null) return;
    setLogs([]);
    setTrail([]);
    try {
      const started = await api<Run>(`/api/missions/${missionId}/runs`, { method: "POST", json: { robotId } });
      setRun(started);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function stop() {
    if (run) await api(`/api/runs/${run.id}/cancel`, { method: "POST" }).catch((e) => setError(e.message));
  }

  const running = run?.status === "RUNNING" || run?.status === "QUEUED";

  return (
    <section className="editor">
      <div className="card row">
        <div className="row" style={{ flex: 1, justifyContent: "flex-start" }}>
          <button onClick={onClose}>← 返回</button>
          <input value={name} onChange={(e) => setName(e.target.value)} maxLength={100} style={{ minWidth: 260 }} disabled={!editable} />
          <input value={description} onChange={(e) => setDescription(e.target.value)} maxLength={500}
            placeholder="說明（選填）" style={{ flex: 1 }} disabled={!editable} />
        </div>
        {editable && <button onClick={() => void save()} disabled={!ready}>儲存</button>}
      </div>
      {(error || message) && <p className={error ? "error" : "muted"}>{error || message}</p>}

      <div className="editor-grid">
        <div className="card blockly-host">
          <div ref={area} className="blockly-area" />
        </div>

        <div className="editor-side">
          <div className="card">
            <h3>執行</h3>
            <label>手臂
              <select value={robotId ?? ""} onChange={(e) => setRobotId(Number(e.target.value))}>
                {runnable.map((r) => (
                  <option key={r.id} value={r.id}>{r.name}{r.modelId ? "（模擬）" : ""}{r.live?.online ? "" : "（離線）"}</option>
                ))}
              </select>
            </label>
            <div className="row" style={{ marginTop: 8 }}>
              {editable && <button className="primary" onClick={() => void saveAndRun()} disabled={!ready || running || robotId == null}>▶ 儲存並執行</button>}
              {editable && <button onClick={() => void stop()} disabled={!running}>■ 停止</button>}
            </div>
            {run && (
              <p className="muted">
                Run #{run.id}：<span className={`badge ${run.status.toLowerCase()}`}>{run.status}</span>
                {" "}已移動 {run.currentStep ?? 0} 次　{run.message}
              </p>
            )}
          </div>

          {robot?.modelId && model ? (
            <div className="card">
              <RobotViewer modelId={robot.modelId} jointNames={model.armJoints.map((j) => j.name)}
                jointValues={robot.live?.joints?.length ? robot.live.joints : model.params.homePose}
                params={model.params} trail={trail} height={300} />
              <p className="muted mono">
                {robot.live?.armStatus ?? "—"}
                {robot.live?.tcp && `　TCP ${robot.live.tcp.xyz.map((v) => (v * 1000).toFixed(0)).join(", ")} mm`}
                {robot.live?.io?.tool !== undefined && `　夾爪 ${robot.live.io.tool ? "閉合" : "打開"}`}
              </p>
            </div>
          ) : (
            <div className="card muted">選一台模擬手臂就能看到 3D 動作。在「模型」頁上傳 URDF 並建立模擬手臂。</div>
          )}

          <div className="card console">
            <h3>主控台</h3>
            {logs.length === 0 && <p className="muted">「輸出訊息」積木和錯誤會出現在這裡。</p>}
            {logs.map((l) => (
              <div key={l.id} className={l.level === "ERROR" ? "error mono" : "mono"}>
                <span className="muted">{new Date(l.createdAt).toLocaleTimeString()}</span> {l.message}
              </div>
            ))}
          </div>
        </div>
      </div>
    </section>
  );
}
