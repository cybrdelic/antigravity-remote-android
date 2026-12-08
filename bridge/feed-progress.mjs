import fs from "node:fs";
import path from "node:path";

/**
 * Returns mtimeMs (> 0) if a background task log file exists under convDir/.system_generated/tasks
 * and was modified within maxAgeMs; returns 0 otherwise.
 */
export function getActiveTaskLogMtimeMs(convDir, taskId, { maxAgeMs = 900_000, nowMs = Date.now() } = {}) {
  if (!convDir || !taskId) return 0;
  try {
    const shortId = path.basename(String(taskId).trim());
    for (const p of [
      path.join(convDir, ".system_generated", "tasks", `${shortId}.log`),
      path.join(convDir, ".system_generated", "tasks", shortId),
    ]) {
      if (!fs.existsSync(p)) continue;
      const st = fs.statSync(p);
      if (st.isFile() && (nowMs - st.mtimeMs) < maxAgeMs) {
        return Math.round(st.mtimeMs);
      }
    }
  } catch {}
  return 0;
}

/**
 * Inspects parsed transcript tail rows for unfinished non-daemon background tasks
 * whose task logs are still active on disk (even after an intermediate status reply).
 */
export function detectRunningDesktopBackgroundTasks(
  parsedRows,
  {
    convDir = "",
    formatToolPresentGerund = null,
    maxAgeMs = 900_000,
    nowMs = Date.now(),
  } = {},
) {
  const rows = Array.isArray(parsedRows) ? parsedRows : [];
  if (!rows.length) return { runningTasks: [], latestTaskMtimeMs: 0 };

  const taskDoneSet = new Set();
  const candidates = [];
  let pendingToolCalls = [];
  let lastCancelIdx = -1;

  for (let i = 0; i < rows.length; i++) {
    const row = rows[i];
    if (!row || typeof row !== "object") continue;

    if (row.type === "SYSTEM_MESSAGE" && typeof row.content === "string") {
      const doneMatch = row.content.match(/Task id "([^"]+)" (?:finished|was cancell?ed) with result:/);
      if (doneMatch && doneMatch[1]) {
        taskDoneSet.add(doneMatch[1].trim());
        continue;
      }
      if (
        /\b(turn|run|execution|request)\s+(was\s+)?(interrupted|cancelled|canceled|aborted|stopped)\b/i.test(row.content)
      ) {
        lastCancelIdx = i;
        pendingToolCalls = [];
      }
      continue;
    }

    if (row.type === "PLANNER_RESPONSE") {
      pendingToolCalls = Array.isArray(row.tool_calls) ? row.tool_calls.slice() : [];
      continue;
    }

    if (row.type === "GENERIC") {
      if (row.status === "DONE" && typeof row.content === "string") {
        const cancelMatch = row.content.match(/Task "([^"]+)" cancell?ed\./i);
        if (cancelMatch && cancelMatch[1]) {
          taskDoneSet.add(cancelMatch[1].trim());
        }
      }
      const paired = pendingToolCalls.shift();
      if (!paired || !paired.name || paired.name === "update_focus" || paired.name === "update_steps") {
        continue;
      }
      if (row.status === "RUNNING" && typeof row.content === "string") {
        const tm = row.content.match(/task id:\s*([^\s\n]+)/i);
        if (tm && tm[1]) {
          const args = paired?.args || {};
          const isDaemon = Boolean(args.IsDaemon === true || String(args.IsDaemon).toLowerCase() === "true");
          if (!isDaemon) {
            const detail = paired && typeof formatToolPresentGerund === "function"
              ? formatToolPresentGerund(paired.name, args)
              : "";
            candidates.push({
              taskId: tm[1].trim(),
              rowIndex: i,
              focus: detail || "Running background task",
            });
          }
        }
      }
    }
  }

  const runningTasks = [];
  let latestTaskMtimeMs = 0;
  for (const cand of candidates) {
    if (cand.rowIndex <= lastCancelIdx || taskDoneSet.has(cand.taskId)) continue;
    const mtimeMs = getActiveTaskLogMtimeMs(convDir, cand.taskId, { maxAgeMs, nowMs });
    if (mtimeMs > 0) {
      runningTasks.push({ taskId: cand.taskId, focus: cand.focus, mtimeMs });
      if (mtimeMs > latestTaskMtimeMs) latestTaskMtimeMs = mtimeMs;
    }
  }

  return { runningTasks, latestTaskMtimeMs };
}

/**
 * Coordinates cache invalidation, debounced filesystem watchers, and live
 * telemetry enrichment so the Home conversation list reflects progress in
 * real time across Gemini, Codex, and Claude Code.
 */
export function createFeedCoordinator({
  readChatFeed,
  sseHub,
  desktopFeedPreviews = null,
  quickCache = null,
} = {}) {
  const pendingTimers = new Map();
  const recentlyTouchedIds = new Map();

  function markRecentlyTouched(convId) {
    if (!convId) return;
    const now = Date.now();
    recentlyTouchedIds.set(convId, now);
    if (recentlyTouchedIds.size > 64) {
      for (const [k, ts] of recentlyTouchedIds) {
        if (now - ts > 600_000) recentlyTouchedIds.delete(k);
      }
    }
  }

  function invalidateScope(convId = "", scopePrefix = "") {
    if (!readChatFeed) return;
    if (scopePrefix) {
      readChatFeed.invalidate(scopePrefix);
      return;
    }
    if (convId && typeof convId === "string") {
      if (convId.startsWith("provider:native:codex:") || convId.startsWith("provider:codex:")) {
        readChatFeed.invalidate("codex:");
        return;
      }
      if (convId.startsWith("provider:native:claude:") || convId.startsWith("provider:claude:")) {
        readChatFeed.invalidate("claude:");
        return;
      }
    }
    readChatFeed.invalidate();
  }

  function handleBridgeEvent(ev) {
    if (!ev || !ev.type) return;
    if (
      ev.type === "conversations_dirty"
      || ev.type === "turn_completed"
      || ev.type === "permission_request"
      || ev.type === "commands_changed"
    ) {
      invalidateScope(ev.convId || "");
    }
    sseHub?.emit(ev.type, ev);
  }

  function notifyListChanged(convId = "", { scopePrefix = "", extraEvents = [] } = {}) {
    invalidateScope(convId, scopePrefix);
    for (const evt of extraEvents) {
      sseHub?.emit(evt, { convId });
    }
    sseHub?.emit("conversations_dirty", { convId });
  }

  function scheduleDebouncedWatchFire(key, delayMs, fn) {
    if (pendingTimers.has(key)) return;
    const timer = setTimeout(() => {
      pendingTimers.delete(key);
      try { fn(); } catch {}
    }, delayMs);
    if (typeof timer.unref === "function") timer.unref();
    pendingTimers.set(key, timer);
  }

  function watchDirectory({
    dir,
    scopePrefix,
    extractConvId = null,
    emitTranscriptDirty = false,
    delayMs = 220,
    shouldInvalidateFeed = null,
    onChange = null,
  }) {
    if (!dir || !fs.existsSync(dir)) return null;
    try {
      const watcher = fs.watch(dir, { recursive: true }, (_eventType, filename) => {
        const rel = String(filename || "").replace(/\\/g, "/");
        if (!rel) return;
        const convId = extractConvId ? extractConvId(rel) : "";
        if (extractConvId && !convId) return;
        const debounceKey = `${scopePrefix}:${convId || "_all"}`;
        scheduleDebouncedWatchFire(debounceKey, delayMs, () => {
          const allowInvalidate = typeof shouldInvalidateFeed === "function"
            ? Boolean(shouldInvalidateFeed(convId, rel))
            : true;
          if (convId) {
            desktopFeedPreviews?.delete(convId);
            quickCache?.delete(convId);
            markRecentlyTouched(convId);
          }
          if (onChange) onChange(convId, rel);
          if (allowInvalidate) {
            readChatFeed?.invalidate(scopePrefix);
          }
          if (emitTranscriptDirty && convId) {
            sseHub?.emit("transcript_dirty", { convId });
          }
          sseHub?.emit("conversations_dirty", { convId });
        });
      });
      if (typeof watcher.unref === "function") watcher.unref();
      return watcher;
    } catch {
      return null;
    }
  }

  return {
    handleBridgeEvent,
    notifyListChanged,
    watchDirectory,
    recentlyTouchedIds,
  };
}

/**
 * Enriches Antigravity desktop conversations with live quick telemetry.
 * Runs `parseQuick` (stat-signature cached) for running sessions, already cached
 * rows, and the top `maxQuickParse` rows so status badges, step counts, and focus
 * text are never overwritten by generic fallback metadata.
 */
export function enrichDesktopConversations(
  convs,
  {
    parseQuick,
    deriveStatusMetadata,
    quickCache,
    desktopFeedPreviews,
    providerAnnotations,
    extraConvIds = null,
    maxQuickParse = 24,
    nowMs = Date.now(),
  },
) {
  const list = Array.isArray(convs) ? convs : [];
  return list.map((c, idx) => {
    const runState = c?.state?.runState || "RUN_STATE_IDLE";
    const isLive = runState === "RUN_STATE_RUNNING" || runState === "RUN_STATE_CANCELLING";
    const extraTs = extraConvIds?.get ? extraConvIds.get(c.id) : 0;
    const isRecentlyTouched = Boolean(extraTs && (nowMs - extraTs) < 600_000);
    const shouldParseQuick = typeof parseQuick === "function"
      && (isLive || isRecentlyTouched || idx < maxQuickParse || Boolean(quickCache?.has(c.id)));
    let parsedQuick = shouldParseQuick ? parseQuick(c.id, runState) : quickCache?.get(c.id)?.result;
    let effectiveRunState = runState;
    let effectiveUpdateTime = c?.state?.updateTime || "";
    const lsUpdateMs = effectiveUpdateTime ? Date.parse(effectiveUpdateTime) : 0;

    // Overlay fresher local transcript/task mtime & activity when slow desktop LS snapshot lags behind disk.
    if (parsedQuick?.logMtimeMs && (!lsUpdateMs || parsedQuick.logMtimeMs > lsUpdateMs + 1500)) {
      effectiveUpdateTime = new Date(parsedQuick.logMtimeMs).toISOString();
      if (
        effectiveRunState === "RUN_STATE_IDLE"
        && parsedQuick.isPendingTurnActivity
        && (nowMs - parsedQuick.logMtimeMs) < 90_000
      ) {
        effectiveRunState = "RUN_STATE_RUNNING";
        parsedQuick = parseQuick(c.id, effectiveRunState);
      }
    }
    if (effectiveRunState === "RUN_STATE_IDLE" && (parsedQuick?.derivedState === "running" || parsedQuick?.isWorking)) {
      effectiveRunState = "RUN_STATE_RUNNING";
    }

    const baseQuick = parsedQuick
      ? { ...parsedQuick }
      : { ...deriveStatusMetadata(effectiveRunState, {}) };
    delete baseQuick.logMtimeMs;
    delete baseQuick.isPendingTurnActivity;

    const cachedPreview = desktopFeedPreviews?.get(c.id)?.preview || "";
    if (!baseQuick.lastReplySnippet && cachedPreview) {
      baseQuick.lastReplySnippet = cachedPreview;
    }

    const desktopAnn = providerAnnotations?.get(c.id) || {};
    if (desktopAnn.model) {
      baseQuick.activeModel = desktopAnn.model;
    }

    const hasAnnOverrides = Boolean(desktopAnn.model || desktopAnn.effort || desktopAnn.approvalMode);
    const nextState = (c?.state && (effectiveUpdateTime !== (c.state.updateTime || "") || effectiveRunState !== runState))
      ? { ...c.state, runState: effectiveRunState, updateTime: effectiveUpdateTime }
      : c?.state;
    return {
      ...c,
      ...(nextState ? { state: nextState } : {}),
      provider: c.provider || "gemini",
      providerLabel: c.providerLabel || "Gemini",
      source: "desktop",
      ...(hasAnnOverrides
        ? {
            annotations: {
              ...(c.annotations || {}),
              ...(desktopAnn.model ? { model: desktopAnn.model } : {}),
              ...(desktopAnn.effort ? { effort: desktopAnn.effort } : {}),
              ...(desktopAnn.approvalMode ? { approvalMode: desktopAnn.approvalMode } : {}),
            },
          }
        : {}),
      telemetry: baseQuick,
    };
  });
}
