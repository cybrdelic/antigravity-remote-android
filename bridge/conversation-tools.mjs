import fs from "node:fs";
import path from "node:path";
import { cleanTitle } from "./shared-utils.mjs";

export { cleanTitle };

export function clip(raw, maxLen = 200) {
  const s = String(raw || "");
  if (s.length <= maxLen) return s;
  return `${s.slice(0, Math.max(0, maxLen - 1))}\u2026`;
}

/**
 * Strip VT/ANSI escape sequences and normalize CRLF / standalone CR progress bars.
 */
export function stripAnsi(raw) {
  const s = String(raw || "")
    // OSC sequences (BEL or ST terminated)
    .replace(/\u001b\][^\u0007\u001b]*(?:\u0007|\u001b\\)/g, "")
    // CSI sequences
    .replace(/\u001b\[[0-?]*[ -/]*[@-~]/g, "")
    // Single ESC 2-char sequences
    .replace(/\u001b[@-Z\\-_]/g, "")
    .replace(/\r\n/g, "\n");
  // Collapse carriage-return overwrite progress lines (e.g. Blender / ffmpeg progress bars)
  return s
    .split("\n")
    .map((line) => {
      if (!line.includes("\r")) return line;
      const parts = line.split("\r").filter((p) => p.length > 0);
      return parts.length ? parts[parts.length - 1] : "";
    })
    .join("\n");
}

function safeTaskFileId(taskId) {
  const base = path.basename(String(taskId || "").trim());
  const cleaned = base.replace(/[^a-zA-Z0-9_-]/g, "");
  return cleaned || "";
}

/**
 * Read full tail or byte-offset increment from an arbitrary log/output file safely.
 */
export function readLogFileTail(filePath, { taskId = "", offset = -1, maxBytes = 65536, isRunning = false } = {}) {
  const id = safeTaskFileId(taskId) || String(taskId || "");
  if (!filePath) {
    return {
      ok: false,
      taskId: id,
      exists: false,
      sizeBytes: 0,
      nextOffset: 0,
      mtimeMs: 0,
      running: false,
      content: "",
    };
  }
  let exists = false;
  try { exists = fs.existsSync(filePath) && fs.statSync(filePath).isFile(); } catch {}
  if (!exists) {
    return {
      ok: true,
      taskId: id,
      exists: false,
      sizeBytes: 0,
      nextOffset: 0,
      mtimeMs: 0,
      running: Boolean(isRunning),
      content: "",
    };
  }
  const st = fs.statSync(filePath);
  const sizeBytes = Number(st.size || 0);
  const mtimeMs = Number(st.mtimeMs || 0);
  const cap = Math.max(256, Math.min(262144, Number(maxBytes) || 65536));
  const reqOffset = Number(offset);
  let startPos = 0;
  if (Number.isFinite(reqOffset) && reqOffset >= 0 && reqOffset <= sizeBytes) {
    startPos = Math.max(0, sizeBytes - reqOffset > cap ? sizeBytes - cap : reqOffset);
  } else {
    startPos = Math.max(0, sizeBytes - cap);
  }
  const toRead = Math.max(0, sizeBytes - startPos);
  let text = "";
  if (toRead > 0) {
    const fd = fs.openSync(filePath, "r");
    try {
      const buf = Buffer.alloc(toRead);
      const bytesRead = fs.readSync(fd, buf, 0, toRead, startPos);
      text = stripAnsi(buf.subarray(0, bytesRead).toString("utf8"));
    } finally {
      fs.closeSync(fd);
    }
  }
  const recentlyModified = Date.now() - mtimeMs <= 12000;
  return {
    ok: true,
    taskId: id,
    exists: true,
    sizeBytes,
    nextOffset: sizeBytes,
    mtimeMs,
    running: Boolean(isRunning || recentlyModified),
    content: text,
  };
}

/**
 * Read full tail or byte-offset increment from a conversation task log safely.
 */
export function parseTaskLogTail(convDir, taskId, { offset = -1, maxBytes = 65536, isRunning = false } = {}) {
  const id = safeTaskFileId(taskId);
  if (!id || !convDir) {
    return readLogFileTail("", { taskId, offset, maxBytes, isRunning });
  }
  const logPath = path.join(convDir, ".system_generated", "tasks", `${id}.log`);
  return readLogFileTail(logPath, { taskId: id, offset, maxBytes, isRunning });
}

/**
 * Lightweight SSE hub with per-convId filtering, periodic heartbeats, and burst coalescing.
 */
export function buildSseHub({ heartbeatMs = 12000, coalesceMs = 200 } = {}) {
  const clients = new Set();
  const pendingEmit = new Map();

  function formatEvent(eventType, data) {
    return `event: ${eventType}\ndata: ${JSON.stringify(data)}\n\n`;
  }

  function addClient(req, res, convIdFilter = "") {
    if (req?.socket && typeof req.socket.setKeepAlive === "function") {
      try { req.socket.setKeepAlive(true, 10000); } catch {}
    }
    if (req?.socket && typeof req.socket.setNoDelay === "function") {
      try { req.socket.setNoDelay(true); } catch {}
    }
    if (typeof res.setTimeout === "function") {
      try { res.setTimeout(0); } catch {}
    }
    res.writeHead(200, {
      "Content-Type": "text/event-stream; charset=utf-8",
      "Cache-Control": "no-store, no-transform",
      Connection: "keep-alive",
      "X-Accel-Buffering": "no",
    });
    const client = { res, convId: String(convIdFilter || "") };
    clients.add(client);
    res.write(formatEvent("connected", { ok: true, convId: client.convId, ts: Date.now() }));

    const cleanup = () => {
      clients.delete(client);
    };
    req.on("close", cleanup);
    req.on("error", cleanup);
    return () => {
      cleanup();
      try { res.end(); } catch {}
    };
  }

  function sendNow(eventType, payload = {}) {
    if (!clients.size) return;
    const convId = String(payload.convId || "");
    const frame = formatEvent(eventType, { ...payload, ts: Date.now() });
    for (const c of Array.from(clients)) {
      if (c.res.writableEnded || c.res.destroyed) {
        clients.delete(c);
        continue;
      }
      if (c.convId && convId && c.convId !== convId && eventType !== "conversations_dirty") {
        continue;
      }
      try {
        c.res.write(frame);
      } catch {
        clients.delete(c);
      }
    }
  }

  function emit(eventType, payload = {}) {
    if (!clients.size) return;
    if (eventType === "turn_completed" || eventType === "permission_request" || eventType === "commands_changed") {
      sendNow(eventType, payload);
      return;
    }
    const key = `${eventType}:${payload.convId || "*"}`;
    if (pendingEmit.has(key)) return;
    const timer = setTimeout(() => {
      pendingEmit.delete(key);
      sendNow(eventType, payload);
    }, coalesceMs);
    if (typeof timer.unref === "function") timer.unref();
    pendingEmit.set(key, timer);
  }

  const hb = setInterval(() => {
    if (!clients.size) return;
    for (const c of Array.from(clients)) {
      if (c.res.writableEnded || c.res.destroyed) {
        clients.delete(c);
        continue;
      }
      try {
        c.res.write(": heartbeat\n\n");
      } catch {
        clients.delete(c);
      }
    }
  }, heartbeatMs);
  if (typeof hb.unref === "function") hb.unref();

  return {
    addClient,
    emit,
    sendNow,
    getClientCount: () => clients.size,
    close: () => {
      clearInterval(hb);
      for (const t of pendingEmit.values()) clearTimeout(t);
      pendingEmit.clear();
      for (const c of clients) {
        try { c.res.end(); } catch {}
      }
      clients.clear();
    },
  };
}

/**
 * Build canonical per-provider slash commands list merging SDK commands & built-in runtime actions.
 */
export function listProviderCommands({
  provider = "gemini",
  claudeCommands = [],
  revertPoints = [],
} = {}) {
  const p = String(provider || "gemini").toLowerCase();
  const commands = [];
  const seen = new Set();
  const push = (cmd) => {
    const rawName = String(cmd.name || "").trim().replace(/^\/+/, "");
    if (!rawName || seen.has(rawName)) return;
    seen.add(rawName);
    commands.push({
      name: rawName,
      slash: `/${rawName}`,
      description: String(cmd.description || "").trim(),
      argumentHint: String(cmd.argumentHint || "").trim(),
      scope: String(cmd.scope || "provider"),
      interactive: Boolean(cmd.interactive),
    });
  };

  if (p === "codex") {
    push({ name: "review", description: "Review uncommitted changes, a branch, or a commit", argumentHint: "[uncommitted | base <branch> | commit <sha>]", interactive: true });
    push({ name: "compact", description: "Compact thread context window on Codex" });
    push({ name: "revert", description: "Revert thread back before an earlier user turn", argumentHint: "[turn]", interactive: true });
    push({ name: "steer", description: "Steer the currently running Codex turn", argumentHint: "<instruction>" });
  } else if (p === "claude") {
    if (Array.isArray(claudeCommands)) {
      for (const sc of claudeCommands) {
        if (!sc || !sc.name) continue;
        push({
          name: sc.name,
          description: sc.description || "Claude Code command / skill",
          argumentHint: sc.argumentHint || "",
          scope: "claude-sdk",
        });
      }
    }
    push({ name: "compact", description: "Compact conversation context window on Claude Code" });
    push({ name: "review", description: "Review uncommitted changes in this repository", interactive: true });
  } else {
    push({ name: "btw", description: "Quick side question without modifying chat history", argumentHint: "<question>", interactive: true });
    push({ name: "plan", description: "Plan steps carefully before editing" });
    push({ name: "goal", description: "Autonomous execution until full goal is complete" });
    push({ name: "boost", description: "Deep reasoning and multi-perspective verification" });
  }

  // Always available client/remote utility commands
  push({ name: "queue", description: "Add prompt to persistent send queue", argumentHint: "<prompt>", scope: "client" });
  push({ name: "diff", description: "Open Git & Agent Diff Review sheet", scope: "client", interactive: true });
  push({ name: "files", description: "Browse workspace files", scope: "client", interactive: true });
  push({ name: "find", description: "Search inside this conversation", scope: "client", interactive: true });
  push({ name: "model", description: "Switch provider, model, effort, or continue in another agent", scope: "client", interactive: true });
  push({ name: "usage", description: "Inspect quota limits and token usage", scope: "client", interactive: true });

  return {
    provider: p,
    commands,
    revertPoints: Array.isArray(revertPoints) ? revertPoints : [],
  };
}

/**
 * Distill source conversation transcript + cwd + instruction into a concise cross-provider handoff prompt.
 */
export function buildHandoffPrompt({
  sourceTitle = "",
  sourceProvider = "",
  sourceModel = "",
  cwd = "",
  transcript = null,
  userPrompt = "",
} = {}) {
  const lines = [];
  const headerTitle = cleanTitle(sourceTitle, "Previous conversation");
  const prov = sourceProvider ? `${sourceProvider}${sourceModel ? ` (${sourceModel})` : ""}` : "previous assistant";
  lines.push(`Continuing work handed off from ${prov}: "${headerTitle}".`);
  if (cwd) lines.push(`Working directory: ${cwd}`);

  const timeline = Array.isArray(transcript?.timeline) && transcript.timeline.length
    ? transcript.timeline
    : (Array.isArray(transcript?.items) ? transcript.items : []);
  const recent = timeline.slice(-6);
  const summaryLines = [];
  const touchedFiles = new Set();
  for (const item of recent) {
    if (!item || typeof item !== "object") continue;
    if (Array.isArray(item.filesChanged)) {
      for (const f of item.filesChanged) {
        if (f?.path || f?.name) touchedFiles.add(f.path || f.name);
      }
    }
    const rawText = String(item.text || "").replace(/^\[MOBILE_USER\]\s*/i, "").replace(/\s+/g, " ").trim();
    const qStepTexts = [];
    for (const s of item.activity?.steps || []) {
      if (s?.kind === "question" && Array.isArray(s.questions) && s.questions.length) {
        const qs = s.questions.map((q) => String(q?.question || "").trim()).filter(Boolean);
        if (qs.length) qStepTexts.push(qs.join(" | "));
      }
    }
    const role = item.kind === "user" ? "User" : "Assistant";
    if (rawText) {
      summaryLines.push(`- ${role}: ${clip(rawText, 380)}`);
    }
    if (qStepTexts.length) {
      summaryLines.push(`- ${role} asked: ${clip(qStepTexts.join("; "), 380)}`);
    }
  }

  if (touchedFiles.size) {
    lines.push("", `Recent touched files: ${Array.from(touchedFiles).slice(0, 12).join(", ")}`);
  }
  if (summaryLines.length) {
    lines.push("", "Recent context:", ...summaryLines);
  }
  const trimmedUser = String(userPrompt || "").trim();
  lines.push("", trimmedUser ? `Next task: ${trimmedUser}` : "Continue from the context above and verify the current workspace state.");
  return lines.join("\n");
}
