import { spawn } from "node:child_process";
import fs from "node:fs";
import fsp from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { codexUsage } from "./provider-usage.mjs";
import { normalizeApprovalMode } from "./provider-settings.mjs";
import {
  buildTurnOutcomeEvent,
  cleanTitle as stripTitle,
  clip,
  collectLocalMediaRefsFromText,
  CYBRREMOTE_MEDIA_INSTRUCTIONS,
  inferContextLimit,
  resolveLocalMediaFileEntry,
  sha32,
  stringifyCompact,
  toIsoFromMs,
  toIsoFromSeconds,
} from "./shared-utils.mjs";

const CLIENT_INFO = {
  name: "cybrremote",
  title: "CYBR Remote",
  version: "2.5.0",
};

const MAX_LINE_BUFFER_BYTES = 32 * 1024 * 1024;

export function isValidCodexModelId(model) {
  const m = String(model || "").trim();
  if (!m || m === "<synthetic>") return false;
  const low = m.toLowerCase();
  if (low === "codex") return false;
  if (
    low.startsWith("claude-")
    || low.startsWith("gemini-")
    || low.includes("orchestrator")
    || low === "opus"
    || low === "sonnet"
    || low === "haiku"
    || low === "default"
    || low === "pro"
    || low === "flash"
    || low === "flash_lite"
    || low === "flash-lite"
  ) {
    return false;
  }
  return low.startsWith("gpt-") || low.includes("codex") || /^o[134](?:-|$)/.test(low);
}

export function sanitizeCodexModel(candidate, fallback = "") {
  if (isValidCodexModelId(candidate)) return String(candidate).trim();
  if (isValidCodexModelId(fallback)) return String(fallback).trim();
  return "";
}

export function codexConvId(rawThreadId) {
  return `provider:native:codex:${sha32(rawThreadId)}`;
}

const cleanTitle = (raw, fallback = "Codex session") => stripTitle(raw, fallback, { maxLen: 88, stripXml: true });
const inferCodexContextLimit = (model) => inferContextLimit(model, 258400);

function countDiffLines(diff) {
  let added = 0;
  let removed = 0;
  if (typeof diff !== "string") return { added, removed };
  for (const line of diff.split(/\r?\n/)) {
    if (line.startsWith("+++") || line.startsWith("---")) continue;
    if (line.startsWith("+")) added++;
    else if (line.startsWith("-")) removed++;
  }
  return { added, removed };
}

function approvalToCodex(mode) {
  const m = normalizeApprovalMode(mode, "ask");
  if (m === "yolo") {
    return { approvalPolicy: "never", sandbox: "danger-full-access" };
  }
  if (m === "auto") {
    return { approvalPolicy: "never", sandbox: "workspace-write" };
  }
  if (m === "plan") {
    return { approvalPolicy: "on-request", sandbox: "read-only" };
  }
  return { approvalPolicy: "on-request", sandbox: "workspace-write" };
}

function mapCommandStepMeta(item) {
  const actions = Array.isArray(item.commandActions) ? item.commandActions : [];
  let kind = "command";
  let label = item.status === "inProgress" ? "Running" : "Ran";
  let isReadOnly = false;

  if (actions.length > 0 && actions.every((a) => a && (a.type === "read" || a.type === "listFiles" || a.type === "search"))) {
    isReadOnly = true;
    if (actions.some((a) => a.type === "search")) {
      kind = "search";
      label = item.status === "inProgress" ? "Searching" : "Searched";
    } else {
      kind = "read";
      label = item.status === "inProgress" ? "Reading" : "Read";
    }
  }
  const status = item.status === "inProgress"
    ? "RUNNING"
    : (item.status === "completed" ? "DONE" : "ERROR");
  const cmdSummary = clip(String(item.command || "").replace(/\s+/g, " ").trim() || "Shell command", 120);
  const exitSuffix = item.status === "failed" && typeof item.exitCode === "number" ? ` (exit ${item.exitCode})` : "";
  const out = item.aggregatedOutput ? clip(item.aggregatedOutput, 1600) : (exitSuffix ? `Exited with code ${item.exitCode}` : "");

  return {
    name: `cmd:${item.id}`,
    kind,
    label,
    summary: cmdSummary + exitSuffix,
    filePath: "",
    fileName: "",
    isReadOnly,
    isDaemon: false,
    addedLines: 0,
    removedLines: 0,
    diffSnippet: "",
    args: clip([item.command, item.cwd ? `cwd: ${item.cwd}` : ""].filter(Boolean).join("\n"), 800),
    output: out,
    status,
    subagentConvId: "",
    questions: [],
    media: [],
  };
}

function parseUserMessageItem(item, convId, mediaGallery, referencedPaths, ts) {
  const parts = [];
  const media = [];
  for (const part of Array.isArray(item.content) ? item.content : []) {
    if (!part || typeof part !== "object") continue;
    if (part.type === "text" && typeof part.text === "string" && part.text.trim()) {
      parts.push(part.text);
    } else if ((part.type === "localImage" || part.type === "image") && typeof part.path === "string" && part.path) {
      referencedPaths.add(path.normalize(part.path));
      const urlPath = `/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(part.path)}&raw=1`;
      const m = {
        name: path.basename(part.path) || "image",
        path: part.path,
        mimeType: "image/png",
        urlPath,
        thumbUrlPath: urlPath,
      };
      media.push(m);
      mediaGallery.push(m);
    } else if (part.type === "mention" && part.name) {
      parts.push(`@${part.name}`);
    }
  }
  return {
    kind: "user",
    timestamp: toIsoFromMs(item.startedAtMs) || ts || "",
    model: "",
    text: parts.join("\n").trim(),
    isLive: false,
    wasStopped: false,
    activity: null,
    filesChanged: [],
    artifacts: [],
    media,
  };
}

function ensureAssistantTurnState(convModel, ts) {
  return {
    kind: "assistant",
    timestamp: ts || "",
    model: convModel || "codex",
    text: "",
    textParts: [],
    isLive: false,
    wasStopped: false,
    activity: {
      durationSec: 0,
      exploredCount: 0,
      thoughts: [],
      steps: [],
    },
    filesChanged: [],
    artifacts: [],
    media: [],
    _stepsById: new Map(),
  };
}

function applyCodexItemToAssistantTurn(item, turn, ctx) {
  const { convId, mediaGallery, artifactsGallery, filesChangedMap, subagentsMap, referencedPaths, activeSteps, baseDirs = [] } = ctx;
  const type = item?.type;
  if (!type) return;

  if (item.completedAtMs) turn.timestamp = toIsoFromMs(item.completedAtMs) || turn.timestamp;
  else if (item.startedAtMs && !turn.timestamp) turn.timestamp = toIsoFromMs(item.startedAtMs);

  if (type === "reasoning") {
    const segs = [
      ...(Array.isArray(item.summary) ? item.summary : []),
      ...(Array.isArray(item.content) ? item.content : []),
    ].map((s) => String(s || "").trim()).filter(Boolean);
    if (segs.length) {
      turn.activity.thoughts.push(segs.join("\n\n"));
    }
    return;
  }

  if (type === "agentMessage") {
    const txt = String(item.text || "").trim();
    if (txt) {
      turn.textParts.push(txt);
      turn.text = turn.textParts.join("\n\n");
      for (const ref of collectLocalMediaRefsFromText(txt)) {
        const entry = resolveLocalMediaFileEntry({
          rawPath: ref.path,
          caption: ref.caption,
          convId,
          baseDirs,
          referencedPaths,
        });
        if (!entry) continue;
        if (!turn.media.some((x) => (x.path || x.urlPath) === entry.path)) turn.media.push(entry);
        if (!mediaGallery.some((x) => (x.path || x.urlPath) === entry.path)) mediaGallery.push(entry);
      }
    }
    if (Array.isArray(item.questions) && item.questions.length) {
      turn.activity.steps.push({
        name: `q:${item.id}`,
        kind: "question",
        label: "Asked question",
        summary: clip(item.questions[0]?.question || "Input requested", 100),
        filePath: "",
        fileName: "",
        isReadOnly: true,
        isDaemon: false,
        addedLines: 0,
        removedLines: 0,
        diffSnippet: "",
        args: "",
        output: "",
        status: "DONE",
        subagentConvId: "",
        questions: item.questions.map((q) => ({
          id: q.id || "",
          header: q.header || "",
          question: q.question || "",
          options: Array.isArray(q.options) ? q.options : [],
        })),
        media: [],
      });
    }
    return;
  }

  if (type === "plan") {
    const txt = String(item.text || "").trim();
    if (txt) {
      const art = {
        name: "Implementation Plan",
        title: "Implementation Plan",
        kind: "plan",
        path: `plan://${item.id}`,
        uri: `plan://${item.id}`,
        sizeBytes: Buffer.byteLength(txt, "utf8"),
        content: txt,
        snippet: clip(txt, 200),
      };
      turn.artifacts.push(art);
      artifactsGallery.push(art);
      turn.activity.steps.push({
        name: `plan:${item.id}`,
        kind: "plan",
        label: "Plan",
        summary: cleanTitle(txt.split(/\r?\n/)[0] || "Execution plan", "Execution plan"),
        filePath: "",
        fileName: "",
        isReadOnly: true,
        isDaemon: false,
        addedLines: 0,
        removedLines: 0,
        diffSnippet: "",
        args: "",
        output: clip(txt, 4000),
        status: "DONE",
        subagentConvId: "",
        questions: [],
        media: [],
      });
      if (!activeSteps.length) {
        const bullets = txt.split(/\r?\n/).filter((l) => /^\s*(?:[-*]|\d+\.)\s+/.test(l)).slice(0, 12);
        for (const b of bullets) {
          activeSteps.push({
            title: b.replace(/^\s*(?:[-*]|\d+\.)\s+/, "").trim(),
            status: "completed",
          });
        }
      }
    }
    return;
  }

  if (type === "commandExecution") {
    const step = mapCommandStepMeta(item);
    turn.activity.steps.push(step);
    if (step.isReadOnly) turn.activity.exploredCount++;
    return;
  }

  if (type === "fileChange") {
    const status = item.status === "inProgress" ? "RUNNING" : (item.status === "completed" ? "DONE" : "ERROR");
    for (const chg of Array.isArray(item.changes) ? item.changes : []) {
      const filePath = String(chg.path || "");
      if (!filePath) continue;
      referencedPaths.add(path.normalize(filePath));
      const { added, removed } = countDiffLines(chg.diff || "");
      const fileName = path.basename(filePath);
      const existing = filesChangedMap.get(filePath) || {
        path: filePath,
        name: fileName,
        addedLines: 0,
        removedLines: 0,
        action: chg.kind === "add" ? "created" : (chg.kind === "delete" ? "deleted" : "edited"),
      };
      existing.addedLines += added;
      existing.removedLines += removed;
      filesChangedMap.set(filePath, existing);
      if (!turn.filesChanged.includes(filePath)) turn.filesChanged.push(filePath);
      turn.activity.steps.push({
        name: `edit:${item.id}:${fileName}`,
        kind: "edit",
        label: chg.kind === "add" ? "Created" : (chg.kind === "delete" ? "Deleted" : "Edited"),
        summary: fileName,
        filePath,
        fileName,
        isReadOnly: false,
        isDaemon: false,
        addedLines: added,
        removedLines: removed,
        diffSnippet: clip(chg.diff || "", 1800),
        args: filePath,
        output: "",
        status,
        subagentConvId: "",
        questions: [],
        media: [],
      });
    }
    return;
  }

  if (type === "webSearch") {
    turn.activity.exploredCount++;
    turn.activity.steps.push({
      name: `web:${item.id}`,
      kind: "search",
      label: "Web search",
      summary: clip(item.query || "Web lookup", 120),
      filePath: "",
      fileName: "",
      isReadOnly: true,
      isDaemon: false,
      addedLines: 0,
      removedLines: 0,
      diffSnippet: "",
      args: stringifyCompact(item.action, 800),
      output: "",
      status: "DONE",
      subagentConvId: "",
      questions: [],
      media: [],
    });
    return;
  }

  if (type === "mcpToolCall") {
    const isReadOnly = Boolean(item.readOnlyHint);
    if (isReadOnly) turn.activity.exploredCount++;
    const status = item.status === "inProgress" ? "RUNNING" : (item.status === "completed" ? "DONE" : "ERROR");
    turn.activity.steps.push({
      name: `mcp:${item.id}`,
      kind: isReadOnly ? "read" : "tool",
      label: `MCP · ${item.server || "server"}`,
      summary: item.tool || "tool",
      filePath: "",
      fileName: "",
      isReadOnly,
      isDaemon: false,
      addedLines: 0,
      removedLines: 0,
      diffSnippet: "",
      args: stringifyCompact(item.arguments, 1200),
      output: stringifyCompact(item.error || item.result, 2400),
      status,
      subagentConvId: "",
      questions: [],
      media: [],
    });
    return;
  }

  if (type === "dynamicToolCall" || type === "functionCallOutput") {
    const name = item.tool || item.name || "tool";
    const status = item.status === "inProgress" ? "RUNNING" : (item.status === "failed" ? "ERROR" : "DONE");
    turn.activity.steps.push({
      name: `dyn:${item.id}`,
      kind: "tool",
      label: item.namespace ? `${item.namespace}.${name}` : name,
      summary: name,
      filePath: "",
      fileName: "",
      isReadOnly: false,
      isDaemon: false,
      addedLines: 0,
      removedLines: 0,
      diffSnippet: "",
      args: stringifyCompact(item.arguments, 1200),
      output: stringifyCompact(item.contentItems ?? item.output, 2400),
      status,
      subagentConvId: "",
      questions: [],
      media: [],
    });
    return;
  }

  if (type === "collabAgentToolCall" || type === "subAgentActivity") {
    const targetRaw = type === "subAgentActivity"
      ? item.agentThreadId
      : (Array.isArray(item.receiverThreadIds) ? item.receiverThreadIds[0] : "");
    const targetConvId = targetRaw ? codexConvId(targetRaw) : "";
    const role = type === "subAgentActivity"
      ? `${item.kind || "subagent"}${item.model ? ` (${item.model})` : ""}`
      : `${item.tool || "subagent"}${item.model ? ` (${item.model})` : ""}`;
    const summary = clip(item.prompt || item.agentPath || role, 100);
    const status = item.status === "inProgress" ? "RUNNING" : (item.status === "failed" ? "ERROR" : "DONE");
    turn.activity.steps.push({
      name: `sub:${item.id}`,
      kind: "subagent",
      label: "Subagent",
      summary,
      filePath: item.agentPath || "",
      fileName: item.agentPath ? path.basename(item.agentPath) : "",
      isReadOnly: true,
      isDaemon: false,
      addedLines: 0,
      removedLines: 0,
      diffSnippet: "",
      args: stringifyCompact({ model: item.model, effort: item.reasoningEffort, target: targetRaw }, 600),
      output: stringifyCompact(item.agentsStates, 1200),
      status,
      subagentConvId: targetConvId,
      questions: [],
      media: [],
    });
    if (targetConvId) {
      subagentsMap.set(targetConvId, {
        id: targetConvId,
        rawThreadId: targetRaw,
        role,
        status: status === "RUNNING" ? "Running" : "Completed",
        derivedState: status === "RUNNING" ? "running" : "idle",
        focus: summary,
        stepCount: 0,
        updateTime: turn.timestamp,
      });
    }
    return;
  }

  if (type === "imageView" && item.path) {
    referencedPaths.add(path.normalize(item.path));
    const urlPath = `/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(item.path)}&raw=1`;
    const m = {
      name: path.basename(item.path),
      path: item.path,
      mimeType: "image/png",
      urlPath,
      thumbUrlPath: urlPath,
    };
    turn.media.push(m);
    mediaGallery.push(m);
    turn.activity.exploredCount++;
    turn.activity.steps.push({
      name: `img:${item.id}`,
      kind: "read",
      label: "Viewed image",
      summary: m.name,
      filePath: item.path,
      fileName: m.name,
      isReadOnly: true,
      isDaemon: false,
      addedLines: 0,
      removedLines: 0,
      diffSnippet: "",
      args: item.path,
      output: "",
      status: "DONE",
      subagentConvId: "",
      questions: [],
      media: [m],
    });
    return;
  }

  if (type === "contextCompaction") {
    turn.activity.steps.push({
      name: `cmp:${item.id}`,
      kind: "status",
      label: "Compacted context",
      summary: "Conversation history compacted",
      filePath: "",
      fileName: "",
      isReadOnly: true,
      isDaemon: false,
      addedLines: 0,
      removedLines: 0,
      diffSnippet: "",
      args: "",
      output: "",
      status: "DONE",
      subagentConvId: "",
      questions: [],
      media: [],
    });
  }
}

async function readTokenUsageFromRollout(filePath) {
  if (!filePath || !fs.existsSync(filePath)) return null;
  let fh;
  try {
    fh = await fsp.open(filePath, "r");
    const st = await fh.stat();
    const tailBytes = Math.min(st.size, 256 * 1024);
    if (tailBytes <= 0) return null;
    const buf = Buffer.allocUnsafe(tailBytes);
    await fh.read(buf, 0, tailBytes, st.size - tailBytes);
    const lines = buf.toString("utf8").split(/\r?\n/);
    for (let i = lines.length - 1; i >= 0; i--) {
      const line = lines[i].trim();
      if (!line || !line.includes("token_count")) continue;
      try {
        const rec = JSON.parse(line);
        const info = rec?.payload?.type === "token_count" ? rec.payload.info : null;
        if (!info) continue;
        return {
          total: info.total_token_usage || {},
          last: info.last_token_usage || {},
          modelContextWindow: Number(info.model_context_window || 0),
        };
      } catch {}
    }
  } catch {} finally {
    try { await fh?.close(); } catch {}
  }
  return null;
}

export async function detectCodexExternalActivityFromFile(filePath, nowMs = Date.now()) {
  if (!filePath || !fs.existsSync(filePath)) return { working: false, focus: "", startedMs: 0, openCallCount: 0, statSig: "" };
  let fh;
  try {
    fh = await fsp.open(filePath, "r");
    const st = await fh.stat();
    const mtime = Math.round(st.mtimeMs);
    const statSig = `${mtime}:${st.size}`;
    if (!mtime || (nowMs - mtime) > 900_000) {
      return { working: false, focus: "", startedMs: 0, openCallCount: 0, statSig };
    }
    const tailBytes = Math.min(st.size, 64 * 1024);
    if (tailBytes <= 0) return { working: false, focus: "", startedMs: 0, openCallCount: 0, statSig };
    const buf = Buffer.allocUnsafe(tailBytes);
    await fh.read(buf, 0, tailBytes, st.size - tailBytes);
    const lines = buf.toString("utf8").split(/\r?\n/);
    const startIdx = st.size > tailBytes ? 1 : 0;

    let activeTurn = false;
    let startedMs = mtime;
    const openCalls = new Map();
    for (let i = startIdx; i < lines.length; i++) {
      const line = lines[i].trim();
      if (!line) continue;
      let rec;
      try { rec = JSON.parse(line); } catch { continue; }
      const tsMs = rec.timestamp ? (Date.parse(rec.timestamp) || mtime) : mtime;
      if (rec.type === "event_msg" && rec.payload) {
        const pt = rec.payload.type;
        if (pt === "task_started" || pt === "turn_started") {
          activeTurn = true;
          startedMs = tsMs;
          openCalls.clear();
        } else if (pt === "task_complete" || pt === "turn_complete" || pt === "turn_aborted") {
          activeTurn = false;
          openCalls.clear();
        }
      } else if (rec.type === "response_item" && rec.payload) {
        const pt = rec.payload.type;
        if ((pt === "function_call" || pt === "custom_tool_call") && rec.payload.call_id) {
          openCalls.set(String(rec.payload.call_id), { name: String(rec.payload.name || "tool"), startedMs: tsMs });
        } else if ((pt === "function_call_output" || pt === "custom_tool_call_output") && rec.payload.call_id) {
          openCalls.delete(String(rec.payload.call_id));
        }
      }
    }

    if (openCalls.size > 0) {
      const latest = Array.from(openCalls.values()).at(-1);
      return {
        working: true,
        focus: `Running ${latest?.name || "tool"}…`,
        startedMs: latest?.startedMs || startedMs,
        openCallCount: openCalls.size,
        statSig,
      };
    }
    if (activeTurn && (nowMs - mtime) < 45_000) {
      return { working: true, focus: "Working in Codex…", startedMs, openCallCount: 0, statSig };
    }
    return { working: false, focus: "", startedMs: 0, openCallCount: 0, statSig };
  } catch {
    return { working: false, focus: "", startedMs: 0, openCallCount: 0, statSig: "" };
  } finally {
    try { await fh?.close(); } catch {}
  }
}

export class CodexManager {
  constructor({
    exe = "",
    timeoutMs = 18000,
    annotations = null,
    providerSettings = null,
    onRateLimits = null,
    onTurnCompleted = null,
    onEvent = null,
    spawnProcess = spawn,
  } = {}) {
    this.exe = String(exe || "").trim();
    this.timeoutMs = timeoutMs;
    this.annotations = annotations;
    this.providerSettings = providerSettings;
    this.onRateLimits = onRateLimits;
    this.onTurnCompleted = onTurnCompleted;
    this.onEvent = onEvent;
    this.spawnProcess = spawnProcess;

    this.proc = null;
    this.initialized = false;
    this.initPromise = null;
    this.nextRpcId = 1;
    this.pending = new Map();
    this.chunks = [];
    this.chunksBytes = 0;
    this.discardingOversizeLine = false;

    // rawId -> meta record & live overlay
    this.rawByConvId = new Map();
    this.metaByRawId = new Map();
    this.liveByRawId = new Map();
    this.externalStateByRawId = new Map();
    this.tokenUsageByRawId = new Map();
    this.transcriptCache = new Map();
    this.lastRateLimits = null;
  }

  invalidateTranscript(rawId = "") {
    if (!rawId) {
      this.transcriptCache.clear();
      return;
    }
    const prefix = `${rawId}:`;
    for (const k of this.transcriptCache.keys()) {
      if (k.startsWith(prefix)) this.transcriptCache.delete(k);
    }
  }

  #resetStdoutBuffer() {
    this.chunks = [];
    this.chunksBytes = 0;
    this.discardingOversizeLine = false;
  }

  isConfigured() {
    if (!this.exe) return false;
    if (path.isAbsolute(this.exe)) return fs.existsSync(this.exe);
    return true;
  }

  stopClient() {
    if (this.proc) {
      try { this.proc.kill(); } catch {}
    }
    this.cleanupProc(new Error("Codex app-server stopped"));
  }

  cleanupProc(err) {
    this.proc = null;
    this.initialized = false;
    this.transcriptCache.clear();
    this.initPromise = null;
    this.#resetStdoutBuffer();
    for (const [, p] of this.pending.entries()) {
      clearTimeout(p.timer);
      p.reject(err || new Error("Codex app-server disconnected"));
    }
    this.pending.clear();
  }

  async ensureInitialized() {
    if (!this.isConfigured()) throw new Error("Codex executable is not configured or missing");
    if (this.initialized && this.proc && !this.proc.killed) return;
    if (this.initPromise) return this.initPromise;

    this.initPromise = (async () => {
      const child = this.spawnProcess(this.exe, ["app-server", "--listen", "stdio://"], {
        stdio: ["pipe", "pipe", "ignore"],
        shell: false,
        windowsHide: true,
      });
      this.proc = child;
      this.#resetStdoutBuffer();

      child.on("error", (e) => {
        if (this.proc === child) this.cleanupProc(e);
      });
      child.on("close", (code) => {
        if (this.proc === child) this.cleanupProc(new Error(`Codex app-server exited (${code})`));
      });
      child.stdin.on("error", (e) => {
        if (this.proc === child) this.cleanupProc(e);
      });
      child.stdout.on("data", (chunk) => {
        if (this.proc !== child) return;
        let pos = 0;
        while (pos < chunk.length) {
          const eol = chunk.indexOf(10, pos);
          if (eol === -1) {
            const rem = chunk.length - pos;
            if (!this.discardingOversizeLine) {
              if (this.chunksBytes + rem > MAX_LINE_BUFFER_BYTES) {
                const head = (this.chunks[0] || chunk.subarray(pos)).subarray(0, 128).toString("utf8");
                const m = head.match(/"id"\s*:\s*(\d+)/);
                if (m) {
                  const rpcId = Number(m[1]);
                  const rec = this.pending.get(rpcId);
                  if (rec) {
                    this.pending.delete(rpcId);
                    if (rec.timer) clearTimeout(rec.timer);
                    rec.reject(new Error(`Oversize Codex RPC response: ${rec.method}`));
                  }
                }
                this.chunks = [];
                this.chunksBytes = 0;
                this.discardingOversizeLine = true;
              } else {
                this.chunks.push(pos === 0 ? chunk : chunk.subarray(pos));
                this.chunksBytes += rem;
              }
            }
            break;
          }
          if (this.discardingOversizeLine) {
            this.#resetStdoutBuffer();
          } else {
            let line;
            if (this.chunks.length === 0) {
              line = chunk.subarray(pos, eol).toString("utf8").trim();
            } else {
              const tail = chunk.subarray(pos, eol);
              this.chunks.push(tail);
              line = Buffer.concat(this.chunks, this.chunksBytes + tail.length).toString("utf8").trim();
              this.chunks = [];
              this.chunksBytes = 0;
            }
            if (line) {
              try {
                const msg = JSON.parse(line);
                this.handleMessage(msg);
              } catch {}
            }
          }
          pos = eol + 1;
        }
      });

      await this.sendRequestRaw("initialize", {
        clientInfo: CLIENT_INFO,
        capabilities: { experimentalApi: true },
      }, Math.min(this.timeoutMs, 10000));
      this.sendRaw({ jsonrpc: "2.0", method: "initialized", params: {} });
      this.initialized = true;
    })();

    try {
      await this.initPromise;
    } catch (e) {
      this.cleanupProc(e);
      throw e;
    } finally {
      this.initPromise = null;
    }
  }

  sendRaw(obj) {
    if (!this.proc || !this.proc.stdin || this.proc.stdin.destroyed) {
      throw new Error("Codex app-server process is not running");
    }
    this.proc.stdin.write(`${JSON.stringify(obj)}\n`);
  }

  sendRequestRaw(method, params, timeoutMs = this.timeoutMs) {
    const id = this.nextRpcId++;
    return new Promise((resolve, reject) => {
      const timer = timeoutMs > 0
        ? setTimeout(() => {
            this.pending.delete(id);
            reject(new Error(`Codex RPC timeout: ${method}`));
          }, timeoutMs)
        : null;
      this.pending.set(id, { resolve, reject, timer, method });
      try {
        this.sendRaw({ jsonrpc: "2.0", id, method, params });
      } catch (e) {
        if (timer) clearTimeout(timer);
        this.pending.delete(id);
        reject(e);
      }
    });
  }

  async sendRequest(method, params, timeoutMs = this.timeoutMs) {
    await this.ensureInitialized();
    return this.sendRequestRaw(method, params, timeoutMs);
  }

  handleMessage(msg) {
    if (msg.id !== undefined && !msg.method) {
      const rec = this.pending.get(msg.id);
      if (!rec) return;
      this.pending.delete(msg.id);
      if (rec.timer) clearTimeout(rec.timer);
      if (msg.error) {
        const err = new Error(msg.error.message || `Codex error on ${rec.method}`);
        err.code = msg.error.code;
        err.data = msg.error.data;
        rec.reject(err);
      } else {
        rec.resolve(msg.result);
      }
      return;
    }

    if (msg.id !== undefined && msg.method) {
      this.handleServerRequest(msg);
      return;
    }

    if (msg.method) {
      this.handleNotification(msg.method, msg.params || {});
    }
  }

  #resolveEffectiveApprovalMode(live, explicitMode = "") {
    const convId = live?.convId || "";
    const annAppr = convId ? this.annotations?.get(convId)?.approvalMode : "";
    const provAppr = this.providerSettings?.resolveApprovalMode?.("codex") || "";
    return normalizeApprovalMode(explicitMode, "")
      || normalizeApprovalMode(annAppr, "")
      || normalizeApprovalMode(live?.approvalMode, "")
      || normalizeApprovalMode(provAppr, "");
  }

  #autoApprovePendingApprovals(live) {
    if (!live?.pendingPermissions?.size) return 0;
    let count = 0;
    for (const [reqId, rec] of Array.from(live.pendingPermissions.entries())) {
      if (rec.kind === "question") continue;
      live.pendingPermissions.delete(reqId);
      count++;
      try {
        this.sendRaw({
          jsonrpc: "2.0",
          id: rec.rawRpcId,
          result: { decision: "acceptForSession" },
        });
      } catch {}
    }
    if (count > 0) {
      this.invalidateTranscript(live.rawId);
      live.currentFocus = "Resuming after approval…";
      this.#emitProgressEvents(live, true);
    }
    return count;
  }

  async syncProviderDefaults() {
    for (const live of this.liveByRawId.values()) {
      const effective = this.#resolveEffectiveApprovalMode(live);
      if (!effective) continue;
      live.approvalMode = effective;
      const mapped = approvalToCodex(effective);
      live.approvalPolicy = mapped.approvalPolicy;
      live.sandbox = mapped.sandbox;
      if (effective === "yolo") {
        this.#autoApprovePendingApprovals(live);
      }
    }
  }

  ensureLiveSession(rawId) {
    let live = this.liveByRawId.get(rawId);
    if (!live) {
      const meta = this.metaByRawId.get(rawId) || {};
      const convId = codexConvId(rawId);
      const annAppr = normalizeApprovalMode(this.annotations?.get(convId)?.approvalMode, "");
      const mapped = annAppr ? approvalToCodex(annAppr) : null;
      live = {
        rawId,
        convId,
        cwd: meta.cwd || "",
        model: meta.model || "",
        reasoningEffort: meta.reasoningEffort || "",
        approvalMode: annAppr,
        approvalPolicy: mapped?.approvalPolicy || meta.approvalPolicy || "on-request",
        sandbox: mapped?.sandbox || meta.sandbox || "workspace-write",
        activeTurnId: "",
        running: false,
        activeStartedMs: 0,
        lastListDirtyEmitMs: 0,
        lastTool: "",
        lastStepCount: 0,
        currentFocus: "",
        lastReplySnippet: "",
        stoppedMidTurn: false,
        stopReason: "",
        activeSteps: [],
        pendingPermissions: new Map(),
        liveTurn: null,
        updateTime: new Date().toISOString(),
      };
      this.liveByRawId.set(rawId, live);
      this.rawByConvId.set(live.convId, rawId);
    }
    return live;
  }

  #emitProgressEvents(live, immediateList = false, throttleMs = 850) {
    if (!live) return;
    this.onEvent?.({ type: "transcript_dirty", convId: live.convId });
    const now = Date.now();
    if (immediateList || now - (live.lastListDirtyEmitMs || 0) >= throttleMs) {
      live.lastListDirtyEmitMs = now;
      this.onEvent?.({ type: "conversations_dirty", convId: live.convId });
    }
  }

  ensureLiveTurn(live) {
    if (live.liveTurn) return live.liveTurn;
    const t = {
      id: live.activeTurnId || `live_${Date.now()}`,
      startedMs: Date.now(),
      itemsById: new Map(),
      orderedIds: [],
      pendingUserText: "",
      thoughtsText: "",
      agentText: "",
    };
    live.liveTurn = t;
    return t;
  }

  handleServerRequest(msg) {
    const method = String(msg.method || "");
    const params = msg.params || {};
    const rawId = params.threadId || "";
    const live = rawId ? this.ensureLiveSession(rawId) : null;

    if ((method === "item/commandExecution/requestApproval" || method === "item/fileChange/requestApproval") && live) {
      if (this.#resolveEffectiveApprovalMode(live) === "yolo") {
        try {
          this.sendRaw({
            jsonrpc: "2.0",
            id: msg.id,
            result: { decision: "acceptForSession" },
          });
        } catch {}
        return;
      }
      const requestId = String(msg.id);
      const isCmd = method === "item/commandExecution/requestApproval";
      const title = isCmd
        ? `Approve command: ${clip(params.command || "shell", 72)}`
        : "Approve file modifications";
      const descParts = [];
      if (isCmd && params.command) descParts.push(String(params.command));
      if (params.cwd) descParts.push(`Directory: ${params.cwd}`);
      if (params.grantRoot) descParts.push(`Write access root: ${params.grantRoot}`);
      if (params.reason) descParts.push(String(params.reason));
      live.pendingPermissions.set(requestId, {
        requestId,
        rawRpcId: msg.id,
        kind: "approval",
        requestMethod: method,
        title,
        toolName: isCmd ? "bash" : "edit",
        description: descParts.join("\n"),
        questions: [],
        options: [
          { optionId: "accept", name: "Allow once", kind: "allow_once" },
          { optionId: "acceptForSession", name: "Allow for session", kind: "allow_always" },
          { optionId: "decline", name: "Deny", kind: "reject_once" },
        ],
      });
      live.currentFocus = `Approval needed: ${title}`;
      live.updateTime = new Date().toISOString();
      this.onEvent?.({ type: "permission_request", convId: live.convId, kind: "approval", title });
      this.onEvent?.({ type: "transcript_dirty", convId: live.convId });
      return;
    }

    if (method === "item/tool/requestUserInput" && live) {
      const requestId = String(msg.id);
      const qs = Array.isArray(params.questions) ? params.questions : [];
      const firstQ = qs[0]?.question || "Input requested";
      live.pendingPermissions.set(requestId, {
        requestId,
        rawRpcId: msg.id,
        kind: "question",
        requestMethod: method,
        title: qs[0]?.header || "Question from Codex",
        toolName: "requestUserInput",
        description: firstQ,
        questions: qs.map((q) => ({
          id: String(q.id || ""),
          header: String(q.header || ""),
          question: String(q.question || ""),
          isMultiSelect: Boolean(q.isMultiSelect ?? q.multiSelect),
          isOther: Boolean(q.isOther),
          isSecret: Boolean(q.isSecret),
          options: Array.isArray(q.options)
            ? q.options.map((o) => ({ label: String(o.label || ""), description: String(o.description || "") }))
            : [],
        })),
        options: [],
      });
      live.currentFocus = `Question: ${clip(firstQ, 70)}`;
      live.updateTime = new Date().toISOString();
      this.onEvent?.({ type: "permission_request", convId: live.convId, kind: "question", title: qs[0]?.header || "Question from Codex" });
      this.onEvent?.({ type: "transcript_dirty", convId: live.convId });
      return;
    }

    try {
      this.sendRaw({
        jsonrpc: "2.0",
        id: msg.id,
        error: { code: -32601, message: `Unsupported client RPC: ${method}` },
      });
    } catch {}
  }

  handleNotification(method, params) {
    if (method === "account/rateLimits/updated") {
      this.lastRateLimits = { data: params, observedAt: Date.now() };
      if (this.onRateLimits) {
        try { this.onRateLimits(params); } catch {}
      }
      return;
    }

    const rawId = params.threadId || "";
    if (!rawId) return;
    this.invalidateTranscript(rawId);
    const live = this.ensureLiveSession(rawId);
    live.updateTime = new Date().toISOString();

    if (method === "thread/name/updated" && params.threadName) {
      const meta = this.metaByRawId.get(rawId) || {};
      meta.name = String(params.threadName);
      this.metaByRawId.set(rawId, meta);
      this.onEvent?.({ type: "conversations_dirty", convId: live.convId });
      return;
    }

    if (method === "thread/tokenUsage/updated" && params.tokenUsage) {
      const u = params.tokenUsage;
      this.tokenUsageByRawId.set(rawId, {
        total: u.total || {},
        last: u.last || {},
        modelContextWindow: Number(u.modelContextWindow || 0),
      });
      return;
    }

    if (method === "thread/status/changed" && params.status) {
      const wasRunning = live.running;
      live.running = params.status.type === "active";
      if (wasRunning && !live.running && !live.activeTurnId) {
        this.onEvent?.({ type: "turn_completed", convId: live.convId, status: "completed" });
        if (this.onTurnCompleted) {
          try { this.onTurnCompleted(live.convId, "idle"); } catch {}
        }
      }
      this.onEvent?.({ type: "transcript_dirty", convId: live.convId });
      this.onEvent?.({ type: "conversations_dirty", convId: live.convId });
      return;
    }

    if (method === "turn/started") {
      live.activeTurnId = String(params.turn?.id || "");
      live.running = true;
      live.activeStartedMs = Date.now();
      live.lastStepCount = 0;
      live.lastTool = "";
      live.stoppedMidTurn = false;
      live.stopReason = "";
      live.currentFocus = "Thinking…";
      const lt = this.ensureLiveTurn(live);
      lt.id = live.activeTurnId || lt.id;
      this.#emitProgressEvents(live, true);
      return;
    }

    if (method === "turn/completed") {
      const status = params.turn?.status || "completed";
      live.lastStepCount = live.liveTurn?.orderedIds?.length || live.lastStepCount || 0;
      const meta = this.metaByRawId.get(rawId) || {};
      const editedPaths = new Set();
      let addedLines = 0, removedLines = 0;
      if (live.liveTurn?.itemsById) {
        for (const it of live.liveTurn.itemsById.values()) {
          if (it?.type === "fileChange" && Array.isArray(it.changes)) {
            for (const ch of it.changes) {
              if (ch?.path) editedPaths.add(String(ch.path));
              if (typeof ch?.diff === "string") {
                for (const line of ch.diff.split(/\r?\n/)) {
                  if (line.startsWith("+") && !line.startsWith("+++")) addedLines++;
                  else if (line.startsWith("-") && !line.startsWith("---")) removedLines++;
                }
              }
            }
          }
        }
      }
      live.running = false;
      live.activeTurnId = "";
      live.activeStartedMs = 0;
      live.liveTurn = null;
      live.pendingPermissions.clear();
      live.currentFocus = "";
      if (status === "interrupted" || status === "failed") {
        live.stoppedMidTurn = true;
        live.stopReason = params.turn?.error?.message || (status === "interrupted" ? "Stopped by user" : "Turn failed");
      }
      const outcomeSummary = (status === "interrupted" || status === "failed")
        ? (live.stopReason || live.lastReplySnippet || "Turn stopped")
        : (live.lastReplySnippet || "");
      this.onEvent?.(buildTurnOutcomeEvent({
        convId: live.convId,
        status,
        title: meta.title || meta.name || meta.preview || "Codex Thread",
        filesCount: editedPaths.size,
        addedLines,
        removedLines,
        summary: outcomeSummary,
      }));
      this.#emitProgressEvents(live, true);
      if (this.onTurnCompleted) {
        try { this.onTurnCompleted(live.convId, status); } catch {}
      }
      return;
    }

    if (method === "turn/plan/updated" && Array.isArray(params.plan)) {
      live.activeSteps = params.plan.map((p) => ({
        title: String(p.step || ""),
        status: p.status === "completed" ? "completed" : (p.status === "inProgress" ? "running" : "pending"),
      }));
      this.#emitProgressEvents(live, true);
      return;
    }

    if (method === "item/started" && params.item) {
      const lt = this.ensureLiveTurn(live);
      const item = params.item;
      lt.itemsById.set(item.id, { startedAtMs: Date.now(), ...item });
      if (!lt.orderedIds.includes(item.id)) lt.orderedIds.push(item.id);
      live.lastTool = String(item.type || "");
      if (item.type === "commandExecution") live.currentFocus = `Running ${clip(item.command, 60)}`;
      else if (item.type === "fileChange") live.currentFocus = "Editing files…";
      else if (item.type === "webSearch") live.currentFocus = `Searching ${clip(item.query, 60)}`;
      this.#emitProgressEvents(live, true);
      return;
    }

    if (method === "item/completed" && params.item) {
      const lt = this.ensureLiveTurn(live);
      const item = params.item;
      lt.itemsById.set(item.id, item);
      if (!lt.orderedIds.includes(item.id)) lt.orderedIds.push(item.id);
      if (item.type === "agentMessage" && item.text) {
        live.lastReplySnippet = cleanTitle(item.text, "");
      }
      this.#emitProgressEvents(live, true);
      return;
    }

    if (method === "item/agentMessage/delta" && params.itemId) {
      const lt = this.ensureLiveTurn(live);
      let existing = lt.itemsById.get(params.itemId);
      if (!existing) {
        existing = { id: params.itemId, type: "agentMessage", text: "", startedAtMs: Date.now() };
        lt.itemsById.set(params.itemId, existing);
        lt.orderedIds.push(params.itemId);
      }
      existing.text = `${existing.text || ""}${params.delta || ""}`;
      live.lastReplySnippet = cleanTitle(existing.text, "");
      live.currentFocus = "Writing response…";
      this.#emitProgressEvents(live, false);
      return;
    }

    if ((method === "item/reasoning/summaryTextDelta" || method === "item/reasoning/textDelta") && params.itemId) {
      const lt = this.ensureLiveTurn(live);
      let existing = lt.itemsById.get(params.itemId);
      if (!existing) {
        existing = { id: params.itemId, type: "reasoning", summary: [], content: [], startedAtMs: Date.now() };
        lt.itemsById.set(params.itemId, existing);
        lt.orderedIds.push(params.itemId);
      }
      const targetArr = method === "item/reasoning/summaryTextDelta" ? existing.summary : existing.content;
      if (!targetArr.length) targetArr.push("");
      targetArr[0] += params.delta || "";
      live.currentFocus = "Reasoning…";
      this.#emitProgressEvents(live, false);
      return;
    }

    if (method === "item/commandExecution/outputDelta" && params.itemId) {
      const lt = this.ensureLiveTurn(live);
      const existing = lt.itemsById.get(params.itemId);
      if (existing && existing.type === "commandExecution") {
        existing.aggregatedOutput = clip(`${existing.aggregatedOutput || ""}${params.delta || ""}`, 6000);
      }
      this.onEvent?.({ type: "transcript_dirty", convId: live.convId });
    }
  }

  registerThreadMeta(thread) {
    if (!thread?.id) return "";
    const convId = codexConvId(thread.id);
    this.rawByConvId.set(convId, thread.id);
    this.metaByRawId.set(thread.id, thread);
    return convId;
  }

  async resolveRawId(convId) {
    if (this.rawByConvId.has(convId)) return this.rawByConvId.get(convId);
    // Warm up thread index across active & archived if unknown (e.g. direct deep link / cold restart)
    await this.listThreads({ limit: 50, archived: false }).catch(() => {});
    if (this.rawByConvId.has(convId)) return this.rawByConvId.get(convId);
    await this.listThreads({ limit: 40, archived: true }).catch(() => {});
    return this.rawByConvId.get(convId) || "";
  }

  serializeConversation(thread, archivedOverride = null) {
    const rawId = thread.id;
    const convId = codexConvId(rawId);
    const live = this.liveByRawId.get(rawId);
    const ann = this.annotations?.get(convId) || {};

    const title = cleanTitle(ann.title) !== "Codex session" && ann.title
      ? ann.title
      : (cleanTitle(thread.name, "") || cleanTitle(thread.preview, "") || "Codex session");

    const cwd = live?.cwd || thread.cwd || "";
    const model = ann.model || live?.model || thread.model || "";
    const effort = ann.effort || live?.reasoningEffort || thread.reasoningEffort || "";
    const inferredApproval = live?.approvalPolicy === "never"
      ? (live?.sandbox === "danger-full-access" ? "yolo" : "auto")
      : (live?.sandbox === "read-only" ? "plan" : "ask");
    const approvalMode = normalizeApprovalMode(ann.approvalMode)
      || normalizeApprovalMode(live?.approvalMode)
      || normalizeApprovalMode(this.providerSettings?.resolveApprovalMode?.("codex"), "")
      || inferredApproval;
    const isArchived = archivedOverride !== null
      ? Boolean(archivedOverride)
      : (ann.archived !== undefined ? Boolean(ann.archived) : false);

    const statusType = thread.status?.type || "";
    const flags = Array.isArray(thread.status?.activeFlags) ? thread.status.activeFlags : [];
    const hasPendingPerm = live ? live.pendingPermissions.size > 0 : false;
    const hasPendingQuestion = live
      ? Array.from(live.pendingPermissions.values()).some((p) => p.kind === "question")
      : false;
    const ext = !live?.running ? this.externalStateByRawId.get(rawId) : null;
    const extWindowMs = ext?.openCallCount > 0 ? 900_000 : 45_000;
    const extFresh = Boolean(ext?.working && !live?.stoppedMidTurn && (Date.now() - (ext.checkedAt || 0)) < extWindowMs);
    const isRunning = Boolean(live?.running || statusType === "active" || extFresh);
    const activeFocus = live?.currentFocus || (extFresh ? ext.focus : "") || (isRunning ? "Working in Codex…" : "");
    const activeSinceMs = isRunning
      ? Number((live?.activeStartedMs || 0) || (extFresh ? ext.startedMs : 0) || 0)
      : 0;

    let derivedState = "idle";
    let statusLabel = "Ready";
    let statusDetail = "";
    if (hasPendingQuestion || flags.includes("waitingOnUserInput")) {
      derivedState = "waiting_question";
      statusLabel = "Input requested";
    } else if (hasPendingPerm || flags.includes("waitingOnApproval")) {
      derivedState = "waiting_permission";
      statusLabel = "Approval needed";
    } else if (isRunning) {
      derivedState = "running";
      statusLabel = "Working";
      statusDetail = activeFocus || "Active turn";
    } else if (statusType === "systemError" || live?.stoppedMidTurn) {
      derivedState = live?.stoppedMidTurn ? "stopped" : "error";
      statusLabel = live?.stoppedMidTurn ? "Stopped" : "Error";
      statusDetail = live?.stopReason || "";
    }

    const tok = this.tokenUsageByRawId.get(rawId);
    const lastUsage = tok?.last || {};
    const totalUsage = tok?.total || {};
    const contextUsedTokens = Number(lastUsage.input_tokens || 0) + Number(lastUsage.output_tokens || 0);
    const contextLimitTokens = Number(tok?.modelContextWindow || inferCodexContextLimit(model));
    const contextPct = contextLimitTokens > 0 && contextUsedTokens > 0
      ? Math.min(100, Math.round((contextUsedTokens / contextLimitTokens) * 1000) / 10)
      : 0;
    const totalTokens = Number(totalUsage.total_tokens || (Number(totalUsage.input_tokens || 0) + Number(totalUsage.output_tokens || 0)));

    const createTime = toIsoFromSeconds(thread.createdAt) || live?.updateTime || new Date().toISOString();
    const updateTime = live?.updateTime && (!thread.updatedAt || live.updateTime > toIsoFromSeconds(thread.updatedAt))
      ? live.updateTime
      : (toIsoFromSeconds(thread.updatedAt) || createTime);

    return {
      id: convId,
      rawId,
      provider: "codex",
      providerLabel: "Codex",
      source: "codex_app_server",
      cwd,
      metadata: {
        projectId: cwd ? path.basename(cwd) : "codex",
        cwd,
        branch: thread.gitInfo?.branch || "",
        createTime,
      },
      annotations: {
        title,
        pinned: Boolean(ann.pinned),
        starred: Boolean(ann.starred),
        archived: isArchived,
        model,
        effort,
        approvalMode,
      },
      state: {
        summary: cleanTitle(thread.preview, "") || (isArchived ? "Archived Codex session" : "Codex session"),
        runState: isRunning ? "RUN_STATE_RUNNING" : "RUN_STATE_IDLE",
        updateTime,
      },
      capabilities: {
        canSend: true,
        canStop: true,
        canResume: true,
        canFork: true,
        canRename: true,
        canArchive: true,
        canDelete: true,
        canApprove: true,
        canUpload: true,
        canBrowseFiles: Boolean(cwd),
        canGit: Boolean(cwd),
      },
      telemetry: {
        currentFocus: activeFocus,
        lastTool: live?.lastTool || "",
        stepCount: live?.liveTurn?.orderedIds?.length || live?.lastStepCount || ext?.openCallCount || 0,
        activeSteps: live?.activeSteps || [],
        artifactCount: 0,
        mediaCount: 0,
        lastReplySnippet: live?.lastReplySnippet || cleanTitle(thread.preview, ""),
        totalTokens,
        contextUsedTokens,
        contextLimitTokens,
        contextPct,
        activeModel: model || "codex",
        reasoningEffort: effort || "",
        approvalMode,
        statusLabel,
        statusDetail,
        derivedState,
        isWorking: isRunning,
        activeSinceMs,
        pendingPermissionCount: live ? live.pendingPermissions.size : 0,
        stoppedMidTurn: Boolean(live?.stoppedMidTurn),
        stopReason: live?.stopReason || "",
        hasCompletedTurn: Boolean(thread.preview),
        lastDurationSec: 0,
      },
    };
  }

  async listThreads({ cursor = "", limit = 30, archived = false, searchTerm = "" } = {}) {
    const res = await this.sendRequest("thread/list", {
      limit: Math.max(1, Math.min(Number(limit) || 30, 60)),
      ...(cursor ? { cursor } : {}),
      archived: Boolean(archived),
      sortKey: "updated_at",
      sourceKinds: ["cli", "vscode", "exec", "appServer", "unknown"],
      modelProviders: [],
      useStateDbOnly: true,
      ...(searchTerm ? { searchTerm } : {}),
    });
    const list = Array.isArray(res?.data) ? res.data : [];
    const now = Date.now();
    const toCheck = [];
    for (const thread of list) {
      if (!thread?.id || thread.ephemeral) continue;
      this.registerThreadMeta(thread);
      const live = this.liveByRawId.get(thread.id);
      const updMs = thread.updatedAt ? Number(thread.updatedAt) * 1000 : 0;
      if (!archived && !live?.running && thread.status?.type !== "active" && thread.path && updMs && (now - updMs) < 900_000) {
        let statSig = "";
        try {
          const st = fs.statSync(thread.path);
          statSig = `${Math.round(st.mtimeMs)}:${st.size}`;
        } catch {}
        const prevExt = this.externalStateByRawId.get(thread.id);
        const needCheck = statSig && (!prevExt || prevExt.statSig !== statSig || (prevExt.working && (now - prevExt.checkedAt) > 6000));
        if (needCheck) toCheck.push(thread);
      }
    }
    if (toCheck.length) {
      await Promise.allSettled(toCheck.slice(0, 12).map(async (thread) => {
        const ext = await detectCodexExternalActivityFromFile(thread.path, now);
        this.externalStateByRawId.set(thread.id, { ...ext, checkedAt: now });
      }));
    }
    const rows = [];
    for (const thread of list) {
      if (!thread?.id || thread.ephemeral) continue;
      rows.push(this.serializeConversation(thread, archived));
    }
    return {
      rows,
      nextCursor: typeof res?.nextCursor === "string" ? res.nextCursor : "",
    };
  }

  async getTranscriptPayload(convId, { limit = 10, cursor = "" } = {}) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });

    const lim = Math.max(1, Math.min(Number(limit) || 10, 50));
    const liveExisting = this.liveByRawId.get(rawId);
    const metaExisting = this.metaByRawId.get(rawId);
    const tCacheKey = `${rawId}:${lim}:${cursor}`;
    if (!liveExisting?.running && !(liveExisting?.pendingPermissions?.size > 0) && metaExisting?.path) {
      const hit = this.transcriptCache.get(tCacheKey);
      if (hit && !hit.isWorking && hit.path === metaExisting.path) {
        try {
          const st = fs.statSync(hit.path);
          const curSig = `${st.mtimeMs}:${st.size}`;
          if (curSig === hit.statSig) {
            this.transcriptCache.delete(tCacheKey);
            this.transcriptCache.set(tCacheKey, hit);
            return { ...hit.payload };
          }
        } catch {}
      }
    }

    const [threadResp, turnsResp] = await Promise.all([
      this.sendRequest("thread/read", { threadId: rawId, includeTurns: false }),
      this.sendRequest("thread/turns/list", {
        threadId: rawId,
        limit: lim,
        sortDirection: "desc",
        itemsView: "full",
        ...(cursor ? { cursor } : {}),
      }, Math.min(this.timeoutMs, 6000)).catch(() => this.sendRequest("thread/turns/list", {
        threadId: rawId,
        limit: lim,
        sortDirection: "desc",
        itemsView: "summary",
        ...(cursor ? { cursor } : {}),
      })),
    ]);

    const thread = threadResp?.thread || this.metaByRawId.get(rawId) || { id: rawId };
    this.registerThreadMeta(thread);
    const live = this.liveByRawId.get(rawId);

    // Rollout token usage if not yet populated by live notifications
    if (!this.tokenUsageByRawId.has(rawId) && thread.path) {
      const diskUsage = await readTokenUsageFromRollout(thread.path);
      if (diskUsage) this.tokenUsageByRawId.set(rawId, diskUsage);
    }

    const rawTurnsDesc = Array.isArray(turnsResp?.data) ? turnsResp.data : [];
    const turns = [...rawTurnsDesc].reverse(); // oldest-in-page -> newest-in-page

    const mediaGallery = [];
    const artifactsGallery = [];
    const filesChangedMap = new Map();
    const subagentsMap = new Map();
    const referencedPaths = new Set();
    const activeSteps = [...(live?.activeSteps || [])];
    const items = [];
    const convModel = live?.model || thread.model || "codex";

    const ctx = {
      convId,
      mediaGallery,
      artifactsGallery,
      filesChangedMap,
      subagentsMap,
      referencedPaths,
      activeSteps,
      baseDirs: [live?.cwd || thread.cwd || ""].filter(Boolean),
    };

    let totalDurationSec = 0;
    const persistedTurnIds = new Set();

    for (const turn of turns) {
      if (turn.id) persistedTurnIds.add(turn.id);
      const turnTs = toIsoFromSeconds(turn.startedAt) || toIsoFromSeconds(turn.completedAt) || "";
      let assistantTurn = null;
      const flushAssistant = () => {
        if (!assistantTurn) return;
        const { textParts, _stepsById, ...clean } = assistantTurn;
        if (turn.status === "inProgress") {
          clean.isLive = true;
          clean.activity.durationSec = turn.startedAt
            ? Math.max(1, Math.round(Date.now() / 1000 - turn.startedAt))
            : Math.max(1, clean.activity.durationSec);
        } else if (turn.durationMs) {
          clean.activity.durationSec = Math.max(1, Math.round(turn.durationMs / 1000));
          totalDurationSec += clean.activity.durationSec;
        }
        if (turn.status === "interrupted" || turn.status === "failed") {
          clean.wasStopped = true;
        }
        if (clean.text || clean.activity.steps.length || clean.activity.thoughts.length || clean.filesChanged.length || clean.artifacts.length || clean.media.length || clean.isLive) {
          items.push(clean);
        }
        assistantTurn = null;
      };

      for (const rawItem of Array.isArray(turn.items) ? turn.items : []) {
        if (rawItem?.type === "userMessage") {
          flushAssistant();
          items.push(parseUserMessageItem(rawItem, convId, mediaGallery, referencedPaths, turnTs));
          continue;
        }
        if (rawItem?.type === "hookPrompt") continue;
        if (!assistantTurn) assistantTurn = ensureAssistantTurnState(convModel, turnTs);
        applyCodexItemToAssistantTurn(rawItem, assistantTurn, ctx);
      }
      flushAssistant();
    }

    // Merge active live turn if not yet flushed into persisted turns (only on newest page i.e. !cursor)
    if (!cursor && live?.liveTurn && !persistedTurnIds.has(live.liveTurn.id)) {
      const lt = live.liveTurn;
      const liveItems = lt.orderedIds.map((id) => lt.itemsById.get(id)).filter(Boolean);
      let assistantTurn = null;
      for (const rawItem of liveItems) {
        if (rawItem.type === "userMessage") {
          items.push(parseUserMessageItem(rawItem, convId, mediaGallery, referencedPaths, live.updateTime));
          continue;
        }
        if (!assistantTurn) {
          assistantTurn = ensureAssistantTurnState(live.model || convModel, live.updateTime);
          assistantTurn.isLive = true;
          assistantTurn.activity.durationSec = Math.max(1, Math.round((Date.now() - lt.startedMs) / 1000));
        }
        applyCodexItemToAssistantTurn(rawItem, assistantTurn, ctx);
      }
      if (assistantTurn) {
        const { textParts, _stepsById, ...clean } = assistantTurn;
        items.push(clean);
      }
    }

    items.forEach((it, idx) => { it.stepIndex = idx; });

    // Reconcile persisted turns against live session status cleanly in BOTH directions
    const lastTurn = turns.length ? turns[turns.length - 1] : null;
    let derivedFocus = live?.currentFocus || "";
    if (!cursor && lastTurn) {
      const lastTurnRunning = lastTurn.status === "inProgress"
        || (Array.isArray(lastTurn.items) && lastTurn.items.some((x) => x?.status === "inProgress"));
      if (lastTurnRunning) {
        if (thread.status?.type !== "active") {
          thread.status = { type: "active", activeFlags: thread.status?.activeFlags || [] };
        }
        const liveStep = Array.isArray(lastTurn.items) ? [...lastTurn.items].reverse().find((x) => x?.status === "inProgress") : null;
        if (!derivedFocus && liveStep) {
          derivedFocus = liveStep.type === "commandExecution"
            ? `Running ${clip(liveStep.command || "command", 56)}`
            : (liveStep.type === "fileChange" ? "Editing files…" : `Working (${liveStep.type})…`);
        }
      } else if (live?.running && !live.liveTurn && thread.status?.type !== "active" && (!live.activeTurnId || lastTurn.id === live.activeTurnId)) {
        live.running = false;
        live.activeTurnId = "";
        live.activeStartedMs = 0;
        live.currentFocus = "";
      }
    }

    const conv = this.serializeConversation(thread);
    if (derivedFocus && conv.telemetry) {
      conv.telemetry.currentFocus = derivedFocus;
    }
    const pendingPermissions = live
      ? Array.from(live.pendingPermissions.values()).map((p) => ({
          requestId: p.requestId,
          kind: p.kind,
          title: p.title,
          toolName: p.toolName,
          description: p.description,
          questions: p.questions,
          options: p.options,
        }))
      : [];

    const tok = this.tokenUsageByRawId.get(rawId);
    const lastU = tok?.last || {};
    const totalU = tok?.total || {};
    const limitTok = Number(tok?.modelContextWindow || conv.telemetry.contextLimitTokens);
    const usedTok = Number(lastU.input_tokens || 0) + Number(lastU.output_tokens || 0);
    const contextPct = limitTok > 0 && usedTok > 0
      ? Math.min(100, Math.round((usedTok / limitTok) * 1000) / 10)
      : conv.telemetry.contextPct;

    const subagents = Array.from(subagentsMap.values());
    for (const s of subagents) {
      if (s.rawThreadId && s.id) this.rawByConvId.set(s.id, s.rawThreadId);
    }

    const payloadOut = {
      conversation: conv,
      items,
      latestFocus: derivedFocus || conv.telemetry.currentFocus,
      isWorking: conv.telemetry.derivedState === "running",
      activeSinceMs: live?.activeStartedMs || (lastTurn?.status === "inProgress" && lastTurn?.startedAt ? lastTurn.startedAt * 1000 : 0),
      activeSteps,
      artifacts: artifactsGallery,
      media: mediaGallery,
      links: [],
      filesChanged: Array.from(filesChangedMap.values()),
      backgroundTasks: [],
      subagents,
      pendingPermissions,
      referencedPaths: Array.from(referencedPaths),
      context: {
        activeModel: conv.telemetry.activeModel,
        contextUsedTokens: usedTok,
        contextLimitTokens: limitTok,
        contextPct,
        inputTokens: Number(lastU.input_tokens || 0),
        cacheReadTokens: Number(lastU.cached_input_tokens || 0),
        outputTokens: Number(lastU.output_tokens || 0),
        cumulativeInputTokens: Number(totalU.input_tokens || 0),
        cumulativeOutputTokens: Number(totalU.output_tokens || 0),
        cumulativeCacheTokens: Number(totalU.cached_input_tokens || 0),
        userPromptTokens: 0,
        toolPayloadTokens: 0,
        turnCount: turns.length,
        totalDurationSec,
      },
      statusLabel: conv.telemetry.statusLabel,
      statusDetail: conv.telemetry.statusDetail,
      derivedState: conv.telemetry.derivedState,
      stoppedMidTurn: conv.telemetry.stoppedMidTurn,
      stopReason: conv.telemetry.stopReason,
      hasCompletedTurn: items.some((x) => x.kind === "assistant" && !x.isLive),
      lastDurationSec: items.length ? (items[items.length - 1]?.activity?.durationSec || 0) : 0,
      totalSteps: items.length,
      nextCursor: typeof turnsResp?.nextCursor === "string" ? turnsResp.nextCursor : "",
      hasMoreOlder: Boolean(turnsResp?.nextCursor),
    };
    const cachePath = thread.path || metaExisting?.path || "";
    if (!live?.running && !(live?.pendingPermissions?.size > 0) && !payloadOut.isWorking && cachePath) {
      try {
        const st = fs.statSync(cachePath);
        if (this.transcriptCache.size >= 32) {
          const oldestKey = this.transcriptCache.keys().next().value;
          if (oldestKey !== undefined) this.transcriptCache.delete(oldestKey);
        }
        this.transcriptCache.set(tCacheKey, {
          path: cachePath,
          statSig: `${st.mtimeMs}:${st.size}`,
          isWorking: false,
          payload: payloadOut,
        });
      } catch {}
    }
    return { ...payloadOut };
  }

  async createSession({ cwd, title, prompt, model, reasoningEffort, approvalMode, images } = {}) {
    const resolvedCwd = cwd && fs.existsSync(cwd) ? cwd : os.homedir();
    const { approvalPolicy, sandbox } = approvalToCodex(approvalMode);
    const safeModel = sanitizeCodexModel(model);
    const params = {
      cwd: resolvedCwd,
      approvalPolicy,
      sandbox,
      developerInstructions: CYBRREMOTE_MEDIA_INSTRUCTIONS,
      ...(safeModel ? { model: safeModel } : {}),
      ...(reasoningEffort ? { config: { model_reasoning_effort: reasoningEffort } } : {}),
    };
    const res = await this.sendRequest("thread/start", params);
    const thread = res?.thread;
    if (!thread?.id) throw new Error("Codex thread/start returned no thread id");
    const convId = this.registerThreadMeta(thread);
    const live = this.ensureLiveSession(thread.id);
    live.cwd = resolvedCwd;
    live.model = res.model || safeModel || thread.model || "";
    live.reasoningEffort = res.reasoningEffort || reasoningEffort || "";
    live.approvalPolicy = approvalPolicy;
    live.sandbox = sandbox;

    if (title && String(title).trim()) {
      await this.sendRequest("thread/name/set", { threadId: thread.id, name: String(title).trim() }).catch(() => {});
      thread.name = String(title).trim();
    }
    if (this.annotations) {
      this.annotations.update(convId, {
        ...(safeModel ? { model: safeModel } : {}),
        ...(reasoningEffort ? { effort: reasoningEffort } : {}),
        ...(approvalMode ? { approvalMode } : {}),
        ...(title ? { title: String(title).trim() } : {}),
      });
    }

    if ((prompt && String(prompt).trim()) || (Array.isArray(images) && images.length)) {
      await this.sendMessage(convId, {
        text: String(prompt || ""),
        model: safeModel,
        reasoningEffort,
        approvalMode,
        images,
      });
    }

    return {
      conversationId: convId,
      conversation: this.serializeConversation(thread),
    };
  }

  async sendMessage(convId, { text = "", model = "", reasoningEffort = "", approvalMode = "", images = [], mode = "send" } = {}) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });
    this.invalidateTranscript(rawId);

    const live = this.ensureLiveSession(rawId);
    const meta = this.metaByRawId.get(rawId) || {};
    const safeModel = sanitizeCodexModel(model);
    const effectiveModel = safeModel || sanitizeCodexModel(live.model);
    const normApproval = this.#resolveEffectiveApprovalMode(live, approvalMode);
    const { approvalPolicy, sandbox } = normApproval
      ? approvalToCodex(normApproval)
      : { approvalPolicy: live.approvalPolicy || "on-request", sandbox: live.sandbox || "workspace-write" };

    if (!live.loadedOnServer || (normApproval && (sandbox !== live.sandbox || approvalPolicy !== live.approvalPolicy))) {
      await this.sendRequest("thread/resume", {
        threadId: rawId,
        excludeTurns: true,
        developerInstructions: CYBRREMOTE_MEDIA_INSTRUCTIONS,
        ...(live.cwd || meta.cwd ? { cwd: live.cwd || meta.cwd } : {}),
        ...(effectiveModel ? { model: effectiveModel } : {}),
        approvalPolicy,
        sandbox,
      });
      live.loadedOnServer = true;
    }

    if (safeModel) live.model = safeModel;
    if (reasoningEffort) live.reasoningEffort = reasoningEffort;
    if (normApproval) {
      live.approvalMode = normApproval;
      live.approvalPolicy = approvalPolicy;
      live.sandbox = sandbox;
    }
    if (this.annotations && (safeModel || reasoningEffort || approvalMode)) {
      this.annotations.update(convId, {
        ...(safeModel ? { model: safeModel } : {}),
        ...(reasoningEffort ? { effort: reasoningEffort } : {}),
        ...(approvalMode ? { approvalMode } : {}),
      });
    }

    const input = [];
    if (String(text).trim()) {
      input.push({ type: "text", text: String(text), text_elements: [] });
    }
    for (const imgPath of Array.isArray(images) ? images : []) {
      if (typeof imgPath === "string" && imgPath && fs.existsSync(imgPath)) {
        input.push({ type: "localImage", path: imgPath });
      }
    }
    if (!input.length) throw new Error("Empty Codex prompt");

    const lt = this.ensureLiveTurn(live);
    const tempUserItem = {
      id: `user_tmp_${Date.now()}`,
      type: "userMessage",
      content: input.map((p) => (p.type === "text" ? { type: "text", text: p.text } : { type: "localImage", path: p.path })),
      startedAtMs: Date.now(),
    };
    lt.itemsById.set(tempUserItem.id, tempUserItem);
    if (!lt.orderedIds.includes(tempUserItem.id)) lt.orderedIds.push(tempUserItem.id);
    live.running = true;
    live.currentFocus = "Sending to Codex…";
    live.updateTime = new Date().toISOString();

    if (mode === "steer" && live.activeTurnId) {
      try {
        await this.sendRequest("turn/steer", {
          threadId: rawId,
          input,
          expectedTurnId: live.activeTurnId,
        });
        return { ok: true, mode: "steered", turnId: live.activeTurnId };
      } catch {
        // Fall through to turn/start if active turn just completed
      }
    }

    const res = await this.sendRequest("turn/start", {
      threadId: rawId,
      input,
      ...(live.cwd || meta.cwd ? { cwd: live.cwd || meta.cwd } : {}),
      ...(live.model ? { model: live.model } : {}),
      ...(live.reasoningEffort ? { effort: live.reasoningEffort } : {}),
      approvalPolicy,
    });
    if (res?.turn?.id) {
      live.activeTurnId = res.turn.id;
      lt.id = res.turn.id;
    }
    return { ok: true, mode: "started", turnId: live.activeTurnId };
  }

  async stopTurn(convId) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });
    this.invalidateTranscript(rawId);
    const live = this.ensureLiveSession(rawId);
    if (live.activeTurnId) {
      await this.sendRequest("turn/interrupt", {
        threadId: rawId,
        turnId: live.activeTurnId,
      });
    }
    live.running = false;
    live.activeStartedMs = 0;
    live.stoppedMidTurn = true;
    live.stopReason = "Stopped by user";
    live.currentFocus = "";
    live.pendingPermissions.clear();
    this.#emitProgressEvents(live, true);
    return { ok: true };
  }

  resolvePermission(convId, requestId, { optionId = "", cancelled = false, answers = null } = {}) {
    let rawId = this.rawByConvId.get(convId) || (this.liveByRawId.has(convId) ? convId : "");
    if (!rawId) {
      for (const candidate of this.liveByRawId.values()) {
        if (candidate?.convId === convId) { rawId = candidate.rawId; break; }
      }
    }
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });
    const live = this.liveByRawId.get(rawId);
    if (!live) throw Object.assign(new Error("Codex session has no active requests"), { statusCode: 409 });
    const rec = live.pendingPermissions.get(String(requestId));
    if (!rec) throw Object.assign(new Error("Approval/input request already resolved or expired"), { statusCode: 409 });
    live.pendingPermissions.delete(String(requestId));
    this.invalidateTranscript(rawId);

    if (rec.requestMethod === "item/tool/requestUserInput") {
      const formatted = {};
      if (!cancelled && answers && typeof answers === "object") {
        for (const [qId, val] of Object.entries(answers)) {
          const list = Array.isArray(val) ? val.map(String) : [String(val ?? "")];
          formatted[qId] = { answers: list.map((s) => s.trim()).filter(Boolean) };
        }
      }
      this.sendRaw({
        jsonrpc: "2.0",
        id: rec.rawRpcId,
        result: { answers: formatted },
      });
      live.currentFocus = cancelled ? "Input cancelled" : "Resuming after input…";
      live.updateTime = new Date().toISOString();
      this.#emitProgressEvents(live, true);
      return { ok: true, resolvedPopup: true };
    }

    const decision = cancelled ? "decline" : (optionId || "accept");
    this.sendRaw({
      jsonrpc: "2.0",
      id: rec.rawRpcId,
      result: { decision },
    });
    live.currentFocus = cancelled ? "Permission denied" : "Resuming after approval…";
    live.updateTime = new Date().toISOString();
    this.#emitProgressEvents(live, true);
    return { ok: true, resolvedPopup: true };
  }

  async renameThread(convId, name) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });
    this.invalidateTranscript(rawId);
    const clean = String(name || "").trim();
    if (clean) {
      await this.sendRequest("thread/name/set", { threadId: rawId, name: clean });
      const meta = this.metaByRawId.get(rawId);
      if (meta) meta.name = clean;
    }
    this.annotations?.update(convId, { title: clean });
    return { ok: true };
  }

  async setSessionConfig(convId, { model, effort, approvalMode } = {}) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });
    const live = this.liveByRawId.get(rawId);
    const patch = {};
    if (typeof model === "string" && model.trim()) {
      const safe = sanitizeCodexModel(model);
      if (!safe) {
        throw Object.assign(new Error(`Model "${model.trim()}" is not a Codex model.`), { statusCode: 400 });
      }
      patch.model = safe;
      if (live) live.model = patch.model;
    }
    if (typeof effort === "string") {
      patch.effort = effort.trim();
      if (live) live.effort = patch.effort;
    }
    if (typeof approvalMode === "string" && approvalMode.trim()) {
      const norm = normalizeApprovalMode(approvalMode, approvalMode.trim());
      patch.approvalMode = norm;
      if (live) {
        live.approvalMode = norm;
        const mapped = approvalToCodex(norm);
        live.approvalPolicy = mapped.approvalPolicy;
        live.sandbox = mapped.sandbox;
        if (norm === "yolo") {
          this.#autoApprovePendingApprovals(live);
        }
      }
    }
    const saved = this.annotations?.update(convId, patch) || patch;
    this.invalidateTranscript(rawId);
    return { ok: true, annotations: saved };
  }

  async setArchived(convId, archived) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });
    this.invalidateTranscript(rawId);
    await this.sendRequest(archived ? "thread/archive" : "thread/unarchive", { threadId: rawId });
    this.annotations?.update(convId, { archived: Boolean(archived) });
    return { ok: true };
  }

  async deleteThread(convId) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });
    this.invalidateTranscript(rawId);
    await this.sendRequest("thread/delete", { threadId: rawId });
    this.rawByConvId.delete(convId);
    this.metaByRawId.delete(rawId);
    this.liveByRawId.delete(rawId);
    this.tokenUsageByRawId.delete(rawId);
    this.annotations?.remove(convId);
    return { ok: true };
  }

  async compactThread(convId) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });
    this.invalidateTranscript(rawId);
    await this.sendRequest("thread/compact/start", { threadId: rawId });
    return { ok: true, command: "compact", action: "compact_started" };
  }

  async reviewThread(convId, { delivery = "inline", scope = "uncommitted", branch = "", commitSha = "", instructions = "" } = {}) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });
    let target = { type: "uncommittedChanges" };
    const s = String(scope || "").toLowerCase();
    if ((s === "basebranch" || s === "base") && String(branch || "").trim()) {
      target = { type: "baseBranch", branch: String(branch).trim() };
    } else if (s === "commit" && String(commitSha || "").trim()) {
      target = { type: "commit", sha: String(commitSha).trim() };
    } else if (s === "custom" && String(instructions || "").trim()) {
      target = { type: "custom", instructions: String(instructions).trim() };
    }
    await this.sendRequest("review/start", {
      threadId: rawId,
      target,
      ...(delivery ? { delivery } : {}),
    });
    return { ok: true, command: "review", scope: s || "uncommitted", action: "review_started" };
  }

  async getRevertPoints(convId) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) return [];
    const res = await this.sendRequest("thread/read", { threadId: rawId, includeTurns: true }).catch(() => null);
    const turns = Array.isArray(res?.thread?.turns) ? res.thread.turns : [];
    const points = [];
    for (let i = 0; i < turns.length; i++) {
      const t = turns[i];
      if (!t?.id) continue;
      const items = Array.isArray(t.items) ? t.items : [];
      const userMsg = items.find((it) => it?.type === "userMessage");
      const previewText = Array.isArray(userMsg?.content)
        ? userMsg.content.map((c) => c?.text || "").filter(Boolean).join(" ")
        : (userMsg?.text || "");
      points.push({
        turnId: String(t.id),
        index: i + 1,
        preview: cleanTitle(previewText, `Turn ${i + 1}`),
        itemCount: items.length,
      });
    }
    return points;
  }

  async revertThread(convId, arg = "") {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });
    this.invalidateTranscript(rawId);
    const beforeTurnId = typeof arg === "string" ? arg : (arg?.beforeTurnId || arg?.turnId || "");
    if (!beforeTurnId) throw Object.assign(new Error("beforeTurnId is required for revert"), { statusCode: 400 });
    await this.sendRequest("thread/revert", { threadId: rawId, beforeTurnId: String(beforeTurnId) });
    return { ok: true, command: "revert", action: "reverted", beforeTurnId: String(beforeTurnId) };
  }

  async forkThread(convId, { model = "", cwd = "" } = {}) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Codex conversation not found"), { statusCode: 404 });
    const res = await this.sendRequest("thread/fork", {
      threadId: rawId,
      excludeTurns: true,
      ...(model ? { model } : {}),
      ...(cwd ? { cwd } : {}),
    });
    const thread = res?.thread;
    if (!thread?.id) throw new Error("Codex thread/fork did not return a thread");
    const newConvId = this.registerThreadMeta(thread);
    return {
      conversationId: newConvId,
      conversation: this.serializeConversation(thread),
    };
  }

  async getWorkspaceRoot(convId) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) return "";
    const live = this.liveByRawId.get(rawId);
    if (live?.cwd) return live.cwd;
    const meta = this.metaByRawId.get(rawId);
    if (meta?.cwd) return meta.cwd;
    try {
      const resp = await this.sendRequest("thread/read", { threadId: rawId, includeTurns: false });
      if (resp?.thread) this.registerThreadMeta(resp.thread);
      return resp?.thread?.cwd || "";
    } catch {
      return "";
    }
  }

  async readRateLimits() {
    const res = await this.sendRequest("account/rateLimits/read", {});
    this.lastRateLimits = { data: res, observedAt: Date.now() };
    return codexUsage(res, this.lastRateLimits.observedAt);
  }

  listKnownWorkspaces() {
    const counts = new Map();
    for (const meta of this.metaByRawId.values()) {
      const cwd = meta?.cwd;
      if (!cwd) continue;
      const cur = counts.get(cwd) || { path: cwd, name: path.basename(cwd), provider: "codex", sessionCount: 0, branch: "" };
      cur.sessionCount++;
      if (!cur.branch && meta.gitInfo?.branch) cur.branch = meta.gitInfo.branch;
      counts.set(cwd, cur);
    }
    return Array.from(counts.values());
  }

  async search(query, limit = 20) {
    const q = String(query || "").trim();
    if (!q) return [];
    const { rows } = await this.listThreads({ limit: Math.min(limit, 30), archived: false, searchTerm: q });
    const qLower = q.toLowerCase();
    return rows.map((row) => ({
      ...row,
      matchSource: row.annotations.title.toLowerCase().includes(qLower) ? "title" : "prompt",
      matchSnippet: row.telemetry.lastReplySnippet || row.state.summary || row.cwd,
    }));
  }
}
