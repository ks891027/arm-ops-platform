import { useEffect, useRef } from "react";
import { Client } from "@stomp/stompjs";
import type { LiveState, Run, RunLog } from "./api";

/**
 * Subscribes to the backend's STOMP topics:
 *   /topic/robots/{id}  live state, pushed by TelemetryPoller every poll
 *   /topic/runs         every mission-run change, pushed by MissionExecutor
 * The JWT goes in the CONNECT frame (browsers cannot set WebSocket headers).
 */
export function useLiveUpdates(
  token: string | null,
  robotIds: number[],
  onRobot: (state: LiveState) => void,
  onRun: (run: Run) => void,
) {
  const handlers = useRef({ onRobot, onRun });
  handlers.current = { onRobot, onRun };
  const ids = robotIds.join(",");

  useEffect(() => {
    if (!token) return;
    const scheme = window.location.protocol === "https:" ? "wss" : "ws";
    const client = new Client({
      brokerURL: `${scheme}://${window.location.host}/ws`,
      connectHeaders: { Authorization: `Bearer ${token}` },
      reconnectDelay: 3000,
    });
    client.onConnect = () => {
      for (const id of ids ? ids.split(",") : []) {
        client.subscribe(`/topic/robots/${id}`, (m) => handlers.current.onRobot(JSON.parse(m.body)));
      }
      client.subscribe("/topic/runs", (m) => handlers.current.onRun(JSON.parse(m.body)));
    };
    client.activate();
    return () => { void client.deactivate(); };
  }, [token, ids]);
}

/** Console output of one run: /topic/runs/{id}/logs. */
export function useRunLogs(token: string | null, runId: number | null, onLog: (log: RunLog) => void) {
  const handler = useRef(onLog);
  handler.current = onLog;

  useEffect(() => {
    if (!token || runId == null) return;
    const scheme = window.location.protocol === "https:" ? "wss" : "ws";
    const client = new Client({
      brokerURL: `${scheme}://${window.location.host}/ws`,
      connectHeaders: { Authorization: `Bearer ${token}` },
      reconnectDelay: 3000,
    });
    client.onConnect = () => {
      client.subscribe(`/topic/runs/${runId}/logs`, (m) => handler.current(JSON.parse(m.body)));
    };
    client.activate();
    return () => { void client.deactivate(); };
  }, [token, runId]);
}
