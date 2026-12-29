"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import {
  applyOperation,
  computeOperationTimestamp,
  createInitialState,
  normalizeTime,
  reconcilePending,
  type Operation,
  type State,
} from "./session";

// v1 has no owner. Never attach its cached state or queue to a login.
const STORAGE_KEY = "huici-workspace-v2:";
const MAX_PENDING_OPERATIONS = 200;

export type SyncStatus = "connecting" | "synced" | "saving" | "offline" | "local";
type Snapshot = { state: State; revision: number; updatedAt: number };

export function useAttention() {
  const [state, setState] = useState<State>(createInitialState);
  const [workspace, setWorkspace] = useState("");
  const [sync, setSync] = useState<SyncStatus>("connecting");
  const [error, setError] = useState("");
  const [now, setNow] = useState(Date.now);
  const stateRef = useRef(state);
  const pending = useRef<Operation[]>([]);
  const inFlight = useRef<AbortController | null>(null);
  const mounted = useRef(false);
  const active = useRef("");

  const commit = useCallback((next: State) => {
    stateRef.current = next;
    setState(next);
    try {
      pending.current = pending.current.slice(-MAX_PENDING_OPERATIONS);
      localStorage.setItem(STORAGE_KEY + active.current, JSON.stringify({ state: next, pending: pending.current }));
    } catch {
      setError("浏览器存储空间不足，请先保留重要念头。");
    }
  }, []);

  const switchWorkspace = useCallback((key: string) => {
    if (active.current === key) return;
    active.current = key;
    pending.current = [];
    let next = createInitialState();
    try {
      const saved = key && JSON.parse(localStorage.getItem(STORAGE_KEY + key) || "null");
      if (saved?.state && Array.isArray(saved.state.notes) && Array.isArray(saved.state.history)) {
        next = normalizeTime(saved.state, Date.now());
        pending.current = Array.isArray(saved.pending) ? saved.pending.slice(-MAX_PENDING_OPERATIONS) : [];
      }
    } catch {
      /* A damaged local cache starts an empty workspace. */
    }
    stateRef.current = next;
    setState(next);
    setWorkspace(key);
    setError("");
  }, []);

  const synchronize = useCallback(async (recheck = false) => {
    if (!mounted.current || (inFlight.current && !recheck)) return;
    inFlight.current?.abort();
    const controller = new AbortController();
    inFlight.current = controller;
    const { signal } = controller;
    try {
      let response = await fetch("/api/state", {
        cache: "no-store",
        signal: AbortSignal.any([signal, AbortSignal.timeout(10_000)]),
      });
      signal.throwIfAborted();
      if (response.status === 401) {
        switchWorkspace("guest");
        setSync("local");
        return;
      }
      if (!response.ok) throw new Error("同步暂时不可用");
      const initial = await response.json() as Snapshot & { owner: string };
      signal.throwIfAborted();
      const owner = initial.owner;
      if (!owner || typeof owner !== "string") throw new Error("无法确认同步账号");
      switchWorkspace("user:" + owner);
      let snapshot: Snapshot = initial;
      while (pending.current.length) {
        setSync("saving");
        const operation = pending.current[0];
        response = await fetch("/api/state", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ operation, expectedOwner: owner }),
          signal: AbortSignal.any([signal, AbortSignal.timeout(10_000)]),
        });
        signal.throwIfAborted();
        if (!response.ok) {
          if (response.status === 401 || response.status === 412) {
            switchWorkspace("");
            setSync("connecting");
            return;
          }
          if (response.status >= 400 && response.status < 500 && response.status !== 429) {
            const rejected = await response.json() as { error?: string };
            signal.throwIfAborted();
            pending.current.shift();
            const reconciled = reconcilePending(snapshot.state, pending.current, Date.now());
            pending.current = reconciled.remaining;
            commit(reconciled.state);
            setError(rejected.error || "另一端的任务已变化，这次操作未能同步。");
            continue;
          }
          throw new Error("同步暂时不可用");
        }
        snapshot = await response.json() as Snapshot;
        signal.throwIfAborted();
        pending.current.shift();
        const reconciled = reconcilePending(snapshot.state, pending.current, Date.now());
        pending.current = reconciled.remaining;
        commit(reconciled.state);
      }
      commit(snapshot.state);
      setSync("synced");
    } catch {
      if (signal.aborted) return;
      setSync(!active.current ? "connecting" : active.current === "guest" ? "local" : "offline");
    } finally {
      if (inFlight.current === controller) inFlight.current = null;
    }
  }, [commit, switchWorkspace]);

  useEffect(() => {
    mounted.current = true;
    void Promise.resolve().then(() => {
      if (mounted.current) void synchronize();
    });
    const clock = window.setInterval(() => setNow(Date.now()), 1000);
    const poll = window.setInterval(() => {
      if (document.visibilityState === "visible") void synchronize();
    }, 4000);
    const wake = () => {
      setNow(Date.now());
      void synchronize(true);
    };
    window.addEventListener("online", wake);
    window.addEventListener("focus", wake);
    document.addEventListener("visibilitychange", wake);
    return () => {
      mounted.current = false;
      inFlight.current?.abort();
      inFlight.current = null;
      window.clearInterval(clock);
      window.clearInterval(poll);
      window.removeEventListener("online", wake);
      window.removeEventListener("focus", wake);
      document.removeEventListener("visibilitychange", wake);
    };
  }, [synchronize]);

  const dispatch = useCallback((type: Operation["type"], payload: Record<string, unknown> = {}) => {
    if (!workspace || workspace !== active.current) {
      setError("正在确认账号，请稍后重试。");
      return false;
    }
    const isSessionScoped = !["start", "update-note", "delete-note", "tick"].includes(type);
    const sessionPayload = isSessionScoped
      ? { sessionId: stateRef.current.session?.id ?? null, ...payload }
      : payload;
    const occurredAt = isSessionScoped
      ? computeOperationTimestamp(stateRef.current.session?.lastEventAt, Date.now())
      : Date.now();
    const operation: Operation = {
      id: crypto.randomUUID(),
      type,
      payload: sessionPayload,
      occurredAt,
    };
    try {
      const next = applyOperation(stateRef.current, operation, Math.max(Date.now(), occurredAt));
      if (workspace !== "guest") pending.current.push(operation);
      commit(next);
      if (workspace !== "guest") {
        setSync("saving");
        void synchronize();
      }
      return true;
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "这次操作没有完成，请重试。");
      return false;
    }
  }, [commit, synchronize, workspace]);

  return {
    state: normalizeTime(state, now),
    workspace,
    ready: !!workspace,
    sync,
    now,
    error,
    clearError: () => setError(""),
    dispatch,
    synchronize,
  };
}
