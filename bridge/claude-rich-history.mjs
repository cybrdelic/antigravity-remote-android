import { createHash } from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { buildEditDiffSnippet, clip, stringifyCompact } from "./shared-utils.mjs";

export const IMAGE_MAX_BYTES = 5 * 1024 * 1024;
const PAGE_MAX_BYTES = 16 * 1024 * 1024;
const PAGE_MAX_IMAGES = 32;
const POOL_MAX_BYTES = 24 * 1024 * 1024;
const POOL_MAX_IMAGES = 64;
const ALLOW_MIME = { "image/png": "png", "image/jpeg": "jpg", "image/webp": "webp", "image/gif": "gif" };
const CLAUDE_MEDIA_EXTS = {
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".webp": "image/webp",
  ".gif": "image/gif",
  ".bmp": "image/bmp",
  ".svg": "image/svg+xml",
  ".mp4": "video/mp4",
  ".webm": "video/webm",
  ".mov": "video/quicktime",
  ".mp3": "audio/mpeg",
  ".wav": "audio/wav",
};
const WRAPPER_BLOCK_RE = /<(?:system-reminder|local-command(?:-caveat|-stdout)?|command-(?:name|message|args)|user-prompt-submit-hook|available-deferred-tools)\b[^>]*>[\s\S]*?<\/\1>/gi;
const LOOSE_WRAPPER_TAG_RE = /<(?:system-reminder|local-command(?:-caveat|-stdout)?|command-(?:name|message|args)|user-prompt-submit-hook|available-deferred-tools)\b/i;

const plain = (s, n = 4096) => (typeof s === "string" ? s.slice(0, n) : "");

export function safeMarkdown(source, n = 16384) {
  if (typeof source !== "string") return "";
  let cleaned = source.replace(/\x1b\[[0-?]*[ -/]*[@-~]/g, "");
  // Strip injected Claude wrapper XML blocks without dropping surrounding user text
  cleaned = cleaned.replace(/<(system-reminder|local-command-caveat|local-command-stdout|command-name|command-message|command-args|user-prompt-submit-hook|available-deferred-tools)\b[^>]*>[\s\S]*?<\/\1>/gi, "");
  if (LOOSE_WRAPPER_TAG_RE.test(cleaned) && !cleaned.replace(/<[^>]+>/g, "").trim()) return "";
  return cleaned
    .slice(0, n)
    .replace(/-----BEGIN [^-\r\n]{0,40}PRIVATE KEY-----[\s\S]*/ig, "[redacted private key]")
    .replace(/\b(?:sk-(?:ant-|proj-)?[a-z0-9_-]{16,}|gh[pousr]_[0-9a-z_]{20,}|github_pat_[a-z0-9_]{20,}|AKIA[0-9A-Z]{16}|xox[baprs]-[0-9a-z-]{12,})\b/ig, "[redacted credential]")
    .replace(/(\bBearer\s+)[a-zA-Z0-9._~+\/=\-]{8,}/ig, "$1[redacted credential]")
    .replace(/((?:["']?)(?:api[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token|client[_-]?secret|password)(?:["']?)\s*[:=]\s*)(?:"[^"\r\n]*"|'[^'\r\n]*'|[^\s,;\]}]+)/ig, "$1[redacted credential]")
    .replace(/!\s*(\[[^\]]*\]\(\s*(?:https?:|data:|blob:|javascript:)[^)]*\))/gi, "$1")
    .replace(/<\s*(?:img|image|picture)\b/ig, "&lt;image")
    .replace(/[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]/g, "")
    .trim();
}

function dimensions(mime, b) {
  if (mime === "image/png" && b.length >= 33 && b.subarray(0, 8).equals(Buffer.from("89504e470d0a1a0a", "hex")) && b.readUInt32BE(8) === 13 && b.toString("ascii", 12, 16) === "IHDR") {
    return [b.readUInt32BE(16), b.readUInt32BE(20)];
  }
  if (mime === "image/gif" && b.length >= 10 && (b.toString("ascii", 0, 6) === "GIF89a" || b.toString("ascii", 0, 6) === "GIF87a")) {
    return [b.readUInt16LE(6), b.readUInt16LE(8)];
  }
  if (mime === "image/jpeg" && b.length >= 11 && b[0] === 255 && b[1] === 216) {
    let p = 2;
    while (p + 4 < b.length && b[p] === 255) {
      if (b[p + 1] === 255) { p++; continue; }
      const id = b[p + 1], len = b.readUInt16BE(p + 2);
      if (len < 2 || p + 2 + len > b.length || id === 218) return null;
      if ([192, 193, 194, 195, 197, 198, 199, 201, 202, 203, 205, 206, 207].includes(id) && len >= 8) {
        return [b.readUInt16BE(p + 7), b.readUInt16BE(p + 5)];
      }
      p += 2 + len;
    }
  }
  if (mime === "image/webp" && b.length >= 30 && b.toString("ascii", 0, 4) === "RIFF" && b.toString("ascii", 8, 12) === "WEBP" && b.readUInt32LE(4) + 8 === b.length) {
    const code = b.toString("ascii", 12, 16);
    if (code === "VP8X" && !(b[20] & 0x02)) return [b.readUIntLE(24, 3) + 1, b.readUIntLE(27, 3) + 1];
    if (code === "VP8L" && b[20] === 47) { const v = b.readUInt32LE(21); return [(v & 16383) + 1, ((v >>> 14) & 16383) + 1]; }
    if (code === "VP8 " && b[23] === 157 && b[24] === 1 && b[25] === 42) return [b.readUInt16LE(26) & 16383, b.readUInt16LE(28) & 16383];
  }
  return null;
}

export function localInlineImage(source) {
  if (source?.type !== "base64" || !Object.hasOwn(ALLOW_MIME, source.media_type) || typeof source.data !== "string") return null;
  const encoded = source.data;
  if (!encoded.length || encoded.length > Math.ceil(IMAGE_MAX_BYTES / 3) * 4 || encoded.length % 4 !== 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(encoded)) return null;
  const bytes = Buffer.from(encoded, "base64");
  if (!bytes.length || bytes.length > IMAGE_MAX_BYTES || bytes.toString("base64") !== encoded) return null;
  const wh = dimensions(source.media_type, bytes);
  if (!wh || wh.some((x) => x < 1 || x > 8192) || wh[0] * wh[1] > 36_000_000) return null;
  return { mime: source.media_type, bytes, width: wh[0], height: wh[1] };
}

export class ClaudeImagePool {
  #available = new Map();
  #bytes = 0;
  constructor({ clock = Date.now, ttlMs = 20 * 60 * 1000 } = {}) {
    this.clock = clock;
    this.ttlMs = ttlMs;
  }
  #delete(token, x) { this.#available.delete(token); this.#bytes -= x.bytes.length; }
  #prune() {
    for (const [token, x] of this.#available) if (x.expiry <= this.clock()) this.#delete(token, x);
  }
  put(conversationId, value) {
    if (!/^provider:native:claude:[0-9a-f]{32}$/.test(conversationId)) return null;
    this.#prune();
    // Deterministic content-addressed token so repeated transcript polls never churn URLs or evict in-flight images
    const token = createHash("sha256")
      .update(conversationId)
      .update("|")
      .update(String(value.mime || ""))
      .update("|")
      .update(value.bytes)
      .digest("base64url")
      .slice(0, 24);
    const existing = this.#available.get(token);
    if (existing) {
      existing.expiry = this.clock() + this.ttlMs;
    } else {
      while (this.#bytes + value.bytes.length > POOL_MAX_BYTES || this.#available.size >= POOL_MAX_IMAGES) {
        const [oldTok, item] = this.#available.entries().next().value;
        this.#delete(oldTok, item);
      }
      this.#available.set(token, { ...value, conversationId, expiry: this.clock() + this.ttlMs });
      this.#bytes += value.bytes.length;
    }
    const name = "Claude Code image." + ALLOW_MIME[value.mime];
    return {
      name,
      mimeType: value.mime,
      sizeBytes: value.bytes.length,
      urlPath: "/api/conversations/" + encodeURIComponent(conversationId) + "/attachments/" + token,
      thumbUrlPath: "/api/conversations/" + encodeURIComponent(conversationId) + "/attachments/" + token,
    };
  }
  get(conversationId, token) {
    this.#prune();
    if (!/^[A-Za-z0-9_-]{24}$/.test(token)) return null;
    const item = this.#available.get(token);
    return item?.conversationId === conversationId ? item : null;
  }
}

function buildEditDiff(oldStr, newStr) {
  const { oldLines, newLines, snippet } = buildEditDiffSnippet(oldStr, newStr, {
    maxOldLines: 18,
    maxNewLines: 22,
    spaced: false,
    ellipsisStyle: "dots",
  });
  const added = newLines.filter((l, i) => oldLines[i] !== l).length || (newLines.length > oldLines.length ? newLines.length - oldLines.length : 0);
  const removed = oldLines.filter((l, i) => newLines[i] !== l).length || (oldLines.length > newLines.length ? oldLines.length - newLines.length : 0);
  return {
    addedLines: Math.max(added, newLines.length && !oldLines.length ? newLines.length : 0),
    removedLines: Math.max(removed, oldLines.length && !newLines.length ? oldLines.length : 0),
    diffSnippet: clip(snippet, 2500),
  };
}

export function mapClaudeToolUse(block, ctx = null) {
  const rawName = plain(block.name, 96) || "Claude tool";
  const input = block.input && typeof block.input === "object" ? block.input : {};
  const name = rawName.replace(/[^a-z0-9_.:/-]/ig, "").slice(0, 64) || "tool";
  const lower = rawName.toLowerCase();

  const base = {
    name: block.id || name,
    kind: "tool",
    label: name,
    summary: "Tool call",
    filePath: "",
    fileName: "",
    isReadOnly: false,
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
  };

  if (lower === "bash" || lower === "bash_command") {
    base.kind = "command";
    base.label = "Ran command";
    base.summary = clip(String(input.description || input.command || "Shell command").replace(/\s+/g, " "), 110);
    base.args = [input.command, input.description].filter(Boolean).join("\n");
    return base;
  }

  if (lower === "read" || lower === "view") {
    const fp = String(input.file_path || input.path || "");
    const fn = fp ? path.basename(fp) : "file";
    if (fp) ctx?.referencedPaths?.add(path.normalize(fp));
    base.kind = "read";
    base.isReadOnly = true;
    base.label = "Read";
    base.filePath = fp;
    base.fileName = fn;
    base.summary = input.offset ? `${fn} (L${input.offset})` : fn;
    base.args = fp;
    if (fp && ctx?.resolveLocalMediaEntry) {
      const mediaEntry = ctx.resolveLocalMediaEntry(fp);
      if (mediaEntry && mediaEntry.mediaKind === "image") {
        base.media.push(mediaEntry);
      }
    }
    return base;
  }

  if (lower === "glob" || lower === "grep" || lower === "ls" || lower === "websearch" || lower === "webfetch" || lower === "toolsearch") {
    base.kind = lower === "webfetch" ? "read" : "search";
    base.isReadOnly = true;
    base.label = lower === "websearch" ? "Web search" : (lower === "webfetch" ? "Fetched URL" : `Searched (${rawName})`);
    base.summary = clip(String(input.pattern || input.query || input.url || input.path || rawName), 110);
    base.filePath = typeof input.path === "string" ? input.path : "";
    base.fileName = base.filePath ? path.basename(base.filePath) : "";
    base.args = stringifyCompact(input, 1000);
    return base;
  }

  if (lower === "edit" || lower === "multiedit" || lower === "write" || lower === "notebookedit") {
    const fp = String(input.file_path || input.notebook_path || input.path || "");
    const fn = fp ? path.basename(fp) : "file";
    if (fp) ctx?.referencedPaths?.add(path.normalize(fp));
    base.kind = "edit";
    base.filePath = fp;
    base.fileName = fn;
    base.summary = fn;

    let addedLines = 0;
    let removedLines = 0;
    let diffSnippet = "";

    if (lower === "write") {
      base.label = "Wrote";
      const contentStr = typeof input.content === "string" ? input.content : "";
      const lines = contentStr ? contentStr.split(/\r?\n/) : [];
      addedLines = lines.length;
      diffSnippet = clip(lines.slice(0, 35).map((l) => `+${l}`).join("\n"), 2500);
    } else if (Array.isArray(input.edits)) {
      base.label = "Edited";
      const chunks = [];
      for (const ed of input.edits.slice(0, 12)) {
        const d = buildEditDiff(ed?.old_string, ed?.new_string);
        addedLines += d.addedLines;
        removedLines += d.removedLines;
        chunks.push(d.diffSnippet);
      }
      diffSnippet = clip(chunks.join("\n---\n"), 2500);
    } else {
      base.label = "Edited";
      const d = buildEditDiff(input.old_string, input.new_string);
      addedLines = d.addedLines;
      removedLines = d.removedLines;
      diffSnippet = d.diffSnippet;
    }

    base.addedLines = addedLines;
    base.removedLines = removedLines;
    base.diffSnippet = diffSnippet;
    base.args = fp;

    if (fp && ctx?.filesChangedMap) {
      const existing = ctx.filesChangedMap.get(fp) || {
        path: fp,
        name: fn,
        addedLines: 0,
        removedLines: 0,
        action: lower === "write" ? "created" : "edited",
      };
      existing.addedLines += addedLines;
      existing.removedLines += removedLines;
      ctx.filesChangedMap.set(fp, existing);
    }
    return base;
  }

  if (lower === "todowrite" || lower === "taskcreate" || lower === "taskupdate") {
    base.kind = "plan";
    base.isReadOnly = true;
    base.label = "Updated tasks";
    if (Array.isArray(input.todos)) {
      if (Array.isArray(ctx?.activeSteps)) {
        ctx.activeSteps.length = 0;
        for (const t of input.todos.slice(0, 20)) {
          ctx.activeSteps.push({
            title: String(t?.content || t?.activeForm || ""),
            status: t?.status === "completed" ? "completed" : (t?.status === "in_progress" ? "running" : "pending"),
          });
        }
        base.summary = `${ctx.activeSteps.length} task(s)`;
      } else {
        base.summary = `${Math.min(input.todos.length, 20)} task(s)`;
      }
    } else {
      base.summary = clip(String(input.subject || input.status || rawName), 100);
    }
    base.args = stringifyCompact(input, 1000);
    return base;
  }

  if (lower === "exitplanmode" || lower === "enterplanmode") {
    base.kind = "plan";
    base.isReadOnly = true;
    base.label = lower === "enterplanmode" ? "Entered plan mode" : "Proposed plan";
    const planText = typeof input.plan === "string" ? input.plan : "";
    base.summary = planText ? clip(planText.split(/\r?\n/)[0] || "Plan", 100) : base.label;
    base.output = clip(planText, 4000);
    if (planText && Array.isArray(ctx?.artifacts)) {
      const art = {
        name: "Claude Implementation Plan",
        title: "Claude Implementation Plan",
        kind: "plan",
        path: `plan://${block.id || Date.now()}`,
        uri: `plan://${block.id || Date.now()}`,
        sizeBytes: Buffer.byteLength(planText, "utf8"),
        content: planText,
        snippet: clip(planText, 220),
      };
      ctx.artifacts.push(art);
    }
    return base;
  }

  if (lower === "askuserquestion") {
    base.kind = "question";
    base.isReadOnly = true;
    base.label = "Asked question";
    const qs = Array.isArray(input.questions) ? input.questions : [];
    base.summary = clip(qs[0]?.question || "User input requested", 100);
    base.questions = qs.map((q) => ({
      header: String(q?.header || ""),
      question: String(q?.question || ""),
      multiSelect: Boolean(q?.multiSelect),
      options: Array.isArray(q?.options) ? q.options : [],
    }));
    return base;
  }

  if (lower === "agent" || lower === "task") {
    base.kind = "subagent";
    base.isReadOnly = true;
    base.label = input.subagent_type ? `Subagent (${input.subagent_type})` : "Subagent";
    base.summary = clip(String(input.description || input.prompt || "Delegated task"), 100);
    base.args = clip(String(input.prompt || ""), 1600);
    return base;
  }

  if (lower.startsWith("mcp__")) {
    const parts = rawName.split("__");
    base.kind = "tool";
    base.label = parts.length >= 2 ? `MCP · ${parts[1]}` : "MCP tool";
    base.summary = parts.slice(2).join(".") || rawName;
    base.args = stringifyCompact(input, 1200);
    return base;
  }

  base.args = stringifyCompact(input, 1200);
  base.summary = clip(stringifyCompact(input, 90), 90) || rawName;
  return base;
}

function isClaudeMainEntry(entry, { includeSidechain = false } = {}) {
  if (!entry || !["assistant", "user"].includes(entry.type)) return false;
  if (entry.parent_tool_use_id || entry.parent_agent_id || entry.isMeta) return false;
  if (!includeSidechain && entry.isSidechain) return false;
  const m = entry.message;
  if (m?.role && m.role !== entry.type) return false;
  return true;
}

/**
 * Resolve the on-disk Claude session JSONL file for a raw session UUID.
 */
export function resolveClaudeSessionJsonlPath(rawId, cwd = "", projectsRoot = path.join(os.homedir(), ".claude", "projects")) {
  const id = String(rawId || "").trim();
  if (!id || !/^[a-zA-Z0-9_-]{8,128}$/.test(id) || !projectsRoot) return "";
  const fileName = `${id}.jsonl`;
  try {
    if (cwd) {
      const encoded = String(cwd).replace(/[^a-zA-Z0-9]/g, "-");
      const candidate = path.join(projectsRoot, encoded, fileName);
      if (fs.existsSync(candidate)) return candidate;
    }
    if (!fs.existsSync(projectsRoot)) return "";
    for (const dir of fs.readdirSync(projectsRoot, { withFileTypes: true })) {
      if (!dir.isDirectory()) continue;
      const candidate = path.join(projectsRoot, dir.name, fileName);
      if (fs.existsSync(candidate)) return candidate;
    }
  } catch {}
  return "";
}

/**
 * Reconstruct the active main-thread user/assistant message chain from a Claude JSONL file.
 * Unlike SDK getSessionMessages (which aborts on a single orphaned parentUuid), this walks
 * backward along parentUuid, preserves rewind forks/compaction resets, and bridges across
 * interrupted/missing parentUuid links so earlier conversation turns are never silently dropped.
 */
export function extractClaudeMainChainFromJsonl(rawText, { includeSidechain = false } = {}) {
  if (typeof rawText !== "string" || !rawText.trim()) return [];
  const entries = [];
  for (const line of rawText.split(/\r?\n/)) {
    if (!line) continue;
    try {
      const obj = JSON.parse(line);
      if (obj && typeof obj === "object") entries.push(obj);
    } catch {}
  }
  if (!entries.length) return [];

  const byUuid = new Map();
  const mainList = [];
  entries.forEach((e, idx) => {
    if (e.uuid) byUuid.set(String(e.uuid), { e, idx });
    if (isClaudeMainEntry(e, { includeSidechain })) mainList.push({ e, idx });
  });
  if (!mainList.length) return [];

  const seenIdx = new Set();
  const chain = [];
  let cur = mainList[mainList.length - 1];
  while (cur && !seenIdx.has(cur.idx)) {
    seenIdx.add(cur.idx);
    if (isClaudeMainEntry(cur.e, { includeSidechain })) {
      chain.push(cur.e);
    }
    const parentUuid = cur.e.parentUuid ? String(cur.e.parentUuid) : "";
    if (parentUuid && byUuid.has(parentUuid)) {
      cur = byUuid.get(parentUuid);
    } else if (parentUuid && !byUuid.has(parentUuid)) {
      let prev = null;
      for (let i = mainList.length - 1; i >= 0; i--) {
        if (mainList[i].idx < cur.idx && !seenIdx.has(mainList[i].idx)) {
          prev = mainList[i];
          break;
        }
      }
      cur = prev;
    } else {
      cur = null;
    }
  }
  chain.reverse();
  return chain;
}

/**
 * Inspect whether the tail of a Claude entry sequence has unanswered tool calls or an
 * incomplete turn (interrupted mid-tool, streaming with null stop_reason, or unanswered user turn).
 */
export function inspectClaudeTailState(entries, { includeSidechain = false } = {}) {
  const openTools = new Map();
  let lastMainEntry = null;
  let lastMainAssistant = null;
  for (const entry of Array.isArray(entries) ? entries : []) {
    if (!isClaudeMainEntry(entry, { includeSidechain })) continue;
    lastMainEntry = entry;
    if (entry.type === "assistant") lastMainAssistant = entry;
    const entryMs = entry.timestamp ? (Date.parse(entry.timestamp) || 0) : 0;
    const m = entry.message;
    const blocks = typeof m?.content === "string" ? [{ type: "text", text: m.content }] : m?.content;
    if (!Array.isArray(blocks)) continue;
    if (entry.type === "assistant") {
      for (const b of blocks) {
        if (b?.type === "tool_use" && b.id) {
          openTools.set(String(b.id), { id: String(b.id), name: String(b.name || "tool"), startedMs: entryMs });
        }
      }
    } else if (entry.type === "user") {
      for (const b of blocks) {
        if (b?.type === "tool_result" && b.tool_use_id) {
          openTools.delete(String(b.tool_use_id));
        }
      }
    }
  }

  const lastStopReason = lastMainEntry?.type === "assistant" ? lastMainEntry.message?.stop_reason : undefined;
  const incompleteStop = lastMainEntry?.type === "assistant"
    && (lastStopReason === "tool_use" || lastStopReason === null || lastStopReason === "");
  const endsWithUser = lastMainEntry?.type === "user";
  const endedMidTurn = !includeSidechain && (openTools.size > 0 || incompleteStop || endsWithUser);

  let stopReasonHint = "";
  if (openTools.size > 0) {
    const latest = Array.from(openTools.values()).at(-1);
    stopReasonHint = `Stopped mid-tool (${latest?.name || "tool"}) before finishing`;
  } else if (incompleteStop) {
    stopReasonHint = "Stopped before finishing response";
  } else if (endsWithUser) {
    stopReasonHint = "Stopped before Claude responded";
  }

  return {
    openTools,
    lastMainEntry,
    lastMainAssistant,
    lastStopReason,
    endedMidTurn,
    stopReasonHint,
  };
}

export function detectClaudeExternalActivity(entries, lastModifiedMs = 0, nowMs = Date.now()) {
  const mtime = Number(lastModifiedMs || 0);
  const tail = inspectClaudeTailState(entries);
  const baseStop = { endedMidTurn: tail.endedMidTurn, stopReason: tail.endedMidTurn ? tail.stopReasonHint : "" };
  if (!mtime || nowMs - mtime > 900_000) {
    return { working: false, focus: "", startedMs: 0, openToolCount: tail.openTools.size, ...baseStop };
  }
  if (tail.openTools.size > 0) {
    const latest = Array.from(tail.openTools.values()).at(-1);
    return {
      working: true,
      focus: `Running ${latest?.name || "tool"}…`,
      startedMs: latest?.startedMs || mtime,
      openToolCount: tail.openTools.size,
      endedMidTurn: tail.endedMidTurn,
      stopReason: tail.stopReasonHint,
    };
  }
  if (nowMs - mtime > 25_000) {
    return { working: false, focus: "", startedMs: 0, openToolCount: 0, ...baseStop };
  }
  if (tail.lastMainEntry?.type === "user") {
    const startedMs = tail.lastMainEntry.timestamp ? (Date.parse(tail.lastMainEntry.timestamp) || mtime) : mtime;
    return { working: true, focus: "Thinking…", startedMs, openToolCount: 0, ...baseStop };
  }
  const stopReason = tail.lastMainEntry?.message?.stop_reason;
  if (tail.lastMainEntry?.type === "assistant" && (stopReason === null || stopReason === undefined || stopReason === "")) {
    const startedMs = tail.lastMainEntry.timestamp ? (Date.parse(tail.lastMainEntry.timestamp) || mtime) : mtime;
    return { working: true, focus: "Claude responding…", startedMs, openToolCount: 0, ...baseStop };
  }
  return { working: false, focus: "", startedMs: 0, openToolCount: 0, ...baseStop };
}

export function claudeRichItems(entries, conversationId, pool, { includeSidechain = false, isRunning = false, cwd = "" } = {}) {
  let pageBytes = 0, pageImages = 0;
  const media = [];
  const mediaKeys = new Set();
  const artifacts = [];
  const filesChangedMap = new Map();
  const referencedPaths = new Set();
  const activeSteps = [];
  const items = [];
  const stepsByToolUseId = new Map();

  let latestUsage = null;
  let cumulativeInputTokens = 0;
  let cumulativeOutputTokens = 0;
  let cumulativeCacheTokens = 0;
  let activeModel = "claude";

  const pushTopMedia = (item) => {
    if (!item) return null;
    const key = item.path || item.urlPath || item.name;
    if (key && !mediaKeys.has(key)) {
      mediaKeys.add(key);
      media.push(item);
    }
    return item;
  };

  const resolveLocalMediaEntry = (rawPath, caption = "") => {
    let clean = String(rawPath || "").trim().replace(/^<(.+)>$/, "$1").trim();
    if (!clean || /^https?:\/\//i.test(clean) || clean.startsWith("data:") || clean.startsWith("/api/")) return null;
    if (/^file:\/\//i.test(clean)) {
      try { clean = decodeURIComponent(clean.replace(/^file:\/\/\/?/i, (m) => (m.length === 8 && /^file:\/\/\/[a-zA-Z]:/.test(clean) ? "" : "/"))); } catch {}
    }
    clean = clean.split("#")[0].split("?")[0].trim();
    if (!clean) return null;
    const candidates = path.isAbsolute(clean) ? [clean] : (cwd ? [path.resolve(cwd, clean)] : []);
    for (const cand of candidates) {
      const ext = path.extname(cand).toLowerCase();
      const mime = CLAUDE_MEDIA_EXTS[ext];
      if (!mime) continue;
      try {
        if (!fs.existsSync(cand) || !fs.statSync(cand).isFile()) continue;
        const norm = path.normalize(cand);
        referencedPaths.add(norm);
        const st = fs.statSync(norm);
        const mediaKind = mime.startsWith("video/") ? "video" : (mime.startsWith("audio/") ? "audio" : "image");
        const urlPath = `/api/conversations/${encodeURIComponent(conversationId)}/file?path=${encodeURIComponent(norm)}&raw=1`;
        const thumbUrlPath = mediaKind === "video"
          ? `/api/conversations/${encodeURIComponent(conversationId)}/file?path=${encodeURIComponent(norm)}&thumb=1`
          : urlPath;
        return pushTopMedia({
          name: path.basename(norm),
          path: norm,
          mimeType: mime,
          mediaKind,
          sizeBytes: st.size,
          caption: caption || path.basename(norm),
          urlPath,
          thumbUrlPath,
        });
      } catch {}
    }
    return null;
  };

  const capture = (block) => {
    if (!pool || pageImages >= PAGE_MAX_IMAGES) return null;
    const parsed = localInlineImage(block?.source);
    if (!parsed || pageBytes + parsed.bytes.length > PAGE_MAX_BYTES) return null;
    const item = pool.put(conversationId, parsed);
    if (!item) return null;
    if (!mediaKeys.has(item.urlPath)) {
      pageBytes += parsed.bytes.length;
      pageImages++;
    }
    return pushTopMedia(item);
  };

  let openTurn = null;
  let turnStartMs = 0;
  let turnLastMs = 0;

  const flushOpenTurn = () => {
    if (!openTurn) return;
    const durationSec = turnStartMs && turnLastMs && turnLastMs >= turnStartMs
      ? Math.max(1, Math.round((turnLastMs - turnStartMs) / 1000))
      : 0;
    const text = openTurn.textParts.join("\n\n").slice(0, 65536);
    const hasContent = Boolean(text || openTurn.media.length || openTurn.thoughts.length || openTurn.steps.length || openTurn.filesChanged.length || openTurn.artifacts.length);
    if (hasContent) {
      const exploredCount = openTurn.steps.filter((s) => s.isReadOnly).length;
      const out = {
        kind: "assistant",
        timestamp: openTurn.timestamp || "",
        model: openTurn.model || activeModel,
        text,
        isLive: false,
        wasStopped: false,
        filesChanged: openTurn.filesChanged,
        artifacts: openTurn.artifacts,
        media: openTurn.media,
      };
      if (openTurn.thoughts.length || openTurn.steps.length || durationSec > 0) {
        out.activity = {
          durationSec,
          exploredCount,
          thoughts: openTurn.thoughts,
          steps: openTurn.steps,
        };
      }
      items.push(out);
    }
    openTurn = null;
    turnStartMs = 0;
    turnLastMs = 0;
  };

  const ensureOpenTurn = (entryTs, model) => {
    if (!openTurn) {
      openTurn = {
        timestamp: entryTs || "",
        model: model || activeModel,
        textParts: [],
        thoughts: [],
        steps: [],
        filesChanged: [],
        artifacts: [],
        media: [],
      };
    } else {
      if (entryTs) openTurn.timestamp = entryTs;
      if (model) openTurn.model = model;
    }
    return openTurn;
  };

  const ctx = {
    referencedPaths,
    filesChangedMap,
    activeSteps,
    artifacts,
    resolveLocalMediaEntry,
  };

  for (const entry of Array.isArray(entries) ? entries : []) {
    if (!["assistant", "user"].includes(entry?.type) || entry.isMeta) {
      continue;
    }
    if (!includeSidechain && (entry.parent_tool_use_id || entry.parent_agent_id || entry.isSidechain)) {
      continue;
    }
    const m = entry.message;
    if (m?.role && m.role !== entry.type) continue;
    const blocks = typeof m?.content === "string" ? [{ type: "text", text: m.content }] : m?.content;
    if (!Array.isArray(blocks)) continue;

    const entryTs = typeof entry.timestamp === "string" ? entry.timestamp : "";
    const entryMs = entryTs ? Date.parse(entryTs) : 0;
    if (entryMs > 0) {
      if (!turnStartMs) turnStartMs = entryMs;
      turnLastMs = entryMs;
    }

    if (entry.type === "assistant") {
      const rawModel = typeof m?.model === "string" ? m.model.trim() : "";
      const usableModel = rawModel && rawModel !== "<synthetic>" ? rawModel : "";
      if (usableModel) activeModel = usableModel;
      if (m?.usage && typeof m.usage === "object") {
        latestUsage = m.usage;
        cumulativeInputTokens += Number(m.usage.input_tokens || 0);
        cumulativeOutputTokens += Number(m.usage.output_tokens || 0);
        cumulativeCacheTokens += Number(m.usage.cache_read_input_tokens || 0) + Number(m.usage.cache_creation_input_tokens || 0);
      }

      const turn = ensureOpenTurn(entryTs, usableModel);
      for (const block of blocks.slice(0, 96)) {
        if (!block || typeof block !== "object") continue;
        if (block.type === "thinking") {
          const think = safeMarkdown(block.thinking || block.text || "", 12000);
          if (think) turn.thoughts.push(think);
        } else if (block.type === "text") {
          const s = safeMarkdown(block.text, 32768);
          if (s) {
            turn.textParts.push(s);
            const mdMediaRx = /!?\[([^\]]*)\]\(([^)]+)\)/g;
            let mm;
            while ((mm = mdMediaRx.exec(s)) !== null) {
              resolveLocalMediaEntry(mm[2], mm[1]);
            }
          }
        } else if (block.type === "image") {
          const img = capture(block);
          if (img) turn.media.push(img);
        } else if (block.type === "tool_use") {
          const beforeArtLen = artifacts.length;
          const step = mapClaudeToolUse(block, ctx);
          turn.steps.push(step);
          if (block.id) stepsByToolUseId.set(block.id, step);
          if (step.filePath && !turn.filesChanged.includes(step.filePath)) {
            turn.filesChanged.push(step.filePath);
          }
          if (artifacts.length > beforeArtLen) {
            turn.artifacts.push(...artifacts.slice(beforeArtLen));
          }
        }
      }
      continue;
    }

    // entry.type === "user"
    const userMessages = [];
    const userMedia = [];
    const orphanResultSteps = [];

    for (const block of blocks.slice(0, 64)) {
      if (!block || typeof block !== "object") continue;
      if (block.type === "tool_result") {
        const children = typeof block.content === "string"
          ? [{ type: "text", text: block.content }]
          : Array.isArray(block.content)
            ? block.content.slice(0, 24)
            : [];
        const output = [];
        const stepMedia = [];
        for (const child of children) {
          if (child?.type === "text") {
            const content = safeMarkdown(child.text, 3072);
            if (content) output.push(content);
          } else if (child?.type === "image") {
            const img = capture(child);
            if (img) stepMedia.push(img);
          }
        }
        const joinedOut = output.join("\n\n").slice(0, 4096);
        const targetStep = block.tool_use_id ? stepsByToolUseId.get(block.tool_use_id) : null;
        if (targetStep) {
          if (joinedOut) targetStep.output = targetStep.output ? `${targetStep.output}\n${joinedOut}` : joinedOut;
          if (stepMedia.length) targetStep.media.push(...stepMedia);
          targetStep.status = block.is_error ? "ERROR" : "DONE";
        } else {
          orphanResultSteps.push({
            name: "Claude tool result",
            kind: "tool",
            label: "Tool result",
            summary: block.is_error ? "Tool returned an error" : "Recorded tool output",
            isReadOnly: true,
            output: joinedOut,
            status: block.is_error ? "ERROR" : "DONE",
            media: stepMedia,
          });
        }
      } else if (block.type === "text") {
        const s = safeMarkdown(block.text, 16384);
        if (s) userMessages.push(s);
      } else if (block.type === "image") {
        const img = capture(block);
        if (img) userMedia.push(img);
        else userMessages.push("[Image unavailable in the stored session]");
      }
    }

    if (orphanResultSteps.length) {
      const turn = ensureOpenTurn(entryTs, "");
      turn.steps.push(...orphanResultSteps);
    }

    const userText = userMessages.join("\n\n").slice(0, 16384);
    if (userText || userMedia.length) {
      flushOpenTurn();
      turnStartMs = entryMs || Date.now();
      turnLastMs = turnStartMs;
      items.push({
        kind: "user",
        timestamp: entryTs,
        model: "",
        text: userText,
        isLive: false,
        wasStopped: false,
        activity: null,
        filesChanged: [],
        artifacts: [],
        media: userMedia,
      });
    }
  }

  flushOpenTurn();

  const tail = inspectClaudeTailState(entries, { includeSidechain });
  if (tail.openTools.size > 0) {
    const stepStatus = isRunning ? "RUNNING" : "STOPPED";
    for (const item of items) {
      for (const step of item.activity?.steps || []) {
        if (tail.openTools.has(step.name)) {
          step.status = stepStatus;
        }
      }
    }
  }
  if (!isRunning && tail.endedMidTurn && items.length > 0) {
    const tailItem = items[items.length - 1];
    if (tailItem.kind === "assistant" && (tail.openTools.size > 0 || tail.lastStopReason === "tool_use" || tail.lastStopReason === null || tail.lastStopReason === "")) {
      tailItem.wasStopped = true;
      tailItem.isLive = false;
    }
  }

  const contextInput = Number(latestUsage?.input_tokens || 0);
  const contextCache = Number(latestUsage?.cache_read_input_tokens || 0) + Number(latestUsage?.cache_creation_input_tokens || 0);
  const contextOutput = Number(latestUsage?.output_tokens || 0);
  const contextUsedTokens = contextInput + contextCache + contextOutput;

  return {
    items,
    media,
    artifacts,
    filesChanged: Array.from(filesChangedMap.values()),
    referencedPaths: Array.from(referencedPaths),
    activeSteps,
    endedMidTurn: tail.endedMidTurn,
    openToolCount: tail.openTools.size,
    stopReasonHint: tail.stopReasonHint,
    usageSummary: {
      activeModel,
      contextUsedTokens,
      inputTokens: contextInput,
      cacheReadTokens: contextCache,
      outputTokens: contextOutput,
      cumulativeInputTokens,
      cumulativeOutputTokens,
      cumulativeCacheTokens,
    },
  };
}
