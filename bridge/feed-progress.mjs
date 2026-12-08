import fs from "node:fs";

/**
 * Coordinates cache invalidation, debounced filesystem watchers, and live
 * telemetry enrichment so the Home conversation list reflects progress in
 * real time across Gemini, Codex, and Claude Code.
 */
export function createFeedCoordinator({
  readChatFeed,
  sseHub,
  desktopFeedPreviews = null,
} = {}) {
  const pendingTimers = new Map();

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
          if (convId && desktopFeedPreviews) {
            desktopFeedPreviews.delete(convId);
          }
          if (onChange) onChange(convId, rel);
          readChatFeed?.invalidate(scopePrefix);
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
    maxQuickParse = 24,
    nowMs = Date.now(),
  },
) {
  const list = Array.isArray(convs) ? convs : [];
  return list.map((c, idx) => {
    const runState = c?.state?.runState || "RUN_STATE_IDLE";
    const isLive = runState === "RUN_STATE_RUNNING" || runState === "RUN_STATE_CANCELLING";
    const shouldParseQuick = typeof parseQuick === "function"
      && (isLive || idx < maxQuickParse || Boolean(quickCache?.has(c.id)));
    let parsedQuick = shouldParseQuick ? parseQuick(c.id, runState) : quickCache?.get(c.id)?.result;
    let effectiveRunState = runState;
    let effectiveUpdateTime = c?.state?.updateTime || "";
    const lsUpdateMs = effectiveUpdateTime ? Date.parse(effectiveUpdateTime) : 0;

    // Overlay fresher local transcript mtime/activity when slow desktop LS snapshot lags behind disk writes.
    if (parsedQuick?.logMtimeMs && (!lsUpdateMs || parsedQuick.logMtimeMs > lsUpdateMs + 1500)) {
      effectiveUpdateTime = new Date(parsedQuick.logMtimeMs).toISOString();
      if (
        effectiveRunState === "RUN_STATE_IDLE"
        && parsedQuick.isPendingTurnActivity
        && (nowMs - parsedQuick.logMtimeMs) < 20_000
      ) {
        effectiveRunState = "RUN_STATE_RUNNING";
        parsedQuick = parseQuick(c.id, effectiveRunState);
      }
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
