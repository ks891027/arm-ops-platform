import { useEffect, useState } from "react";
import { api, can, deg, mm, rad, simulating, type Motion, type Pose, type Robot, type RobotModel, type Scene, type SimParams, type User } from "../api";
import RobotViewer from "../components/RobotViewer";
import { statusClass, statusText } from "./ArmsPage";

interface Props {
  user: User;
  model: RobotModel;
  robot: Robot | null; // its simulator instance, live state from the WebSocket
  scenes: Scene[];
  onBack: () => void;
  onModelChanged: (m: RobotModel) => void;
  onDeleted: () => void;
  onRobotsChanged: () => void;
}

interface RuntimeModel { status: string; error: string | null; warnings: string[] }

/** One arm: 3D simulation, hand control, shared poses, simulation parameters. */
export default function ArmDetail({ user, model, robot, scenes, onBack, onModelChanged, onDeleted, onRobotsChanged }: Props) {
  const editable = can.operate(user);
  const on = simulating(robot);
  const live = on ? robot!.live : null;
  const status = live?.armStatus ?? "";
  const ready = on && !!live?.online && !/^(loading|unloaded)/.test(status) && status !== "failed:model_error";
  const moving = status.startsWith("executing");
  const jointNames = model.armJoints.map((j) => j.name);
  const home = model.params.homePose ?? model.armJoints.map((j) => clamp(0, j.lower, j.upper));

  const [sceneId, setSceneId] = useState<number | null>(robot?.sceneId ?? null);
  const [target, setTarget] = useState<number[]>(live?.joints?.length === jointNames.length ? live.joints : home);
  const [velocity, setVelocity] = useState(30);
  const [step, setStep] = useState(20);
  const [motion, setMotion] = useState<Motion>("PTP");
  const [runtime, setRuntime] = useState<RuntimeModel | null>(null);
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");

  useEffect(() => { if (robot?.sceneId !== undefined && on) setSceneId(robot.sceneId); }, [robot?.sceneId, on]);

  // what the simulator says about the loaded model (load errors, collision warnings)
  useEffect(() => {
    if (!on || !robot) { setRuntime(null); return; }
    if (status.startsWith("loading")) return;
    api<RuntimeModel>(`/api/robots/${robot.id}/simulation`).then(setRuntime).catch(() => {});
  }, [on, robot?.id, status.startsWith("loading")]); // eslint-disable-line react-hooks/exhaustive-deps

  const scene = scenes.find((s) => s.id === (on ? robot!.sceneId : sceneId)) ?? null;
  // simulating: the 3D view shows the simulated arm; otherwise it previews the sliders
  const shownJoints = ready && live?.joints?.length === jointNames.length ? live.joints : target;

  // after every motion, the sliders follow the arm (so the next jog starts from there)
  const [wasMoving, setWasMoving] = useState(false);
  useEffect(() => {
    if (wasMoving && !moving && live?.joints?.length === jointNames.length) setTarget(live.joints);
    setWasMoving(moving);
  }, [moving]); // eslint-disable-line react-hooks/exhaustive-deps

  async function act(what: () => Promise<unknown>, done?: string) {
    setError("");
    setMessage("");
    try {
      await what();
      if (done) setMessage(done);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  const start = () => act(async () => {
    await api(`/api/robot-models/${model.id}/simulate`, { method: "POST", json: { sceneId } });
    onRobotsChanged();
  }, "模擬啟動中：產生 MoveIt 設定並載入（約 5–20 秒）。");
  const stop = () => act(async () => {
    await api(`/api/robots/${robot!.id}/simulation/stop`, { method: "POST" });
    onRobotsChanged();
  }, "已停止模擬，模擬器已釋放。");
  const reload = () => act(() => api(`/api/robots/${robot!.id}/simulation/reload`, { method: "POST" }), "重新載入中…");
  const move = (body: object) => act(() => api(`/api/robots/${robot!.id}/move`, { method: "POST", json: { velocity, ...body } }));

  return (
    <section>
      <div className="card row">
        <div className="row" style={{ justifyContent: "flex-start" }}>
          <button onClick={onBack}>← 所有手臂</button>
          <h3 style={{ margin: 0 }}>{model.name}</h3>
          <span className="badge">{model.armJoints.length} 軸</span>
          <span className={`badge ${on ? statusClass(status) : ""}`}>{on ? statusText(status) : "未啟動模擬"}</span>
        </div>
        <div className="row" style={{ justifyContent: "flex-end" }}>
          <label className="inline">場景
            <select value={sceneId ?? ""} disabled={!editable || moving}
              onChange={(e) => {
                const next = e.target.value ? Number(e.target.value) : null;
                setSceneId(next);
                if (on) void act(() => api(`/api/robot-models/${model.id}/simulate`, { method: "POST", json: { sceneId: next } }),
                  "換場景：重新載入中…");
              }}>
              <option value="">只有地板</option>
              {scenes.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
            </select>
          </label>
          {editable && !on && <button className="primary" onClick={() => void start()}>▶ 啟動模擬</button>}
          {editable && on && <button onClick={() => void reload()} disabled={moving}>重新載入</button>}
          {editable && on && <button onClick={() => void stop()} disabled={moving}>停止模擬</button>}
        </div>
      </div>
      {error && <p className="error">{error}</p>}
      {message && <p className="muted">{message}</p>}
      {runtime?.status === "error" && <p className="error">模型載入失敗：{runtime.error}</p>}

      <div className="model-grid">
        <div className="stack">
          <div className="card">
            <RobotViewer modelId={model.id} jointNames={jointNames} jointValues={shownJoints}
              scene={scene ? { id: scene.id, data: scene.data } : null} height={420} />
            <p className="muted mono">
              {on ? status || "連線中…" : "未啟動：3D 顯示滑桿位置（預覽，不做碰撞檢查）"}
              {live?.tcp && `　TCP ${live.tcp.xyz.map(mm).join(", ")} mm　RPY ${live.tcp.rpy.map((v) => deg(v).toFixed(0)).join(", ")}°`}
              {live?.io?.tool !== undefined && `　夾爪 ${live.io.tool ? "閉合" : "打開"}`}
            </p>
          </div>

          <div className="card">
            <h4>移動手臂</h4>
            {model.armJoints.map((j, i) => {
              const lo = j.lower ?? -Math.PI, hi = j.upper ?? Math.PI;
              return (
                <div key={j.name} className="slider-row">
                  <span className="mono" title={j.name}>{j.name}</span>
                  <input type="range" min={lo} max={hi} step={0.001} value={target[i] ?? 0}
                    onChange={(e) => setTarget(target.map((v, k) => (k === i ? Number(e.target.value) : v)))} />
                  <input type="number" className="mono" step={1} value={Math.round(deg(target[i] ?? 0) * 10) / 10}
                    onChange={(e) => setTarget(target.map((v, k) => (k === i ? clamp(rad(Number(e.target.value)), lo, hi) : v)))} />
                </div>
              );
            })}
            <div className="row" style={{ justifyContent: "flex-start", marginTop: 8 }}>
              <label className="inline">速度 %
                <input type="number" min={1} max={100} value={velocity} onChange={(e) => setVelocity(Number(e.target.value))} style={{ width: 70 }} />
              </label>
              <label className="inline">方式
                <select value={motion} onChange={(e) => setMotion(e.target.value as Motion)}>
                  <option value="PTP">PTP 點到點</option><option value="LIN">LIN 直線</option><option value="FREE">FREE 自動避障</option>
                </select>
              </label>
              {editable && <button className="primary" disabled={!ready || moving}
                onClick={() => void move({ type: "joint", joints: target, motion })}>移動到滑桿位置</button>}
              <button disabled={!live?.joints?.length} onClick={() => live && setTarget(live.joints)}>讀取目前位置</button>
              <button onClick={() => setTarget(home)}>滑桿回 Home</button>
            </div>
            {editable && (
              <>
                <div className="row" style={{ justifyContent: "flex-start", marginTop: 8 }}>
                  <span className="muted small">直線微動（場景座標）</span>
                  <select value={step} onChange={(e) => setStep(Number(e.target.value))}>
                    {[1, 5, 20, 50, 100].map((v) => <option key={v} value={v}>{v} mm</option>)}
                  </select>
                  {(["X", "Y", "Z"] as const).map((axis, k) => [-1, 1].map((sign) => (
                    <button key={axis + sign} disabled={!ready || moving}
                      onClick={() => void move({ type: "relative", motion: "LIN",
                        xyz: [0, 1, 2].map((i) => (i === k ? (sign * step) / 1000 : 0)) })}>
                      {axis}{sign > 0 ? "+" : "−"}
                    </button>
                  )))}
                </div>
                <div className="row" style={{ justifyContent: "flex-start", marginTop: 8 }}>
                  <button disabled={!ready || moving} onClick={() => void act(() =>
                    api(`/api/robots/${robot!.id}/io`, { method: "POST", json: { pin: "tool", state: live?.io?.tool ? 0 : 1 } }))}>
                    夾爪：{live?.io?.tool ? "打開" : "閉合"}
                  </button>
                  <button disabled={!on} onClick={() => void act(() => api(`/api/robots/${robot!.id}/stop`, { method: "POST" }))}>■ 停止動作</button>
                  {!on && <span className="muted small">啟動模擬後才能真的移動（含碰撞與可達性檢查）。</span>}
                </div>
              </>
            )}
          </div>
        </div>

        <div className="stack">
          <PoseTable user={user} model={model} robot={robot} ready={ready && !moving} target={target}
            onLoad={setTarget} onMove={(body) => void move(body)} />
          <ParamsCard user={user} model={model} target={target} onSaved={(m) => {
            onModelChanged(m);
            setMessage(on ? "參數已儲存。按「重新載入」讓模擬器套用。" : "參數已儲存。");
          }} />
          {(model.warnings.length > 0 || (runtime?.warnings.length ?? 0) > 0) && (
            <div className="card">
              <h4>檢查提醒</h4>
              <ul className="warnings">
                {model.warnings.map((w) => <li key={w}>{w}</li>)}
                {runtime?.warnings.map((w) => <li key={"rt" + w}>模擬器：{w}</li>)}
              </ul>
            </div>
          )}
          {can.admin(user) && (
            <div className="card row">
              <span className="muted">刪除手臂會保留它的執行紀錄。</span>
              <button onClick={() => {
                if (confirm(`刪除手臂 ${model.name}？`)) {
                  void act(async () => { await api(`/api/robot-models/${model.id}`, { method: "DELETE" }); onDeleted(); });
                }
              }}>刪除手臂</button>
            </div>
          )}
        </div>
      </div>
    </section>
  );
}

/** Shared poses: any arm can go to a pose's tool position; joint angles only fit arms with as many joints. */
function PoseTable({ user, model, robot, ready, target, onLoad, onMove }: {
  user: User; model: RobotModel; robot: Robot | null; ready: boolean; target: number[];
  onLoad: (joints: number[]) => void; onMove: (body: object) => void;
}) {
  const [poses, setPoses] = useState<Pose[]>([]);
  const [name, setName] = useState("");
  const [error, setError] = useState("");
  const editable = can.operate(user);
  const n = model.armJoints.length;
  const load = () => api<Pose[]>("/api/poses").then(setPoses).catch((e) => setError(e.message));
  useEffect(() => { void load(); }, []);

  async function save(fromArm: boolean) {
    setError("");
    if (!name.trim()) { setError("先輸入姿態名稱"); return; }
    try {
      await api(fromArm ? "/api/poses/teach" : "/api/poses", { method: "POST",
        json: fromArm ? { name, robotId: robot!.id } : { name, joints: target, modelId: model.id } });
      setName("");
      await load();
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function remove(p: Pose) {
    if (!confirm(`刪除姿態 ${p.name}？（所有手臂共用）`)) return;
    try {
      await api(`/api/poses/${p.id}`, { method: "DELETE" });
      await load();
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <div className="card">
      <h4>姿態表 <span className="muted small">（所有手臂共用）</span></h4>
      {editable && (
        <div className="row" style={{ justifyContent: "flex-start" }}>
          <input value={name} onChange={(e) => setName(e.target.value)} placeholder="姿態名稱" maxLength={100} />
          <button className="primary" disabled={!ready} onClick={() => void save(true)} title="存下模擬手臂現在的關節角和工具位置">儲存目前姿態</button>
          <button onClick={() => void save(false)} title="只存滑桿的關節角（沒有工具位置）">存滑桿值</button>
        </div>
      )}
      {error && <p className="error">{error}</p>}
      <table className="poses">
        <thead><tr><th>名稱</th><th>來源</th><th>工具位置 mm</th><th></th></tr></thead>
        <tbody>
          {poses.map((p) => {
            const fits = p.joints.length === n;
            return (
              <tr key={p.id}>
                <td>{p.name}<div className="muted small">{p.joints.length} 軸</div></td>
                <td className="small">{p.modelName ?? "手動輸入"}</td>
                <td className="mono small">{p.tcp ? p.tcp.xyz.map(mm).join(", ") : "—"}</td>
                <td>
                  <div className="row" style={{ justifyContent: "flex-end", gap: 4 }}>
                    {editable && p.tcp && <button disabled={!ready} title="工具移到同一個位置（任何手臂）"
                      onClick={() => onMove({ type: "pose", xyz: p.tcp!.xyz, rpy: p.tcp!.rpy, motion: "PTP" })}>到工具位置</button>}
                    {editable && <button disabled={!ready || !fits} title={fits ? "用同樣的關節角" : ""}
                      onClick={() => onMove({ type: "joint", joints: p.joints, motion: "PTP" })}>到關節角</button>}
                    <button disabled={!fits} onClick={() => onLoad(p.joints)}>載入滑桿</button>
                    {editable && <button onClick={() => void remove(p)}>✕</button>}
                  </div>
                  {!fits && <div className="error small">軸數不符：此姿態 {p.joints.length} 軸，這支手臂 {n} 軸（只能用工具位置）</div>}
                </td>
              </tr>
            );
          })}
          {poses.length === 0 && <tr><td colSpan={4} className="muted">還沒有姿態。移動手臂後按「儲存目前姿態」。</td></tr>}
        </tbody>
      </table>
    </div>
  );
}

/** Simulation parameters, each with what it means. */
function ParamsCard({ user, model, target, onSaved }: { user: User; model: RobotModel; target: number[]; onSaved: (m: RobotModel) => void }) {
  const [params, setParams] = useState<SimParams>(model.params);
  const [error, setError] = useState("");
  const [openHelp, setOpenHelp] = useState(false);
  const editable = can.operate(user);
  const links = model.structure.links.map((l) => l.name);
  const setTcp = (i: number, v: number) => setParams({ ...params, tcpOffset: params.tcpOffset.map((x, k) => (k === i ? v : x)) });

  async function save() {
    setError("");
    try {
      onSaved(await api<RobotModel>(`/api/robot-models/${model.id}/params`, { method: "PUT", json: params }));
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <div className="card">
      <div className="row">
        <h4>模擬參數</h4>
        <button onClick={() => setOpenHelp(!openHelp)}>{openHelp ? "收起說明" : "這些是什麼？"}</button>
      </div>
      {openHelp && (
        <dl className="help">
          <dt>Base link</dt><dd>規劃群組的起點，通常是手臂底座（URDF 的根）。</dd>
          <dt>Tip link</dt><dd>規劃群組的終點：手臂最後一軸的法蘭（例如 tool0）。系統會自動猜，夾爪分岔前那一節。</dd>
          <dt>TCP 偏移</dt><dd>工具中心點（Tool Center Point）相對 tip link 的位置與角度。裝了夾爪或噴頭時，填「工具尖端」離法蘭多遠。積木裡的 X/Y/Z 和直線移動，都是指這個點。</dd>
          <dt>Home</dt><dd>模擬開始時的關節角，也是「回 Home」積木的目標。全部 0° 常是奇異點（手臂伸直），要設一個正常的姿勢。</dd>
          <dt>最大角加速度</dt><dd>URDF 只有速度限制、沒有加速度；這個值決定動作起停多快（PTP/LIN 規劃器需要）。</dd>
          <dt>允許碰撞的 link 組合</dt><dd>碰撞檢查預設只略過「相鄰」和「固定連在一起」的 link。若兩個 link 一直貼在一起（例如夾爪兩根手指），每個姿態都會被判定碰撞；確定無害才加進來。</dd>
          <dt>場景</dt><dd>地板、桌子、障礙物、手臂安裝位置不在這裡，而是在「場景」頁設定，所有手臂共用。</dd>
        </dl>
      )}
      <div className="form-grid">
        <label>Base link（起點）
          <select value={params.baseLink} disabled={!editable} onChange={(e) => setParams({ ...params, baseLink: e.target.value })}>
            {links.map((n) => <option key={n}>{n}</option>)}
          </select>
        </label>
        <label>Tip link（法蘭 / tool0）
          <select value={params.tipLink} disabled={!editable} onChange={(e) => setParams({ ...params, tipLink: e.target.value })}>
            {links.map((n) => <option key={n}>{n}</option>)}
          </select>
        </label>
      </div>
      <p className="muted small">TCP 偏移（從 tip link 算起）</p>
      <div className="joints">
        {["X mm", "Y mm", "Z mm"].map((label, i) => (
          <label key={label}>{label}<input type="number" step="1" disabled={!editable} value={mm(params.tcpOffset[i])}
            onChange={(e) => setTcp(i, Number(e.target.value) / 1000)} /></label>
        ))}
        {["R °", "P °", "Y °"].map((label, i) => (
          <label key={label}>{label}<input type="number" step="1" disabled={!editable} value={Math.round(deg(params.tcpOffset[i + 3]))}
            onChange={(e) => setTcp(i + 3, rad(Number(e.target.value)))} /></label>
        ))}
      </div>
      <div className="form-grid">
        <label>最大角加速度 rad/s²
          <input type="number" step="0.1" min={0.1} max={50} disabled={!editable} value={params.maxAcceleration}
            onChange={(e) => setParams({ ...params, maxAcceleration: Number(e.target.value) })} />
        </label>
        <div>
          <div className="muted small">Home：{params.homePose ? params.homePose.map((v) => deg(v).toFixed(0) + "°").join(", ") : "全部 0°"}</div>
          {editable && <button onClick={() => setParams({ ...params, homePose: target })}>把滑桿位置設為 Home</button>}
        </div>
      </div>
      <p className="muted small">允許碰撞的 link 組合</p>
      {params.allowedCollisions.map((pair, i) => (
        <div key={i} className="row" style={{ justifyContent: "flex-start" }}>
          <span className="mono">{pair[0]} ↔ {pair[1]}</span>
          {editable && <button onClick={() => setParams({ ...params, allowedCollisions: params.allowedCollisions.filter((_, k) => k !== i) })}>✕</button>}
        </div>
      ))}
      {editable && <PairPicker links={links} onAdd={(a, b) => setParams({ ...params, allowedCollisions: [...params.allowedCollisions, [a, b]] })} />}
      {error && <p className="error">{error}</p>}
      {editable && <div className="row" style={{ marginTop: 12 }}><button className="primary" onClick={() => void save()}>儲存參數</button></div>}
    </div>
  );
}

function PairPicker({ links, onAdd }: { links: string[]; onAdd: (a: string, b: string) => void }) {
  const [a, setA] = useState(links[0] ?? "");
  const [b, setB] = useState(links[1] ?? "");
  return (
    <div className="row" style={{ justifyContent: "flex-start" }}>
      <select value={a} onChange={(e) => setA(e.target.value)}>{links.map((n) => <option key={n}>{n}</option>)}</select>
      <select value={b} onChange={(e) => setB(e.target.value)}>{links.map((n) => <option key={n}>{n}</option>)}</select>
      <button onClick={() => a !== b && onAdd(a, b)}>加入</button>
    </div>
  );
}

function clamp(v: number, lo: number | null, hi: number | null) {
  return Math.min(Math.max(v, lo ?? -Infinity), hi ?? Infinity);
}
