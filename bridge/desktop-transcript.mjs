import fs from "node:fs";
import path from "node:path";
import { detectRunningDesktopBackgroundTasks } from "./feed-progress.mjs";
import { readDesktopLogIncremental } from "./gemini-helpers.mjs";
import { buildEditDiffSnippet, buildWriteDiffSnippet, countLines, inferContextLimit } from "./shared-utils.mjs";

export const IMAGE_EXTS = new Set([".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"]);
export const VIDEO_EXTS = new Set([".mp4", ".webm", ".mov", ".m4v", ".mkv", ".avi", ".3gp"]);
export const AUDIO_EXTS = new Set([".mp3", ".wav", ".m4a", ".ogg", ".oga", ".aac", ".flac", ".opus"]);
export const PREVIEWABLE_DOC_EXTS = new Set([".md", ".txt", ".pdf", ".html", ".htm", ".json", ".csv", ".svg"]);
export const TEXT_EXTS = new Set([
  ".md", ".txt", ".json", ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx",
  ".java", ".kt", ".py", ".ps1", ".sh", ".bat", ".cmd", ".xml", ".html",
  ".htm", ".css", ".scss", ".yaml", ".yml", ".toml", ".ini", ".cfg",
  ".sql", ".c", ".cpp", ".h", ".hpp", ".rs", ".go", ".rb", ".php",
  ".csv", ".log", ".gradle", ".properties", ".gitignore", ".svg",
]);
export const BLOCKED_BASENAMES = new Set(["bridge-config.json", "ls-env.json", ".env", "id_rsa", "id_ed25519"]);
export const MIME_BY_EXT = {
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".webp": "image/webp",
  ".gif": "image/gif",
  ".bmp": "image/bmp",
  ".svg": "image/svg+xml",
  ".mp4": "video/mp4",
  ".m4v": "video/mp4",
  ".webm": "video/webm",
  ".mov": "video/quicktime",
  ".mkv": "video/x-matroska",
  ".avi": "video/x-msvideo",
  ".3gp": "video/3gpp",
  ".mp3": "audio/mpeg",
  ".wav": "audio/wav",
  ".m4a": "audio/mp4",
  ".ogg": "audio/ogg",
  ".oga": "audio/ogg",
  ".aac": "audio/aac",
  ".flac": "audio/flac",
  ".opus": "audio/opus",
  ".pdf": "application/pdf",
  ".html": "text/html; charset=utf-8",
  ".htm": "text/html; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".md": "text/markdown; charset=utf-8",
  ".txt": "text/plain; charset=utf-8",
  ".csv": "text/csv; charset=utf-8",
};

export function mediaKindFor(ext, mimeType = "") {
  const lowExt = String(ext || "").toLowerCase();
  const lowMime = String(mimeType || "").toLowerCase();
  if (VIDEO_EXTS.has(lowExt) || lowMime.startsWith("video/")) return "video";
  if (AUDIO_EXTS.has(lowExt) || lowMime.startsWith("audio/")) return "audio";
  if (IMAGE_EXTS.has(lowExt) || lowExt === ".svg" || lowMime.startsWith("image/")) return "image";
  return "";
}

export function safeStatSig(targetPath) {
  try {
    const st = fs.statSync(targetPath);
    return `${Math.round(st.mtimeMs)}:${st.size}`;
  } catch {
    return "0:0";
  }
}

export function lruSet(map, key, val, limit = 64) {
  if (map.has(key)) map.delete(key);
  map.set(key, val);
  if (map.size > limit) {
    const oldest = map.keys().next().value;
    map.delete(oldest);
  }
}

export function unquoteArg(val) {
  if (typeof val !== "string") return val;
  const trimmed = val.trim();
  if (
    (trimmed.startsWith('"') && trimmed.endsWith('"'))
    || (trimmed.startsWith("[") && trimmed.endsWith("]"))
    || (trimmed.startsWith("{") && trimmed.endsWith("}"))
  ) {
    try { return JSON.parse(trimmed); } catch {}
  }
  return val;
}

export function fileUriToLocalPath(rawUri) {
  if (!rawUri) return "";
  let s = String(rawUri).trim();
  if (!s) return "";
  if (s.startsWith("file:///")) {
    s = s.slice("file:///".length);
    try { s = decodeURIComponent(s); } catch {}
    if (/^\/[A-Za-z]:/.test(s)) s = s.slice(1);
    s = s.replace(/\//g, path.sep);
  } else if (s.startsWith("file://")) {
    s = s.slice("file://".length);
    try { s = decodeURIComponent(s); } catch {}
    s = s.replace(/\//g, path.sep);
  } else {
    s = s.replace(/\//g, path.sep);
  }
  return s;
}

export function extractUserRequest(raw) {
  if (!raw) return "";
  const m = raw.match(/<USER_REQUEST>\s*([\s\S]*?)\s*<\/USER_REQUEST>/i);
  if (m && m[1]) return m[1].trim();
  return raw
    .replace(/<ADDITIONAL_METADATA>[\s\S]*?<\/ADDITIONAL_METADATA>/gi, "")
    .replace(/<USER_SETTINGS_CHANGE>[\s\S]*?<\/USER_SETTINGS_CHANGE>/gi, "")
    .trim();
}

function extractSystemMessageAsUser(raw) {
  if (!raw) return null;
  const m = raw.match(/\[Message\]\s+timestamp=([^\s]+)\s+sender=([^\s]+)\s+priority=([^\s]+)\s+content=([\s\S]*?)(?:<\/SYSTEM_MESSAGE>|$)/i);
  if (!m) return null;
  const sender = m[2].trim();
  const content = m[4].trim();
  if (!content) return null;
  if (sender.includes("/task-") || content.startsWith('Task id "') || content.startsWith("BROWSER_HOST_FACTS")) return null;
  if (content.startsWith("[MOBILE_USER] ")) return content.slice("[MOBILE_USER] ".length).trim();
  if (content.startsWith("[MOBILE_STOP]")) return "Stop current task.";
  if (/^[0-9a-f]{8}-[0-9a-f]{4}-/i.test(sender)) return null;
  return content;
}

export function makeMediaEntry(convId, filePath, mimeType, caption = "", statMemo = null) {
  const norm = path.normalize(filePath);
  const ext = path.extname(norm).toLowerCase();
  const mediaKind = mediaKindFor(ext, mimeType) || "image";
  const defaultMime = mediaKind === "video" ? "video/mp4" : (mediaKind === "audio" ? "audio/mpeg" : "image/png");
  const mime = mimeType || MIME_BY_EXT[ext] || defaultMime;
  let sizeBytes = 0;
  try {
    if (statMemo && statMemo.has(norm)) {
      const st = statMemo.get(norm);
      if (st?.isFile) sizeBytes = st.sizeBytes;
    } else {
      const st = fs.existsSync(norm) ? fs.statSync(norm) : null;
      const isFile = Boolean(st && st.isFile());
      if (statMemo) statMemo.set(norm, { isFile, sizeBytes: isFile ? st.size : 0 });
      if (isFile) sizeBytes = st.size;
    }
  } catch {}
  const urlPath = `/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(norm)}&raw=1`;
  const thumbUrlPath = mediaKind === "video"
    ? `/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(norm)}&thumb=1`
    : (mediaKind === "image" ? urlPath : "");
  return {
    name: path.basename(norm),
    path: norm,
    mimeType: mime,
    mediaKind,
    sizeBytes,
    caption,
    urlPath,
    thumbUrlPath,
  };
}

export function humanizeToolName(name) {
  const clean = String(name || "tool")
    .replace(/^mcp_[^_]+_/, "")
    .replace(/^default_api:/, "")
    .replace(/[_-]+/g, " ")
    .trim();
  if (!clean) return "Tool";
  return clean.replace(/\b[a-z]/g, (ch) => ch.toUpperCase());
}

export function formatToolPresentGerund(name, rawArgs) {
  const args = {};
  if (rawArgs && typeof rawArgs === "object") {
    for (const [k, v] of Object.entries(rawArgs)) args[k] = unquoteArg(v);
  }
  const pathStr = args.Path ? String(args.Path) : (args.AbsolutePath ? String(args.AbsolutePath) : "");
  const baseName = pathStr ? path.basename(pathStr) : "";
  if (name === "invoke_subagent") {
    const tn = String(args.TypeName || "").toLowerCase();
    const role = String(args.Role || "").trim();
    if (tn === "browser" || role.toLowerCase().includes("browser")) {
      return role && role.toLowerCase() !== "browser" ? `Using browser · ${role}` : "Using browser";
    }
    if (tn === "research") return role ? `Researching · ${role}` : "Researching";
    if (tn === "image-generator") return role ? `Generating image · ${role}` : "Generating image";
    return role ? `Running subagent · ${role}` : "Running subagent";
  }
  if (name === "search_web") return args.query ? `Searching web · ${String(args.query).slice(0, 60)}` : "Searching web";
  if (name === "run_command" || name === "command_status") {
    return args.toolSummary ? String(args.toolSummary).slice(0, 72) : "Running command";
  }
  if (name === "read_file" || name === "view_file") return baseName ? `Reading ${baseName}` : "Reading file";
  if (name === "edit_file" || name === "replace_file_content" || name === "multi_replace_file_content") {
    return baseName ? `Editing ${baseName}` : "Editing file";
  }
  if (name === "write_file" || name === "write_to_file") return baseName ? `Writing ${baseName}` : "Writing file";
  if (name === "grep_search" || name === "find_by_name" || name === "list_dir") return "Searching codebase";
  if (name === "run_workflow") return args.Description ? `Running workflow · ${String(args.Description).slice(0, 56)}` : "Running workflow";
  if (name === "schedule") return args.CronExpression ? "Scheduling job" : "Setting timer";
  if (name === "ask_question") return "Waiting for your answer";
  return `Running ${humanizeToolName(name)}`;
}

export function cleanMarkdownSnippet(text, maxLen = 180) {
  if (!text) return "";
  return String(text)
    .replace(/```[\s\S]*?```/g, " ")
    .replace(/!\[([^\]]*)\]\([^)]*\)/g, (_, alt) => (alt && alt.trim() ? alt.trim() : "[image]"))
    .replace(/\[([^\]]+)\]\((?:file:\/\/\/|https?:\/\/|conversation:\/\/)[^)]*\)/gi, "$1")
    .replace(/file:\/\/\/[^\s)]+/gi, "")
    .replace(/\[MOBILE_USER\]\s*/g, "")
    .replace(/[#*`>\[\]]/g, "")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, maxLen);
}

export function deriveStatusMetadata(runState, flags) {
  const isRunning = runState === "RUN_STATE_RUNNING";
  if (flags.hasPendingQuestion) {
    return {
      derivedState: "waiting_input",
      statusLabel: "Waiting for answer",
      statusDetail: flags.questionSummary || "Agent asked a clarifying question",
    };
  }
  if (isRunning) {
    return {
      derivedState: "running",
      statusLabel: "Working",
      isWorking: true,
      statusDetail: flags.currentFocus || flags.lastToolDetail || (flags.lastTool ? `Running ${humanizeToolName(flags.lastTool)}` : "Agent working"),
    };
  }
  if (flags.stoppedMidTurn) {
    return {
      derivedState: "stopped",
      statusLabel: "Stopped",
      statusDetail: flags.stopReason || "Stopped before completing",
    };
  }
  if (flags.hasPendingPlan) {
    return {
      derivedState: "waiting_input",
      statusLabel: "Plan Ready",
      statusDetail: "Implementation Plan ready for review",
    };
  }
  if (flags.hasCompletedTurn) {
    return {
      derivedState: "completed",
      statusLabel: "Completed",
      statusDetail: flags.lastDurationSec ? `Completed in ${flags.lastDurationSec}s` : "Turn completed",
    };
  }
  return {
    derivedState: "idle",
    statusLabel: "Idle",
    isWorking: false,
    statusDetail: "",
  };
}

function readTailLinesSync(filePath, maxTailBytes = 256 * 1024) {
  const fd = fs.openSync(filePath, "r");
  try {
    const st = fs.fstatSync(fd);
    const mtimeMs = Math.round(st.mtimeMs);
    if (!st.size) return { size: 0, mtimeMs, lines: [], truncatedHead: false };
    const start = Math.max(0, st.size - maxTailBytes);
    const len = st.size - start;
    const buf = Buffer.allocUnsafe(len);
    const bytesRead = fs.readSync(fd, buf, 0, len, start);
    const lines = buf.subarray(0, bytesRead).toString("utf8").split(/\r?\n/);
    if (start > 0 && lines.length) lines.shift();
    return { size: st.size, mtimeMs, lines: lines.filter(Boolean), truncatedHead: start > 0 };
  } finally {
    fs.closeSync(fd);
  }
}

function readFullLinesMap(convDir, neededIndices) {
  const map = new Map();
  if (!neededIndices.size) return map;
  const fullPath = path.join(convDir, ".system_generated", "logs", "transcript_full.jsonl");
  if (!fs.existsSync(fullPath)) return map;
  try {
    const tail = readTailLinesSync(fullPath, 512 * 1024);
    for (let i = tail.lines.length - 1; i >= 0; i--) {
      const line = tail.lines[i];
      if (!line) continue;
      try {
        const obj = JSON.parse(line);
        const key = obj.step_index;
        if (key !== undefined && neededIndices.has(key)) {
          map.set(key, obj);
          if (map.size >= neededIndices.size) return map;
        }
      } catch {}
    }
    if (!tail.truncatedHead) {
      for (const idx of neededIndices) {
        if (map.has(idx)) continue;
        const line = tail.lines[idx];
        if (!line) continue;
        try {
          const obj = JSON.parse(line);
          map.set(obj.step_index ?? idx, obj);
        } catch {}
      }
      return map;
    }
    if (map.size < neededIndices.size) {
      const raw = fs.readFileSync(fullPath, "utf8");
      const lines = raw.split(/\r?\n/);
      for (const idx of neededIndices) {
        if (map.has(idx)) continue;
        const line = lines[idx];
        if (!line) continue;
        try {
          const obj = JSON.parse(line);
          map.set(obj.step_index ?? idx, obj);
        } catch {}
      }
    }
  } catch {}
  return map;
}

function getLatestTasksSignature(convDir) {
  try {
    const td = path.join(convDir, ".system_generated", "tasks");
    if (!fs.existsSync(td)) return "";
    let maxMtime = 0;
    let totalSize = 0;
    let count = 0;
    for (const name of fs.readdirSync(td)) {
      if (!name.endsWith(".log") && !name.startsWith("task-")) continue;
      try {
        const st = fs.statSync(path.join(td, name));
        if (st.isFile()) {
          count++;
          totalSize += st.size;
          if (st.mtimeMs > maxMtime) maxMtime = Math.round(st.mtimeMs);
        }
      } catch {}
    }
    return count ? `${count}:${maxMtime}:${totalSize}` : "";
  } catch {
    return "";
  }
}

function isTaskLogRecentlyActive(convDir, taskId, maxAgeMs = 900_000) {
  if (!convDir || !taskId) return false;
  try {
    const shortId = path.basename(String(taskId).trim());
    for (const p of [
      path.join(convDir, ".system_generated", "tasks", `${shortId}.log`),
      path.join(convDir, ".system_generated", "tasks", shortId),
    ]) {
      if (!fs.existsSync(p)) continue;
      const st = fs.statSync(p);
      if (st.isFile() && (Date.now() - st.mtimeMs) < maxAgeMs) return true;
    }
  } catch {}
  return false;
}

function readTaskLogTail(convDir, taskId, maxChars = 2200) {
  if (!convDir || !taskId) return "";
  try {
    const shortId = path.basename(String(taskId).trim());
    for (const p of [
      path.join(convDir, ".system_generated", "tasks", `${shortId}.log`),
      path.join(convDir, ".system_generated", "tasks", shortId),
    ]) {
      if (!fs.existsSync(p)) continue;
      const st = fs.statSync(p);
      if (!st.isFile() || st.size === 0) continue;
      const readLen = Math.min(st.size, 12288);
      const fd = fs.openSync(p, "r");
      const buf = Buffer.alloc(readLen);
      fs.readSync(fd, buf, 0, readLen, Math.max(0, st.size - readLen));
      fs.closeSync(fd);
      let txt = buf.toString("utf8").trim();
      if (txt.length > maxChars) txt = "…\n" + txt.slice(-maxChars);
      return txt;
    }
  } catch {}
  return "";
}

const SKIP_SCRATCH_DIRS = new Set(["node_modules", ".git", ".gradle", "build", "dist", ".cache", "__pycache__", "target"]);

function friendlyArtifactMeta(fileName, fullPath, relPath, readPreview = true) {
  const lower = fileName.toLowerCase();
  const ext = path.extname(lower);
  let kind = "doc";
  let title = fileName.replace(/\.[^.]+$/, "").replace(/[_-]+/g, " ");
  if (lower === "implementation_plan.md") {
    kind = "plan";
    title = "Implementation Plan";
  } else if (lower === "walkthrough.md") {
    kind = "walkthrough";
    title = "Walkthrough";
  } else if (lower === "task.md") {
    kind = "task";
    title = "Task Checklist";
  } else if (IMAGE_EXTS.has(ext) || ext === ".svg") {
    kind = "image";
    title = fileName;
  } else if (VIDEO_EXTS.has(ext)) {
    kind = "video";
    title = fileName;
  } else if (AUDIO_EXTS.has(ext)) {
    kind = "audio";
    title = fileName;
  } else if (ext === ".pdf") {
    kind = "pdf";
    title = fileName;
  } else if (ext === ".html" || ext === ".htm") {
    kind = "html";
  } else if (ext === ".json") {
    kind = "json";
  }

  let summary = "";
  if (readPreview && (kind === "doc" || kind === "plan" || kind === "walkthrough" || kind === "task")) {
    try {
      const fd = fs.openSync(fullPath, "r");
      const buf = Buffer.alloc(1400);
      const bytesRead = fs.readSync(fd, buf, 0, 1400, 0);
      fs.closeSync(fd);
      const lines = buf.toString("utf8", 0, bytesRead).split(/\r?\n/);
      for (const rawLine of lines) {
        const l = rawLine.trim();
        if (!l || l === "---") continue;
        if (l.startsWith("# ")) {
          if (kind === "doc") title = l.slice(2).trim().slice(0, 64);
          continue;
        }
        if (l.startsWith("#") || l.startsWith("![")) continue;
        const clean = l.replace(/[`*_>\[\]]/g, "").trim();
        if (clean.length >= 10) {
          summary = clean.slice(0, 140);
          break;
        }
      }
    } catch {}
  } else if (relPath && relPath !== fileName) {
    summary = relPath;
  }

  return { title, kind, summary };
}

function classifyToolCall(convId, name, rawArgs, resRow, convStopped) {
  const args = {};
  if (rawArgs && typeof rawArgs === "object") {
    for (const [k, v] of Object.entries(rawArgs)) args[k] = unquoteArg(v);
  }
  let argsText = "";
  try { argsText = JSON.stringify(args, null, 2); } catch { argsText = String(rawArgs || ""); }
  if (argsText.length > 1200) argsText = argsText.slice(0, 1200) + "\n…(truncated)";

  let outText = resRow && resRow.content ? String(resRow.content) : "";
  if (outText.length > 1800) outText = outText.slice(0, 1800) + "\n…(truncated)";

  let status = resRow ? String(resRow.status || "DONE") : (convStopped ? "STOPPED" : "RUNNING");
  const isDaemon = Boolean(args.IsDaemon === true || String(args.IsDaemon).toLowerCase() === "true");
  if (status === "RUNNING" && isDaemon && convStopped) status = "DAEMON";
  else if (status === "RUNNING" && convStopped) status = "STOPPED";

  const pathStr = args.Path ? String(args.Path) : (args.AbsolutePath ? String(args.AbsolutePath) : "");
  const baseName = pathStr ? path.basename(pathStr) : "";

  let kind = "tool";
  let label = name;
  let summary = name;
  let isReadOnly = false;
  let addedLines = 0;
  let removedLines = 0;
  let diffSnippet = "";
  let questions = [];
  let subagentConvId = "";
  const media = [];

  if (resRow && Array.isArray(resRow.media)) {
    for (const m of resRow.media) {
      if (!m || !m.uri) continue;
      const localPath = fileUriToLocalPath(m.uri);
      if (localPath && fs.existsSync(localPath)) {
        media.push(makeMediaEntry(convId, localPath, m.mime_type || "", baseName));
      }
    }
  }

  if (name === "read_file" || name === "view_file" || name === "view_file_outline" || name === "view_code_item") {
    kind = "read";
    label = "Read";
    isReadOnly = true;
    summary = baseName || pathStr || name;
  } else if (name === "grep_search" || name === "find_by_name" || name === "list_dir") {
    kind = "search";
    label = "Searched";
    isReadOnly = true;
    summary = String(args.Query || args.Pattern || args.DirectoryPath || args.SearchDirectory || baseName || name).slice(0, 80);
  } else if (name === "search_web") {
    kind = "search";
    label = "Searched web";
    isReadOnly = true;
    summary = String(args.query || "Web search").slice(0, 90);
  } else if (name === "edit_file" || name === "replace_file_content" || name === "multi_replace_file_content") {
    kind = "edit";
    label = "Edited";
    summary = baseName || pathStr || name;
    const tgt = args.Target || args.TargetContent || "";
    const rep = args.Replacement || args.ReplacementContent || "";
    removedLines = countLines(tgt);
    addedLines = countLines(rep);
    diffSnippet = buildEditDiffSnippet(tgt, rep, { maxOldLines: 28, maxNewLines: 28, spaced: true }).snippet;
  } else if (name === "write_file" || name === "write_to_file") {
    const isBrainArtifact = pathStr.toLowerCase().includes("\\brain\\") || pathStr.toLowerCase().includes("/brain/");
    kind = isBrainArtifact ? "artifact" : "write";
    label = isBrainArtifact ? "Created artifact" : "Wrote";
    summary = baseName || pathStr || name;
    const content = args.Content || args.CodeContent || "";
    addedLines = countLines(content);
    diffSnippet = buildWriteDiffSnippet(content);
  } else if (name === "run_command" || name === "command_status") {
    kind = "command";
    if (isDaemon) label = status === "DONE" ? "Started daemon" : "Daemon running";
    else label = status === "RUNNING" ? "Running command" : (status === "STOPPED" ? "Stopped command" : "Ran");
    summary = String(args.toolSummary || args.CommandLine || name).slice(0, 96);
  } else if (name === "invoke_subagent" || name === "send_message" || name === "define_subagent") {
    const tn = String(args.TypeName || "").toLowerCase();
    const roleStr = String(args.Role || args.TypeName || args.Name || args.Recipient || name);
    const done = status === "DONE";
    if (name === "invoke_subagent" && (tn === "browser" || roleStr.toLowerCase().includes("browser"))) {
      kind = "browser";
      label = done ? "Used browser" : (status === "STOPPED" ? "Browser stopped" : "Using browser");
    } else if (name === "invoke_subagent" && tn === "research") {
      kind = "search";
      label = done ? "Researched" : "Researching";
    } else if (name === "invoke_subagent" && tn === "image-generator") {
      kind = "image";
      label = done ? "Generated image" : "Generating image";
    } else {
      kind = "subagent";
      label = name === "invoke_subagent"
        ? (done ? "Subagent" : "Running subagent")
        : (name === "send_message" ? "Message agent" : "Define agent");
    }
    summary = roleStr.slice(0, 88);
    const idMatch = outText.match(/conversationId["'\s:=]+([0-9a-f-]{16,})/i)
      || outText.match(/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})/i);
    if (idMatch && idMatch[1]) subagentConvId = idMatch[1];
  } else if (name === "ask_question") {
    kind = "question";
    label = "Asked";
    const rawQs = unquoteArg(args.questions);
    const qs = Array.isArray(rawQs) ? rawQs : [];
    questions = qs.map((q) => {
      const optsRaw = unquoteArg(q && q.options);
      const opts = Array.isArray(optsRaw)
        ? optsRaw.map((o) => (typeof o === "string" ? o : String((o && (o.label || o.text || o.value)) || ""))).filter(Boolean)
        : [];
      return {
        question: String((q && q.question) || ""),
        isMultiSelect: Boolean(unquoteArg(q && (q.is_multi_select ?? q.isMultiSelect))),
        options: opts,
      };
    }).filter((q) => q.question);
    summary = questions.length ? questions[0].question.slice(0, 88) : "Clarifying question";
    if (!resRow || resRow.status !== "DONE") status = convStopped ? "STOPPED" : "WAITING";
  } else if (name === "run_workflow") {
    kind = "workflow";
    label = status === "DONE" ? "Workflow" : "Running workflow";
    summary = String(args.Description || "Dynamic Workflow").slice(0, 88);
  } else if (name === "schedule") {
    kind = "command";
    label = args.CronExpression ? "Scheduled job" : "Set timer";
    summary = String(args.Prompt || (args.DurationSeconds ? `${args.DurationSeconds}s timer` : "Schedule")).slice(0, 88);
  } else if (name === "manage_task" || name === "manage_subagents" || name === "swarm") {
    kind = "subagent";
    label = name === "manage_task" ? "Task action" : (name === "swarm" ? "Swarm" : "Manage agents");
    summary = String(args.Action || args.action || args.TaskId || args.title || name).slice(0, 88);
  } else {
    label = humanizeToolName(name);
    summary = String(args.toolSummary || args.Description || args.Prompt || args.query || baseName || label).slice(0, 90);
  }

  return {
    name, kind, label, summary,
    filePath: pathStr,
    fileName: baseName,
    isReadOnly, isDaemon,
    addedLines, removedLines, diffSnippet,
    args: argsText, output: outText, status,
    subagentConvId, questions, media,
  };
}

function recordFileChange(map, tool) {
  if (!tool.filePath || (tool.kind !== "edit" && tool.kind !== "write")) return;
  const prev = map.get(tool.filePath) || {
    path: tool.filePath,
    name: tool.fileName || path.basename(tool.filePath),
    added: 0,
    removed: 0,
    diffs: [],
  };
  prev.added += tool.addedLines || 0;
  prev.removed += tool.removedLines || 0;
  if (tool.diffSnippet) prev.diffs.push(tool.diffSnippet);
  map.set(tool.filePath, prev);
}

function finalizeFileChanges(map) {
  const out = [];
  for (const v of map.values()) {
    let diff = v.diffs.join("\n---\n");
    if (diff.length > 5000) diff = diff.slice(0, 5000) + "\n…(truncated)";
    out.push({ path: v.path, name: v.name, added: v.added, removed: v.removed, diff });
  }
  return out;
}

export function inferWorkspaceRoots(convId, referencedPaths) {
  const roots = new Set();
  const sep = path.sep;
  for (const p of referencedPaths || []) {
    const norm = path.normalize(p);
    for (const marker of [`${sep}scratch${sep}`, `${sep}projects${sep}`]) {
      const idx = norm.toLowerCase().indexOf(marker.toLowerCase());
      if (idx < 0) continue;
      const firstSeg = norm.slice(idx + marker.length).split(sep)[0];
      if (!firstSeg) continue;
      const candidate = norm.slice(0, idx + marker.length) + firstSeg;
      try {
        if (fs.existsSync(candidate) && fs.statSync(candidate).isDirectory()) roots.add(candidate);
      } catch {}
    }
  }
  return Array.from(roots);
}

/**
 * Factory binding Desktop Gemini transcript parsing, artifact discovery, and caches.
 */
export function createDesktopTranscriptTools({
  brainRoot,
  artifactCache = new Map(),
  quickCache = new Map(),
  transcriptCache = new Map(),
  logParseCache = new Map(),
}) {
  function listArtifactFiles(convId) {
    const convDir = path.join(brainRoot, convId);
    const scratchDir = path.join(convDir, "scratch");
    const sig = `${safeStatSig(convDir)}|${safeStatSig(scratchDir)}`;
    const cached = artifactCache.get(convId);
    if (cached && cached.sig === sig) return cached.out;
    if (!fs.existsSync(convDir)) return [];
    const out = [];
    const seen = new Set();
    let scratchCount = 0;
    let scratchDocPreviews = 0;
    const MAX_SCRATCH_FILES = 100;

    const pushFile = (fullPath, relName, location, mtimeHint = 0, sizeHint = 0) => {
      const base = path.basename(fullPath);
      if (BLOCKED_BASENAMES.has(base.toLowerCase())) return;
      const ext = path.extname(base).toLowerCase();
      if (!IMAGE_EXTS.has(ext) && !VIDEO_EXTS.has(ext) && !AUDIO_EXTS.has(ext) && !PREVIEWABLE_DOC_EXTS.has(ext) && !TEXT_EXTS.has(ext)) {
        return;
      }
      if (location === "scratch" && scratchCount >= MAX_SCRATCH_FILES) return;
      const norm = path.normalize(fullPath);
      if (seen.has(norm)) return;
      seen.add(norm);
      try {
        let sizeBytes = sizeHint;
        let updatedMs = mtimeHint;
        if (!updatedMs) {
          const st = fs.statSync(norm);
          if (!st.isFile()) return;
          sizeBytes = st.size;
          updatedMs = Math.round(st.mtimeMs);
        }
        const isDocKind = ext === ".md" || ext === ".txt" || ext === ".pdf";
        const readPreview = location === "artifact" || (isDocKind && scratchDocPreviews < 20);
        const meta = friendlyArtifactMeta(base, norm, relName, readPreview);
        if (location === "scratch") {
          scratchCount++;
          if (readPreview && isDocKind) scratchDocPreviews++;
        }
        const urlPath = `/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(norm)}&raw=1`;
        const thumbUrlPath = meta.kind === "video"
          ? `/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(norm)}&thumb=1`
          : (meta.kind === "image" ? urlPath : "");
        out.push({
          name: relName, fileName: base, path: norm, title: meta.title, kind: meta.kind, location,
          mimeType: MIME_BY_EXT[ext] || (IMAGE_EXTS.has(ext) ? "image/png" : "text/plain"),
          summary: meta.summary, sizeBytes, updatedMs, urlPath, thumbUrlPath,
        });
      } catch {}
    };

    try {
      for (const e of fs.readdirSync(convDir, { withFileTypes: true })) {
        if (e.isFile()) pushFile(path.join(convDir, e.name), e.name, "artifact");
      }
      if (fs.existsSync(scratchDir)) {
        const walkScratch = (dir, prefix, depth) => {
          if (depth > 2 || scratchCount >= MAX_SCRATCH_FILES) return;
          for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
            if (scratchCount >= MAX_SCRATCH_FILES) return;
            if (e.isDirectory()) {
              if (!SKIP_SCRATCH_DIRS.has(e.name.toLowerCase())) {
                walkScratch(path.join(dir, e.name), prefix ? `${prefix}/${e.name}` : e.name, depth + 1);
              }
            } else if (e.isFile()) {
              pushFile(path.join(dir, e.name), prefix ? `${prefix}/${e.name}` : e.name, "scratch");
            }
          }
        };
        walkScratch(scratchDir, "scratch", 0);
      }
    } catch {}

    out.sort((a, b) => {
      const rank = (k) => (k === "plan" ? 0 : k === "walkthrough" ? 1 : k === "task" ? 2 : k === "doc" ? 3 : 4);
      return (rank(a.kind) - rank(b.kind)) || (b.updatedMs - a.updatedMs);
    });
    lruSet(artifactCache, convId, { sig, out }, 120);
    return out;
  }

  function collectMarkdownMediaAndLinks(convId, text, mediaMap, linksMap, statMemo = null) {
    if (!text) return;
    const resolveExistingFile = (rawTargetPath) => {
      const candidates = [rawTargetPath, path.join(brainRoot, convId, rawTargetPath)];
      for (const c of candidates) {
        if (!c) continue;
        if (statMemo && statMemo.has(c)) {
          if (statMemo.get(c)?.isFile) return c;
          continue;
        }
        try {
          const st = fs.existsSync(c) ? fs.statSync(c) : null;
          const isFile = Boolean(st && st.isFile());
          if (statMemo) statMemo.set(c, { isFile, sizeBytes: isFile ? st.size : 0 });
          if (isFile) return c;
        } catch {
          if (statMemo) statMemo.set(c, { isFile: false, sizeBytes: 0 });
        }
      }
      return "";
    };
    const imgRx = /!\[([^\]]*)\]\(([^)]+)\)/g;
    let m;
    while ((m = imgRx.exec(text)) !== null) {
      const localPath = fileUriToLocalPath((m[2] || "").trim());
      const existing = resolveExistingFile(localPath);
      if (existing) {
        const entry = makeMediaEntry(convId, existing, "", (m[1] || "").trim(), statMemo);
        if (!mediaMap.has(entry.path)) mediaMap.set(entry.path, entry);
      }
    }
    const localMediaLinkRx = /(?<!!)\[([^\]]*)\]\(([^)]+)\)/g;
    while ((m = localMediaLinkRx.exec(text)) !== null) {
      const rawTarget = (m[2] || "").trim();
      if (/^https?:\/\//i.test(rawTarget) || rawTarget.startsWith("#")) continue;
      const extHint = path.extname(rawTarget.split(/[?#]/)[0]).toLowerCase();
      if (!IMAGE_EXTS.has(extHint) && !VIDEO_EXTS.has(extHint) && !AUDIO_EXTS.has(extHint)) continue;
      const localPath = fileUriToLocalPath(rawTarget);
      const existing = resolveExistingFile(localPath);
      if (existing) {
        const entry = makeMediaEntry(convId, existing, "", (m[1] || "").trim(), statMemo);
        if (!mediaMap.has(entry.path)) mediaMap.set(entry.path, entry);
      }
    }
    const linkRx = /(?<!!)\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/g;
    while ((m = linkRx.exec(text)) !== null) {
      const url = m[2].trim();
      if (!linksMap.has(url)) linksMap.set(url, { title: m[1].trim(), url });
    }
    const bareRx = /(?<![(\["'])(https?:\/\/[^\s<>)\]"']+)/g;
    while ((m = bareRx.exec(text)) !== null) {
      const url = m[1].replace(/[.,;:!?]+$/, "");
      if (!linksMap.has(url)) linksMap.set(url, { title: url, url });
    }
  }

  function parseTranscriptQuick(convId, runState = "RUN_STATE_IDLE") {
    const convDir = path.join(brainRoot, convId);
    const logPath = path.join(convDir, ".system_generated", "logs", "transcript.jsonl");
    const scratchDir = path.join(convDir, "scratch");
    const artifacts = listArtifactFiles(convId);
    const taskSig = getLatestTasksSignature(convDir);
    const logSig = safeStatSig(logPath) + (taskSig ? `|${taskSig}` : "");
    const cacheSig = `${runState}|${logSig}|${safeStatSig(convDir)}|${safeStatSig(scratchDir)}`;
    const cached = quickCache.get(convId);
    if (cached && cached.sig === cacheSig) return cached.result;

    const result = {
      currentFocus: "", lastTool: "", stepCount: 0, activeSteps: [],
      artifactCount: artifacts.length,
      mediaCount: artifacts.filter((a) => a.kind === "image" || a.kind === "video" || a.kind === "audio").length,
      lastReplySnippet: "", totalTokens: 0, contextUsedTokens: 0, contextLimitTokens: 524288, contextPct: 0,
      activeModel: "", derivedState: runState === "RUN_STATE_RUNNING" ? "running" : "idle",
      statusLabel: runState === "RUN_STATE_RUNNING" ? "Working" : "Idle", statusDetail: "", logMtimeMs: 0,
    };
    if (!fs.existsSync(logPath)) {
      lruSet(quickCache, convId, { sig: cacheSig, ts: Date.now(), result }, 120);
      return result;
    }

    try {
      const { mtimeMs, lines, truncatedHead } = readTailLinesSync(logPath, 256 * 1024);
      result.logMtimeMs = mtimeMs;
      let maxStepIndex = -1, lastStartMs = 0, lastEndMs = 0;
      let lastWasUserOnly = false, pendingToolActivity = false;
      let lastHadQuestion = false, lastQuestionAnswered = false, lastHadPlan = false;
      let hasCompletedTurn = false, hasErrorOrCancel = false, stopReason = "", questionSummary = "";
      let lastToolDetail = "", lastPlannerIdx = -1, lastPlannerRow = null;
      const parsedRows = [];

      for (let i = 0; i < lines.length; i++) {
        let row;
        try { row = JSON.parse(lines[i]); } catch { continue; }
        parsedRows.push(row);
        if (typeof row.step_index === "number" && row.step_index > maxStepIndex) maxStepIndex = row.step_index;
        const tsMs = row.created_at ? Date.parse(row.created_at) : 0;

        if (row.type === "USER_INPUT") {
          lastWasUserOnly = true;
          pendingToolActivity = lastHadQuestion = lastQuestionAnswered = lastHadPlan = hasErrorOrCancel = false;
          lastStartMs = tsMs;
          lastEndMs = tsMs;
        } else if (row.type === "SYSTEM_MESSAGE" && typeof row.content === "string") {
          if (extractSystemMessageAsUser(row.content)) {
            lastWasUserOnly = true;
            pendingToolActivity = lastHadQuestion = lastQuestionAnswered = lastHadPlan = false;
          } else if (/\b(turn|run|execution|request)\s+(was\s+)?(interrupted|cancelled|canceled|aborted|stopped)\b/i.test(row.content) && !row.content.includes("finished with result:")) {
            hasErrorOrCancel = true;
            stopReason = "Stopped / interrupted";
          }
        } else if (row.type === "GENERIC" && lastHadQuestion && row.status === "DONE") {
          lastQuestionAnswered = true;
        } else if (row.type === "PLANNER_RESPONSE") {
          lastWasUserOnly = false;
          lastPlannerIdx = i;
          lastPlannerRow = row;
          lastQuestionAnswered = false;
          if (!lastStartMs && tsMs) lastStartMs = tsMs;
          if (tsMs) lastEndMs = tsMs;
          const inTok = Number(row.input_tokens || 0), outTok = Number(row.output_tokens || 0), cacheTok = Number(row.cache_read_tokens || 0);
          if (inTok + outTok + cacheTok > 0) {
            result.contextUsedTokens = inTok + outTok + cacheTok;
            result.totalTokens += inTok + outTok;
          }
          if (row.model) {
            if (!/-tiered-/i.test(String(row.model))) {
              result.activeModel = row.model;
              result.contextLimitTokens = inferContextLimit(row.model);
            } else if (!result.activeModel) {
              result.activeModel = "orchestrator";
              result.contextLimitTokens = inferContextLimit("orchestrator");
            }
          }
          let hasRealTool = false;
          let hasQuestionTool = false;
          if (Array.isArray(row.tool_calls)) {
            for (const tc of row.tool_calls) {
              if (!tc || !tc.name) continue;
              if (tc.name === "update_focus") {
                if (tc.args?.focus) result.currentFocus = String(unquoteArg(tc.args.focus));
                continue;
              }
              if (tc.name === "update_steps") {
                const parsed = tc.args?.steps ? unquoteArg(tc.args.steps) : null;
                if (Array.isArray(parsed)) {
                  result.activeSteps = parsed.map((s) => ({ title: String(s.title || ""), status: String(s.status || "pending") }));
                }
                continue;
              }
              hasRealTool = true;
              result.lastTool = tc.name;
              lastToolDetail = formatToolPresentGerund(tc.name, tc.args);
              if (tc.name === "ask_question") {
                lastHadQuestion = true;
                lastQuestionAnswered = false;
                hasQuestionTool = true;
                const parsedQs = tc.args ? unquoteArg(tc.args.questions) : null;
                if (Array.isArray(parsedQs) && parsedQs[0]?.question) questionSummary = String(parsedQs[0].question).slice(0, 88);
              }
              if (tc.name === "write_file" || tc.name === "write_to_file" || tc.name === "edit_file" || tc.name === "replace_file_content" || tc.name === "multi_replace_file_content") {
                const targetPathLow = String(tc.args?.Path || tc.args?.AbsolutePath || tc.args?.TargetFile || "").toLowerCase();
                const isBrainDoc = targetPathLow.includes("\\brain\\") || targetPathLow.includes("/brain/");
                if (targetPathLow.includes("implementation_plan.md")) lastHadPlan = true;
                else if (targetPathLow.includes("walkthrough.md") || (targetPathLow && !isBrainDoc)) lastHadPlan = false;
              }
            }
          }
          const hasThinking = Boolean(row.thinking && String(row.thinking).trim());
          const hasContent = Boolean(row.content && String(row.content).trim());
          const contentTruncated = Array.isArray(row.truncated_fields) && row.truncated_fields.includes("content");
          if (hasContent || contentTruncated) {
            pendingToolActivity = hasErrorOrCancel = false;
            stopReason = "";
            hasCompletedTurn = !hasQuestionTool;
            if (hasContent) result.lastReplySnippet = cleanMarkdownSnippet(row.content, 180);
          } else if (hasRealTool || hasThinking) {
            pendingToolActivity = true;
            if (hasQuestionTool) hasCompletedTurn = false;
          }
        }
      }

      result.stepCount = maxStepIndex >= 0 ? (maxStepIndex + 1) : lines.length;
      if (lastPlannerRow && Array.isArray(lastPlannerRow.truncated_fields)) {
        const needTools = lastPlannerRow.truncated_fields.includes("tool_calls");
        const needContent = lastPlannerRow.truncated_fields.includes("content");
        const fullLookupKey = lastPlannerRow.step_index ?? (truncatedHead ? null : lastPlannerIdx);
        if ((needTools || needContent) && fullLookupKey !== null) {
          const full = readFullLinesMap(convDir, new Set([fullLookupKey])).get(fullLookupKey);
          if (full && needTools && Array.isArray(full.tool_calls)) {
            for (const tc of full.tool_calls) {
              if (tc?.name === "ask_question") {
                lastHadQuestion = true;
                const parsedQs = tc.args ? unquoteArg(tc.args.questions) : null;
                if (Array.isArray(parsedQs) && parsedQs[0]?.question) questionSummary = String(parsedQs[0].question).slice(0, 88);
              }
            }
          }
          if (full && needContent && full.content && String(full.content).trim()) {
            pendingToolActivity = false;
            hasCompletedTurn = true;
            result.lastReplySnippet = cleanMarkdownSnippet(full.content, 180);
          }
        }
      }

      if (result.contextLimitTokens > 0 && result.contextUsedTokens > 0) {
        result.contextPct = Math.min(100, Math.round((result.contextUsedTokens / result.contextLimitTokens) * 1000) / 10);
      }
      const bg = detectRunningDesktopBackgroundTasks(parsedRows, { convDir, formatToolPresentGerund });
      const hasBgRunning = bg.runningTasks.length > 0;
      if (bg.latestTaskMtimeMs > (result.logMtimeMs || 0)) result.logMtimeMs = bg.latestTaskMtimeMs;
      const effectiveRunState = (hasBgRunning && runState === "RUN_STATE_IDLE") ? "RUN_STATE_RUNNING" : runState;
      const activeBgFocus = hasBgRunning ? bg.runningTasks[bg.runningTasks.length - 1].focus : "";
      if (hasBgRunning && (!result.currentFocus || runState === "RUN_STATE_IDLE")) {
        result.currentFocus = activeBgFocus;
      }

      const questionPendingNow = lastHadQuestion && !lastQuestionAnswered && !hasCompletedTurn;
      const stoppedMidTurn = effectiveRunState === "RUN_STATE_IDLE" && !questionPendingNow && !hasBgRunning && (pendingToolActivity || hasErrorOrCancel || lastWasUserOnly);
      if (stoppedMidTurn && !stopReason) {
        stopReason = lastWasUserOnly ? "Stopped before replying" : (result.lastTool ? `Stopped after ${result.lastTool}` : "Stopped mid-turn");
      }
      const lastDurationSec = (lastStartMs && lastEndMs >= lastStartMs) ? Math.max(1, Math.round((lastEndMs - lastStartMs) / 1000)) : 0;

      const status = deriveStatusMetadata(effectiveRunState, {
        currentFocus: (runState === "RUN_STATE_IDLE" && activeBgFocus) ? activeBgFocus : result.currentFocus,
        lastTool: result.lastTool, lastToolDetail,
        stoppedMidTurn, stopReason, hasPendingQuestion: questionPendingNow, questionSummary,
        hasPendingPlan: lastHadPlan && effectiveRunState === "RUN_STATE_IDLE",
        hasCompletedTurn, lastDurationSec,
      });
      result.isPendingTurnActivity = Boolean(hasBgRunning || (!questionPendingNow && (pendingToolActivity || lastWasUserOnly) && !hasErrorOrCancel && !hasCompletedTurn));
      Object.assign(result, status);
    } catch {}
    lruSet(quickCache, convId, { sig: cacheSig, ts: Date.now(), result }, 120);
    return result;
  }

  function parseTranscriptFull(convId, afterStep = -1, runState = "RUN_STATE_IDLE", options = {}) {
    const isRunning = runState === "RUN_STATE_RUNNING";
    const recentFullOnly = Boolean(options?.recentFullOnly);
    const recentRowWindow = Number(options?.recentRowWindow) || 180;
    const cacheMode = recentFullOnly ? "recent" : "all";
    const convDir = path.join(brainRoot, convId);
    const logPath = path.join(convDir, ".system_generated", "logs", "transcript.jsonl");
    const fullPath = path.join(convDir, ".system_generated", "logs", "transcript_full.jsonl");
    const scratchDir = path.join(convDir, "scratch");
    const liveTaskSig = getLatestTasksSignature(convDir);
    const cacheSig = `${cacheMode}|${runState}|${safeStatSig(logPath)}|${safeStatSig(fullPath)}|${safeStatSig(convDir)}|${safeStatSig(scratchDir)}|${liveTaskSig}`;
    if (afterStep === -1) {
      const cached = transcriptCache.get(convId);
      if (cached && cached.sig === cacheSig) return { ...cached.payload };
    }

    const artifacts = listArtifactFiles(convId);
    const artifactByName = new Map(artifacts.map((a) => [a.fileName.toLowerCase(), a]));
    const mediaMap = new Map(), linksMap = new Map(), referencedPaths = new Set();
    const backgroundTasks = [], subagentRefsMap = new Map();

    for (const a of artifacts) {
      referencedPaths.add(path.normalize(a.path));
      if (a.kind === "image" || a.kind === "video" || a.kind === "audio") {
        mediaMap.set(path.normalize(a.path), makeMediaEntry(convId, a.path, a.mimeType, a.title));
      }
    }

    let latestFocus = "";
    let activeSteps = [];
    if (!fs.existsSync(logPath)) {
      return {
        items: [], latestFocus, activeSteps, artifacts, media: Array.from(mediaMap.values()), links: [],
        filesChanged: [], backgroundTasks: [], subagents: [], referencedPaths: Array.from(referencedPaths),
        context: {
          activeModel: "", contextUsedTokens: 0, contextLimitTokens: 524288, contextPct: 0,
          inputTokens: 0, cacheReadTokens: 0, outputTokens: 0,
          cumulativeInputTokens: 0, cumulativeOutputTokens: 0, cumulativeCacheTokens: 0,
          userPromptTokens: 0, toolPayloadTokens: 0, turnCount: 0, totalDurationSec: 0,
        },
        ...deriveStatusMetadata(runState, {}),
        totalSteps: 0,
      };
    }

    const { rows, fullMap, taskDoneMap } = readDesktopLogIncremental({
      convId, convDir, logPath, cacheMap: logParseCache,
      afterStep: Number.isFinite(afterStep) ? afterStep : -1,
      recentFullOnly, recentRowWindow, readFullLines: readFullLinesMap,
    });
    const statMemo = new Map();
    const items = [];
    const allChangesMap = new Map();

    let richStartIdx = 0;
    if (recentFullOnly && afterStep === -1 && rows.length > recentRowWindow) {
      let seenTurns = 0;
      const minWindowStart = Math.max(0, rows.length - recentRowWindow);
      for (let k = rows.length - 1; k >= 0; k--) {
        const rk = rows[k];
        if (!rk) continue;
        if (rk.type === "USER_INPUT" || (rk.type === "PLANNER_RESPONSE" && (rk.content || (Array.isArray(rk.truncated_fields) && rk.truncated_fields.includes("content"))))) {
          seenTurns++;
        }
        if (k <= minWindowStart && seenTurns >= 28 && (rk.type === "USER_INPUT" || (k > 0 && rows[k - 1]?.type === "PLANNER_RESPONSE" && rows[k - 1]?.content))) {
          richStartIdx = k;
          break;
        }
      }
    }

    let cumulativeInputTokens = 0, cumulativeOutputTokens = 0, cumulativeCacheTokens = 0;
    let latestInputTokens = 0, latestCacheTokens = 0, latestOutputTokens = 0;
    let activeModel = "", userPromptChars = 0, toolPayloadChars = 0;
    let turnCount = 0, totalDurationSec = 0, lastDurationSec = 0;
    let lastWasUserOnly = false, lastHadQuestion = false, lastHadPlan = false;
    let hasCompletedTurn = false, hasErrorOrCancel = false, stopReason = "", lastToolDetail = "";
    let lastTurnCancelIdx = -1;
    for (let j = Math.max(0, richStartIdx - 20); j < rows.length; j++) {
      const rj = rows[j];
      if (rj?.type === "SYSTEM_MESSAGE" && typeof rj.content === "string"
        && /\b(turn|run|execution|request)\s+(was\s+)?(interrupted|cancelled|canceled|aborted|stopped)\b/i.test(rj.content)
        && !rj.content.includes("finished with result:")) {
        lastTurnCancelIdx = j;
      }
    }

    let pending = null;
    const resetPending = () => {
      pending = {
        startMs: 0, endMs: 0, thoughts: [], steps: [], exploredCount: 0,
        turnChanges: new Map(), turnArtifacts: new Map(), turnMedia: new Map(),
        model: "", timestamp: "", stepIndex: 0,
      };
    };
    resetPending();

    const flushPendingAsAssistant = (text, model, timestamp, stepIndex, liveFlag, stoppedFlag) => {
      const hasActivity = pending.thoughts.length > 0 || pending.steps.length > 0;
      const filesChanged = finalizeFileChanges(pending.turnChanges);
      const turnArtifacts = Array.from(pending.turnArtifacts.values());
      const turnMedia = Array.from(pending.turnMedia.values());
      const durationSec = (pending.startMs > 0 && pending.endMs >= pending.startMs)
        ? Math.max(1, Math.round((pending.endMs - pending.startMs) / 1000))
        : 0;
      totalDurationSec += durationSec;
      lastDurationSec = durationSec;
      if (!text && !hasActivity && !filesChanged.length && !turnArtifacts.length && !turnMedia.length && !stoppedFlag) {
        resetPending();
        return;
      }
      if (text) collectMarkdownMediaAndLinks(convId, text, mediaMap, linksMap, statMemo);
      if (stepIndex > afterStep) {
        items.push({
          stepIndex, kind: "assistant", timestamp, model, text: text || "",
          isLive: Boolean(liveFlag), wasStopped: Boolean(stoppedFlag),
          activity: hasActivity ? { durationSec, thoughts: pending.thoughts, steps: pending.steps, exploredCount: pending.exploredCount } : null,
          filesChanged, artifacts: turnArtifacts, media: turnMedia,
        });
      }
      resetPending();
    };

    const pushUserItem = (stepIdx, timestamp, text) => {
      turnCount++;
      userPromptChars += text.length;
      lastWasUserOnly = true;
      lastHadQuestion = lastHadPlan = hasErrorOrCancel = false;
      if (stepIdx > afterStep) {
        items.push({
          stepIndex: stepIdx, kind: "user", timestamp: timestamp || "", model: "", text,
          isLive: false, wasStopped: false, activity: null, filesChanged: [], artifacts: [], media: [],
        });
      }
    };

    let prePendingModel = "";
    let prePendingTs = "";
    let prePendingStep = 0;
    let preHasPending = false;
    const flushPreStub = (stoppedFlag = false) => {
      if (!preHasPending && !stoppedFlag) return;
      items.push({
        stepIndex: prePendingStep, kind: "assistant", timestamp: prePendingTs, model: prePendingModel, text: "",
        isLive: false, wasStopped: Boolean(stoppedFlag), activity: null, filesChanged: [], artifacts: [], media: [],
      });
      preHasPending = false;
    };

    for (let i = 0; i < richStartIdx; i++) {
      const row = rows[i];
      const stepIdx = typeof row.step_index === "number" ? row.step_index : i;
      if (row.type === "USER_INPUT") {
        flushPreStub(true);
        const text = extractUserRequest(row.content || "");
        if (text) pushUserItem(stepIdx, row.created_at, "");
      } else if (row.type === "SYSTEM_MESSAGE" && typeof row.content === "string") {
        const um = extractSystemMessageAsUser(row.content);
        if (um) {
          flushPreStub(true);
          pushUserItem(stepIdx, row.created_at, "");
        } else if (/\b(turn|run|execution|request)\s+(was\s+)?(interrupted|cancelled|canceled|aborted|stopped)\b/i.test(row.content) && !row.content.includes("finished with result:")) {
          hasErrorOrCancel = true;
          stopReason = "Stopped / interrupted";
        }
      } else if (row.type === "PLANNER_RESPONSE") {
        lastWasUserOnly = false;
        if (row.model) {
          const isTieredTrace = /-tiered-/i.test(String(row.model));
          prePendingModel = isTieredTrace ? (activeModel || "orchestrator") : row.model;
          if (!isTieredTrace) activeModel = row.model;
          else if (!activeModel) activeModel = "orchestrator";
        }
        if (row.created_at) prePendingTs = row.created_at;
        prePendingStep = stepIdx;
        const inTok = Number(row.input_tokens || 0), outTok = Number(row.output_tokens || 0), cacheTok = Number(row.cache_read_tokens || 0);
        if (inTok + outTok + cacheTok > 0) {
          latestInputTokens = inTok;
          latestCacheTokens = cacheTok;
          latestOutputTokens = outTok;
          cumulativeInputTokens += inTok;
          cumulativeOutputTokens += outTok;
          cumulativeCacheTokens += cacheTok;
        }
        const toolCalls = Array.isArray(row.tool_calls) ? row.tool_calls : [];
        for (let k = 0; k < toolCalls.length; k++) {
          const tc = toolCalls[k];
          if (!tc || !tc.name) continue;
          if (tc.name === "update_focus") {
            if (tc.args?.focus) latestFocus = String(unquoteArg(tc.args.focus));
            continue;
          }
          if (tc.name === "update_steps") {
            const parsed = tc.args?.steps ? unquoteArg(tc.args.steps) : null;
            if (Array.isArray(parsed)) {
              activeSteps = parsed.map((s) => ({ title: String(s.title || ""), status: String(s.status || "pending") }));
            }
            continue;
          }
          preHasPending = true;
          const rawP = tc.args?.Path || tc.args?.AbsolutePath || tc.args?.TargetFile;
          if (typeof rawP === "string" && rawP) {
            const p = String(unquoteArg(rawP));
            if (p) {
              referencedPaths.add(path.normalize(p));
              const low = p.toLowerCase();
              const isEdit = tc.name === "edit_file" || tc.name === "replace_file_content" || tc.name === "multi_replace_file_content" || tc.name === "write_file" || tc.name === "write_to_file";
              if (low.includes("implementation_plan.md")) lastHadPlan = true;
              else if (low.includes("walkthrough.md") || isEdit) lastHadPlan = false;
              if (isEdit && !low.includes("\\brain\\") && !low.includes("/brain/")) {
                if (!allChangesMap.has(p)) {
                  allChangesMap.set(p, { path: p, name: path.basename(p), added: 0, removed: 0, diffs: [] });
                }
              }
            }
          }
        }
        const hasBody = Boolean((row.content && String(row.content).trim()) || (Array.isArray(row.truncated_fields) && row.truncated_fields.includes("content")));
        if (row.thinking && String(row.thinking).trim()) preHasPending = true;
        if (hasBody) {
          hasCompletedTurn = true;
          hasErrorOrCancel = false;
          stopReason = "";
          preHasPending = true;
          flushPreStub(false);
        }
      }
    }
    if (richStartIdx > 0 && preHasPending) {
      flushPreStub(false);
    }

    for (let i = richStartIdx; i < rows.length; i++) {
      const row = rows[i];
      const stepIdx = typeof row.step_index === "number" ? row.step_index : i;
      const fullRow = fullMap.get(stepIdx);
      const merged = fullRow ? { ...row, ...fullRow } : row;

      if (merged.type === "USER_INPUT") {
        if (pending.thoughts.length || pending.steps.length || pending.turnChanges.size) {
          flushPendingAsAssistant("", pending.model, pending.timestamp, pending.stepIndex, false, true);
        }
        const text = extractUserRequest(merged.content || "");
        if (text) pushUserItem(stepIdx, merged.created_at, text);
      } else if (merged.type === "SYSTEM_MESSAGE" && typeof merged.content === "string") {
        const um = extractSystemMessageAsUser(merged.content);
        if (um) {
          if (pending.thoughts.length || pending.steps.length || pending.turnChanges.size) {
            flushPendingAsAssistant("", pending.model, pending.timestamp, pending.stepIndex, false, true);
          }
          pushUserItem(stepIdx, merged.created_at, um);
        } else if (/\b(turn|run|execution|request)\s+(was\s+)?(interrupted|cancelled|canceled|aborted|stopped)\b/i.test(merged.content) && !merged.content.includes("finished with result:")) {
          hasErrorOrCancel = true;
          stopReason = "Stopped / interrupted";
        }
      } else if (merged.type === "PLANNER_RESPONSE") {
        lastWasUserOnly = false;
        const tsMs = merged.created_at ? Date.parse(merged.created_at) : 0;
        if (!pending.startMs && tsMs) pending.startMs = tsMs;
        if (tsMs) pending.endMs = tsMs;
        if (merged.model) {
          const isTieredTrace = /-tiered-/i.test(String(merged.model));
          pending.model = isTieredTrace ? (activeModel || "orchestrator") : merged.model;
          if (!isTieredTrace) activeModel = merged.model;
          else if (!activeModel) activeModel = "orchestrator";
        }
        if (merged.created_at) pending.timestamp = merged.created_at;
        pending.stepIndex = stepIdx;

        const inTok = Number(merged.input_tokens || 0), outTok = Number(merged.output_tokens || 0), cacheTok = Number(merged.cache_read_tokens || 0);
        if (inTok + outTok + cacheTok > 0) {
          latestInputTokens = inTok;
          latestCacheTokens = cacheTok;
          latestOutputTokens = outTok;
          cumulativeInputTokens += inTok;
          cumulativeOutputTokens += outTok;
          cumulativeCacheTokens += cacheTok;
        }
        const thinkingText = merged.thinking ? String(merged.thinking).trim() : "";
        if (thinkingText) pending.thoughts.push(thinkingText);

        const toolCalls = Array.isArray(merged.tool_calls) ? merged.tool_calls : [];
        const pairedResults = [];
        let lookahead = i + 1;
        for (let k = 0; k < toolCalls.length && lookahead < rows.length; k++) {
          while (lookahead < rows.length && rows[lookahead].type === "SYSTEM_MESSAGE") lookahead++;
          if (lookahead < rows.length && rows[lookahead].type === "GENERIC") {
            pairedResults.push(rows[lookahead]);
            if (rows[lookahead].created_at) {
              const rMs = Date.parse(rows[lookahead].created_at);
              if (rMs > pending.endMs) pending.endMs = rMs;
            }
            lookahead++;
          }
        }
        const contentText = merged.content ? String(merged.content).trim() : "";

        for (let k = 0; k < toolCalls.length; k++) {
          const tc = toolCalls[k];
          if (!tc || !tc.name) continue;
          if (tc.name === "update_focus") {
            if (tc.args?.focus) latestFocus = String(unquoteArg(tc.args.focus));
            continue;
          }
          if (tc.name === "update_steps") {
            const parsed = tc.args?.steps ? unquoteArg(tc.args.steps) : null;
            if (Array.isArray(parsed)) {
              activeSteps = parsed.map((s) => ({ title: String(s.title || ""), status: String(s.status || "pending") }));
            }
            continue;
          }
          let resRow = pairedResults[k];
          let taskId = "";
          if (resRow && typeof resRow.content === "string") {
            const tm = resRow.content.match(/task id:\s*([^\s\n]+)/i);
            if (tm && tm[1]) {
              taskId = tm[1].trim();
              if (resRow.status === "RUNNING" && taskDoneMap.has(taskId)) {
                resRow = { ...resRow, status: "DONE", content: taskDoneMap.get(taskId) };
              }
            }
          }
          const activeBgTask = Boolean(taskId && i > lastTurnCancelIdx && !taskDoneMap.has(taskId) && isTaskLogRecentlyActive(convDir, taskId));
          const isQuestionCall = tc.name === "ask_question";
          const turnClosed = !activeBgTask && (!isRunning || (!isQuestionCall && Boolean(contentText)) || i < rows.length - 4);
          lastToolDetail = formatToolPresentGerund(tc.name, tc.args);
          const toolItem = classifyToolCall(convId, tc.name, tc.args, resRow, turnClosed);
          if (taskId && (toolItem.status === "RUNNING" || toolItem.status === "DAEMON")) {
            const tail = readTaskLogTail(convDir, taskId, 2000);
            if (tail) toolItem.output = tail;
          }
          toolPayloadChars += (toolItem.args ? toolItem.args.length : 0) + (toolItem.output ? toolItem.output.length : 0);
          if (toolItem.filePath) referencedPaths.add(path.normalize(toolItem.filePath));
          for (const m of toolItem.media) {
            mediaMap.set(m.path, m);
            pending.turnMedia.set(m.path, m);
            referencedPaths.add(m.path);
          }
          if (toolItem.kind === "command" && (taskId || toolItem.isDaemon)) {
            backgroundTasks.push({
              taskId: taskId || `cmd-${stepIdx}-${k}`,
              summary: toolItem.summary, status: toolItem.status, isDaemon: toolItem.isDaemon,
              output: toolItem.output.slice(0, 1800),
            });
          }
          if (toolItem.subagentConvId) {
            subagentRefsMap.set(toolItem.subagentConvId, {
              id: toolItem.subagentConvId,
              role: (tc.args && (tc.args.Role || tc.args.TypeName)) ? String(unquoteArg(tc.args.Role || tc.args.TypeName)) : toolItem.summary,
              status: toolItem.status,
            });
          }
          if (toolItem.kind === "question") lastHadQuestion = true;
          if (toolItem.kind === "artifact" && toolItem.fileName?.toLowerCase() === "implementation_plan.md") {
            lastHadPlan = true;
          } else if (
            toolItem.kind === "edit" || toolItem.kind === "write"
            || (toolItem.kind === "artifact" && toolItem.fileName?.toLowerCase() === "walkthrough.md")
          ) {
            lastHadPlan = false;
          }
          pending.steps.push(toolItem);
          if (toolItem.isReadOnly) pending.exploredCount++;
          if (toolItem.kind === "edit" || toolItem.kind === "write") {
            recordFileChange(pending.turnChanges, toolItem);
            recordFileChange(allChangesMap, toolItem);
          }
          if (toolItem.kind === "artifact" && toolItem.fileName) {
            const matchedArt = artifactByName.get(toolItem.fileName.toLowerCase());
            if (matchedArt) pending.turnArtifacts.set(matchedArt.name, matchedArt);
          }
        }

        if (contentText) {
          hasCompletedTurn = true;
          hasErrorOrCancel = false;
          stopReason = "";
          flushPendingAsAssistant(contentText, merged.model || pending.model, merged.created_at || pending.timestamp, stepIdx, false, false);
        }
      }
    }

    let stoppedMidTurn = false;
    if (pending.thoughts.length || pending.steps.length || pending.turnChanges.size || pending.turnArtifacts.size || pending.turnMedia.size) {
      stoppedMidTurn = !isRunning;
      if (stoppedMidTurn && !stopReason) {
        const lastStep = pending.steps[pending.steps.length - 1];
        stopReason = lastStep ? `Stopped after ${lastStep.label.toLowerCase()} ${lastStep.summary}` : "Stopped before completing reply";
      }
      flushPendingAsAssistant("", pending.model, pending.timestamp, pending.stepIndex, isRunning, stoppedMidTurn);
    } else if (!isRunning && (lastWasUserOnly || hasErrorOrCancel)) {
      stoppedMidTurn = true;
      if (!stopReason) stopReason = lastWasUserOnly ? "Stopped before replying" : "Stopped / interrupted";
    }

    let scannedDocs = 0;
    for (const a of artifacts) {
      if (recentFullOnly && a.location !== "artifact") continue;
      if ((a.kind === "doc" || a.kind === "plan" || a.kind === "walkthrough" || a.kind === "task") && a.sizeBytes <= 256 * 1024) {
        if (++scannedDocs > 12) break;
        try { collectMarkdownMediaAndLinks(convId, fs.readFileSync(a.path, "utf8"), mediaMap, linksMap, statMemo); } catch {}
      }
    }
    for (const me of mediaMap.values()) referencedPaths.add(path.normalize(me.path));

    const contextLimitTokens = inferContextLimit(activeModel);
    const contextUsedTokens = latestInputTokens + latestCacheTokens + latestOutputTokens;
    const contextPct = contextLimitTokens > 0 && contextUsedTokens > 0
      ? Math.min(100, Math.round((contextUsedTokens / contextLimitTokens) * 1000) / 10)
      : 0;

    let pendingQuestion = false, questionSummary = "";
    for (let idx = items.length - 1; idx >= 0; idx--) {
      if (items[idx].kind === "user") break;
      if (items[idx].kind === "assistant") {
        const steps = items[idx].activity?.steps || [];
        for (let s = steps.length - 1; s >= 0; s--) {
          if (steps[s].kind === "question") {
            if (steps[s].status !== "DONE") {
              pendingQuestion = true;
              questionSummary = steps[s].summary || "";
            }
            break;
          }
        }
        if (pendingQuestion || (items[idx].text && items[idx].text.trim())) break;
      }
    }

    const runningBgTasks = backgroundTasks.filter((t) => !t.isDaemon && t.status === "RUNNING");
    const effectiveRunState = (runningBgTasks.length > 0 && runState === "RUN_STATE_IDLE") ? "RUN_STATE_RUNNING" : runState;
    const realStoppedMidTurn = stoppedMidTurn && !pendingQuestion && runningBgTasks.length === 0;
    const bgFocusStr = runningBgTasks.length > 0 && runningBgTasks[runningBgTasks.length - 1]?.summary
      ? `Running ${runningBgTasks[runningBgTasks.length - 1].summary}` : "";
    const effectiveFocus = (runState === "RUN_STATE_IDLE" && bgFocusStr) ? bgFocusStr : (latestFocus || bgFocusStr);
    const statusMeta = deriveStatusMetadata(effectiveRunState, {
      currentFocus: effectiveFocus,
      lastTool: backgroundTasks.length ? backgroundTasks[backgroundTasks.length - 1].summary : "",
      lastToolDetail, stoppedMidTurn: realStoppedMidTurn, stopReason,
      hasPendingQuestion: pendingQuestion, questionSummary,
      hasPendingPlan: lastHadPlan && !isRunning && runningBgTasks.length === 0,
      hasCompletedTurn, lastDurationSec,
    });

    const payload = {
      items,
      latestFocus: effectiveFocus || (statusMeta.derivedState === "running" ? statusMeta.statusDetail : ""),
      activeSteps, artifacts, media: Array.from(mediaMap.values()), links: Array.from(linksMap.values()),
      filesChanged: finalizeFileChanges(allChangesMap), backgroundTasks,
      subagents: Array.from(subagentRefsMap.values()), referencedPaths: Array.from(referencedPaths),
      context: {
        activeModel, contextUsedTokens, contextLimitTokens, contextPct,
        inputTokens: latestInputTokens, cacheReadTokens: latestCacheTokens, outputTokens: latestOutputTokens,
        cumulativeInputTokens, cumulativeOutputTokens, cumulativeCacheTokens,
        userPromptTokens: Math.round(userPromptChars / 4),
        toolPayloadTokens: Math.round(toolPayloadChars / 4),
        turnCount, totalDurationSec,
      },
      ...statusMeta,
      totalSteps: rows.length,
    };
    if (afterStep === -1) {
      lruSet(transcriptCache, convId, { sig: cacheSig, payload }, 64);
      return { ...payload };
    }
    return payload;
  }

  return {
    listArtifactFiles,
    parseTranscriptQuick,
    parseTranscriptFull,
  };
}
