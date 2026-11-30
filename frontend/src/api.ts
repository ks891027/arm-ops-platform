// Typed wrapper around the backend REST API.

export type Role = "VIEWER" | "OPERATOR" | "ADMIN";
export type Speed = "LOW" | "HIGH";
export type RunStatus = "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED" | "CANCELED";

export interface User { id: number; name: string; email: string; role: Role }
export type Motion = "PTP" | "LIN" | "FREE";
export interface TcpPose { xyz: number[]; rpy: number[] }
export interface LiveState {
  robotId: number; online: boolean; armStatus: string | null; joints: number[];
  tcp: TcpPose | null; io: Record<string, number>; error: string | null; updatedAt: string;
}
/** The simulator instance of one robot model; baseUrl is set while it is simulating. */
export interface Robot {
  id: number; name: string; baseUrl: string | null; enabled: boolean; modelId: number | null; sceneId: number | null;
  live: LiveState | null;
}
export const simulating = (r: Robot | null | undefined) => !!r && r.enabled && !!r.baseUrl;

/** Units: metres and radians (the UI shows mm and degrees). */
export interface SimParams {
  baseLink: string; tipLink: string; tcpOffset: number[]; homePose: number[] | null;
  maxAcceleration: number; allowedCollisions: string[][];
}

export type Shape = "box" | "cylinder" | "sphere" | "mesh";
/** World frame, metres and radians. size: box xyz / cylinder radius+length / sphere radius. */
export interface SceneObject {
  name: string; shape: Shape; size: number[] | null; position: number[]; rpy: number[] | null;
  mesh: string | null; scale: number[] | null; color: string | null;
}
export interface SceneData { mount: number[]; floor: boolean; objects: SceneObject[] }
export interface Scene {
  id: number; name: string; description: string | null; data: SceneData; files: { name: string; sizeBytes: number }[];
  createdAt: string; updatedAt: string;
}
export const EMPTY_SCENE: SceneData = { mount: [0, 0, 0, 0, 0, 0], floor: true, objects: [] };
export interface Sample { id: string; name: string; vendor: string; package?: string; license: string }
export interface ArmJoint { name: string; type: string; lower: number | null; upper: number | null; velocity: number | null }
export interface UrdfLink { name: string; hasVisual: boolean; hasCollision: boolean; meshes: string[] }
export interface RobotModel {
  id: number; name: string; robotName: string; urdfPath: string; fileCount: number; sizeBytes: number;
  warnings: string[]; params: SimParams; armJoints: ArmJoint[];
  structure: { robotName: string; links: UrdfLink[]; joints: { name: string; type: string; parent: string; child: string }[] };
  createdAt: string; updatedAt: string;
}
export interface RuntimeSlot { url: string; robotId: number | null; robotName: string | null; modelId: number | null; sceneId: number | null }
export interface RunLog { id: number; runId: number; blockId: string | null; level: string; message: string; createdAt: string }
export interface RobotEvent { id: number; robotId: number; status: string; previousStatus: string | null; createdAt: string }
/** Shared by all arms: joints (same joint count only) and the tool pose in the world, if taught on an arm. */
export interface Pose {
  id: number; name: string; joints: number[]; tcp: TcpPose | null; modelId: number | null; modelName: string | null;
  createdAt: string;
}
export interface MissionStep { order: number; poseId: number; poseName: string; speed: Speed }
export interface Mission {
  id: number; name: string; description: string | null; kind: "steps" | "program"; steps: MissionStep[];
  program: unknown | null; workspace: object | null; createdAt: string; updatedAt: string | null;
}
export interface Run {
  id: number; missionId: number; missionName: string; robotId: number; robotName: string;
  modelId: number | null; sceneId: number | null; comparisonId: number | null;
  status: RunStatus; currentStep: number | null; totalSteps: number; currentBlock: string | null; message: string | null;
  requestedBy: number | null; createdAt: string | null; startedAt: string | null; finishedAt: string | null;
}
export interface ComparisonEntry {
  modelId: number; modelName: string; robotId: number | null; runId: number | null;
  status: "PENDING" | "LOADING" | "RUNNING" | "SUCCEEDED" | "FAILED" | "CANCELED";
  message: string | null; failedBlock: string | null; moves: number | null; seconds: number | null;
}
export interface Comparison {
  id: number; missionId: number; missionName: string | null; sceneId: number | null; sceneName: string | null;
  status: "QUEUED" | "RUNNING" | "DONE" | "CANCELED" | "FAILED"; entries: ComparisonEntry[];
  createdAt: string; finishedAt: string | null;
}
export interface Attachment { id: number; runId: number; filename: string; contentType: string; sizeBytes: number; createdAt: string }
export interface AuditLog {
  id: number; actorId: number | null; actorEmail: string | null; action: string;
  targetType: string | null; targetId: string | null; detail: string | null; createdAt: string;
}
export interface Page<T> { content: T[]; page: { size: number; number: number; totalElements: number; totalPages: number } }

const TOKEN_KEY = "armops.token";

// The token lives in localStorage so a page reload keeps you logged in.
// Trade-off: readable by any script on the page (XSS). An HttpOnly cookie
// (like the store project's refresh token) is the stricter alternative.
export const tokenStore = {
  get(): string | null {
    try { return localStorage.getItem(TOKEN_KEY); } catch { return null; }
  },
  set(token: string) {
    try { localStorage.setItem(TOKEN_KEY, token); } catch { /* private mode: session only */ }
  },
  clear() {
    try { localStorage.removeItem(TOKEN_KEY); } catch { /* ignore */ }
  },
};

export class ApiError extends Error {
  constructor(public status: number, message: string, public blockId?: string) { super(message); }
}

type Options = Omit<RequestInit, "body"> & { json?: unknown; body?: BodyInit };

export async function api<T>(path: string, options: Options = {}): Promise<T> {
  const headers = new Headers(options.headers);
  const token = tokenStore.get();
  if (token) headers.set("Authorization", `Bearer ${token}`);
  let body = options.body;
  if (options.json !== undefined) {
    headers.set("Content-Type", "application/json");
    body = JSON.stringify(options.json);
  }
  const response = await fetch(path, { ...options, headers, body });
  if (!response.ok) {
    const { message, blockId } = await errorDetails(response);
    throw new ApiError(response.status, message, blockId);
  }
  if (response.status === 204) return undefined as T;
  return (await response.json()) as T;
}

async function errorDetails(response: Response): Promise<{ message: string; blockId?: string }> {
  try {
    const data = await response.json();
    if (typeof data.error === "string") return { message: data.error, blockId: data.blockId };
    // validation errors: {"field": "message", ...}
    return { message: Object.entries(data).map(([field, msg]) => `${field}: ${msg}`).join("; ") };
  } catch {
    return { message: `${response.status} ${response.statusText}` };
  }
}

async function errorMessage(response: Response): Promise<string> {
  return (await errorDetails(response)).message;
}

/** Downloads need the Authorization header, so fetch the blob and hand it to the browser. */
export async function download(path: string, filename: string) {
  const token = tokenStore.get();
  const response = await fetch(path, { headers: token ? { Authorization: `Bearer ${token}` } : {} });
  if (!response.ok) throw new ApiError(response.status, await errorMessage(response));
  const url = URL.createObjectURL(await response.blob());
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}

export const can = {
  operate: (user: User) => user.role === "OPERATOR" || user.role === "ADMIN",
  admin: (user: User) => user.role === "ADMIN",
};

export const deg = (rad: number) => (rad * 180) / Math.PI;
export const mm = (m: number) => Math.round(m * 1000);
export const rad = (deg: number) => (deg * Math.PI) / 180;
export const time = (iso: string | null) => (iso ? new Date(iso).toLocaleString() : "—");
