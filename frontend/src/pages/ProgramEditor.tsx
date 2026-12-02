import { useEffect, useRef, useState } from "react";
import * as Blockly from "blockly/core";
import { api, ApiError, can, simulating, time, tokenStore, type Comparison, type ComparisonEntry, type Mission, type Pose,
  type Robot, type RobotModel, type Run, type RunLog, type Scene, type User } from "../api";
import { compile, setPoseOptions, sourceBlockId, starterWorkspace, toolbox } from "../blocks";
import { useRunLogs } from "../live";
import RobotViewer from "../components/RobotViewer";
import RunPanel from "../components/RunPanel";

interface Props {
  user: User;
  robots: Robot[];
  missionId: number | null;   // null = new program
  runUpdate: Run | null;      // latest /topic/runs message from App
  onClose: () => void;
}

/**
 * Block editor (Blockly, Scratch look) + run panel. Runs go to one or more
 * arms in a scene (one after the other). While an arm runs, the executing
 * block is highlighted, the arm moves in 3D with its TCP trail, and "log"
 * blocks print to the console; at the end, failures are pinned on the blocks.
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

  // --- what the 3D view shows: the arm that is running, else the first chosen arm
  const [selection, setSelection] = useState<{ modelIds: number[]; sceneId: number | null }>({ modelIds: [], sceneId: null });
  const [currentModelId, setCurrentModelId] = useState<number | null>(null);
  const [scenes, setScenes] = useState<Scene[]>([]);
  useEffect(() => { api<Scene[]>("/api/scenes").then(setScenes).catch(() => {}); }, []);
  const shownModelId = currentModelId ?? selection.modelIds[0] ?? null;
  const robot = robots.find((r) => r.modelId === shownModelId) ?? null;
  const scene = scenes.find((s) => s.id === (simulating(robot) ? robot!.sceneId : selection.sceneId)) ?? null;

  useEffect(() => {
    setModel(null);
    if (shownModelId != null) api<RobotModel>(`/api/robot-models/${shownModelId}`).then(setModel).catch(() => {});
  }, [shownModelId]);

  /** Comparison progress: follow the arm that is running, collect failures on the blocks at the end. */
  async function onProgress(comparison: Comparison, current: ComparisonEntry | null) {
    const ws = workspace.current;
    if (current) {
      setCurrentModelId(current.modelId);
      if (current.runId != null && current.runId !== run?.id) {
        setLogs([]);
        setTrail([]);
        clearWarnings(ws);
        setRun(await api<Run>(`/api/runs/${current.runId}`));
      }
    }
    if (comparison.status !== "QUEUED" && comparison.status !== "RUNNING" && ws) {
      ws.highlightBlock(null);
      const byBlock = new Map<string, string[]>();
      for (const e of comparison.entries) {
        if (e.failedBlock) byBlock.set(e.failedBlock, [...(byBlock.get(e.failedBlock) ?? []), `${e.modelName}：${e.message ?? "失敗"}`]);
      }
      byBlock.forEach((lines, block) => ws.getBlockById(sourceBlockId(block))?.setWarningText(lines.join("\n")));
    }
  }

  // --- live updates of the run we started
  useEffect(() => {
    if (!runUpdate || !run || runUpdate.id !== run.id) return;
    setRun(runUpdate);
    const ws = workspace.current;
    if (!ws) return;
    const block = runUpdate.currentBlock ? sourceBlockId(runUpdate.currentBlock) : null;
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
  function clearWarnings(ws: Blockly.WorkspaceSvg | null) {
    ws?.getAllBlocks(false).forEach((b) => b.setWarningText(null));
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
        ws.getBlockById(sourceBlockId(err.blockId))?.setWarningText(err.message);
        ws.getBlockById(sourceBlockId(err.blockId))?.select();
      }
      setError(err.message);
      return null;
    }
  }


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
            <RunPanel user={user} prepare={async () => { clearWarnings(workspace.current); return save(); }}
              onProgress={(c, e) => void onProgress(c, e)}
              onSelection={(modelIds, sceneId) => { setSelection({ modelIds, sceneId }); setCurrentModelId(null); }} compact />
            {run && (
              <p className="muted">
                {run.robotName} · Run #{run.id}：<span className={`badge ${run.status.toLowerCase()}`}>{run.status}</span>
                {" "}已移動 {run.currentStep ?? 0} 次　{run.message}
              </p>
            )}
          </div>

          {model ? (
            <div className="card">
              <RobotViewer modelId={model.id} jointNames={model.armJoints.map((j) => j.name)}
                jointValues={robot?.live?.joints?.length === model.armJoints.length ? robot.live.joints : model.params.homePose}
                scene={scene ? { id: scene.id, data: scene.data } : null} trail={trail} height={300} />
              <p className="muted mono">
                {model.name}：{simulating(robot) ? robot?.live?.armStatus ?? "連線中…" : "尚未載入（執行時自動載入）"}
                {robot?.live?.tcp && `　TCP ${robot.live.tcp.xyz.map((v) => (v * 1000).toFixed(0)).join(", ")} mm`}
                {robot?.live?.io?.tool !== undefined && `　夾爪 ${robot.live.io.tool ? "閉合" : "打開"}`}
              </p>
            </div>
          ) : (
            <div className="card muted">選一支手臂就能看到 3D 動作。到「手臂」頁新增手臂。</div>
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
