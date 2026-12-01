import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import crypto from "node:crypto";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { fileURLToPath } from "node:url";
import { AcpManager } from "./acp-manager.mjs";

const execFileAsync = promisify(execFile);
const acpManager = new AcpManager();
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const HOME_DIR = os.homedir();
const CONFIG_PATH = path.join(__dirname, "bridge-config.json");
const LS_ENV_PATH = path.join(__dirname, "ls-env.json");
const BRAIN_ROOT = process.env.ANTIGRAVITY_BRAIN_ROOT || path.join(HOME_DIR, ".gemini", "antigravity", "brain");
const SCRATCH_ROOT = process.env.ANTIGRAVITY_SCRATCH_ROOT || path.join(HOME_DIR, ".gemini", "antigravity", "scratch");
const AGENTAPI_BAT = process.env.ANTIGRAVITY_AGENTAPI_BAT || path.join(HOME_DIR, ".gemini", "antigravity", "bin", "agentapi.bat");

const artifactCache = new Map();
const quickCache = new Map();
const transcriptCache = new Map();
let usageMemo = { ts: 0, sig: "", data: null };

function safeStatSig(targetPath) {
  try {
    const st = fs.statSync(targetPath);
    return `${Math.round(st.mtimeMs)}:${st.size}`;
  } catch {
    return "0:0";
  }
}

function lruSet(map, key, val, limit = 64) {
  if (map.has(key)) map.delete(key);
  map.set(key, val);
  if (map.size > limit) {
    const oldest = map.keys().next().value;
    map.delete(oldest);
  }
}

const IMAGE_EXTS = new Set([".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"]);
const PREVIEWABLE_DOC_EXTS = new Set([".md", ".txt", ".pdf", ".html", ".htm", ".json", ".csv", ".svg"]);
const TEXT_EXTS = new Set([
  ".md", ".txt", ".json", ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx",
  ".java", ".kt", ".py", ".ps1", ".sh", ".bat", ".cmd", ".xml", ".html",
  ".htm", ".css", ".scss", ".yaml", ".yml", ".toml", ".ini", ".cfg",
  ".sql", ".c", ".cpp", ".h", ".hpp", ".rs", ".go", ".rb", ".php",
  ".csv", ".log", ".gradle", ".properties", ".gitignore", ".svg",
]);
const BLOCKED_BASENAMES = new Set(["bridge-config.json", "ls-env.json", ".env", "id_rsa", "id_ed25519"]);
const MIME_BY_EXT = {
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".webp": "image/webp",
  ".gif": "image/gif",
  ".bmp": "image/bmp",
  ".svg": "image/svg+xml",
  ".pdf": "application/pdf",
  ".html": "text/html; charset=utf-8",
  ".htm": "text/html; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".md": "text/markdown; charset=utf-8",
  ".txt": "text/plain; charset=utf-8",
  ".csv": "text/csv; charset=utf-8",
};

function loadOrCreateConfig() {
  let cfg = null;
  try {
    if (fs.existsSync(CONFIG_PATH)) {
      cfg = JSON.parse(fs.readFileSync(CONFIG_PATH, "utf8"));
    }
  } catch {}
  if (!cfg || !cfg.token) {
    cfg = {
      token: crypto.randomBytes(16).toString("hex"),
      port: 4420,
      lanHost: "192.168.1.100",
      tailscaleHost: "100.64.0.1",
    };
    fs.writeFileSync(CONFIG_PATH, JSON.stringify(cfg, null, 2), "utf8");
  }
  return cfg;
}

function resolveLsEnv() {
  let lsAddress = process.env.ANTIGRAVITY_LS_ADDRESS || "";
  let csrfToken = process.env.ANTIGRAVITY_CSRF_TOKEN || "";
  if (lsAddress && csrfToken) {
    try {
      fs.writeFileSync(
        LS_ENV_PATH,
        JSON.stringify({ lsAddress, csrfToken, updatedAt: new Date().toISOString() }, null, 2),
        "utf8"
      );
    } catch {}
    return { lsAddress, csrfToken };
  }
  try {
    if (fs.existsSync(LS_ENV_PATH)) {
      const saved = JSON.parse(fs.readFileSync(LS_ENV_PATH, "utf8"));
      lsAddress = lsAddress || saved.lsAddress || "";
      csrfToken = csrfToken || saved.csrfToken || "";
    }
  } catch {}
  return { lsAddress, csrfToken };
}

const config = loadOrCreateConfig();
let lsEnv = resolveLsEnv();

async function callConversationService(method, body = {}) {
  if (!lsEnv.lsAddress || !lsEnv.csrfToken) {
    lsEnv = resolveLsEnv();
  }
  if (!lsEnv.lsAddress || !lsEnv.csrfToken) {
    throw new Error("ANTIGRAVITY_LS_ADDRESS or ANTIGRAVITY_CSRF_TOKEN is unavailable");
  }
  const addr = lsEnv.lsAddress.replace(/^localhost:/i, "127.0.0.1:");
  const url = `http://${addr}/product.v1.ConversationService/${method}`;
  const res = await fetch(url, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "Connect-Protocol-Version": "1",
      "x-antigravity-csrf-token": lsEnv.csrfToken,
    },
    body: JSON.stringify(body),
  });
  const text = await res.text();
  if (!res.ok) {
    throw new Error(`ConversationService/${method} HTTP ${res.status}: ${text.slice(0, 300)}`);
  }
  return text ? JSON.parse(text) : {};
}

async function runAgentApi(args) {
  if (!lsEnv.lsAddress || !lsEnv.csrfToken) {
    lsEnv = resolveLsEnv();
  }
  if (!lsEnv.lsAddress || !lsEnv.csrfToken) {
    throw new Error("ANTIGRAVITY_LS_ADDRESS or ANTIGRAVITY_CSRF_TOKEN is unavailable");
  }
  if (!fs.existsSync(AGENTAPI_BAT)) {
    throw new Error("agentapi.bat not found on host");
  }
  const env = {
    ...process.env,
    ANTIGRAVITY_LS_ADDRESS: lsEnv.lsAddress,
    ANTIGRAVITY_CSRF_TOKEN: lsEnv.csrfToken,
  };
  delete env.ANTIGRAVITY_CONVERSATION_ID;

  const { stdout, stderr } = await execFileAsync("cmd.exe", ["/c", AGENTAPI_BAT, ...args], {
    env,
    timeout: 15000,
    windowsHide: true,
    maxBuffer: 1024 * 1024,
  });
  const txt = String(stdout || "").trim();
  if (txt) {
    try {
      const parsed = JSON.parse(txt);
      if (parsed && parsed.error) throw new Error(String(parsed.error));
      return parsed;
    } catch (e) {
      if (e && e.message && txt.includes('"error"')) throw e;
    }
  }
  if (stderr && String(stderr).trim()) {
    return { ok: true, stderr: String(stderr).trim() };
  }
  return { ok: true };
}

function resolveModelParam(rawModel) {
  const m = String(rawModel || "").trim().toLowerCase();
  if (!m) return "pro";
  if (m === "flash_lite" || m === "flash-lite") return "flash_lite";
  if (m === "flash" || m.includes("hydrogen")) return "flash";
  if (m === "pro" || m === "orchestrator" || m.includes("neon") || m.includes("carbon") || m.includes("claude")) {
    return "pro";
  }
  return rawModel;
}

function inferContextLimit(model) {
  const m = String(model || "").toLowerCase();
  if (m.includes("argon") || m.includes("3.8") || m.includes("3.7") || m.includes("3.6") || m.includes("3.1")) {
    return 1048576;
  }
  return 524288;
}

function modelFamilyLabel(model) {
  const m = String(model || "").toLowerCase();
  if (!m) return "Gemini 4 Neon";
  if (m.includes("neon")) return "Gemini 4 Neon";
  if (m.includes("carbon")) return "Gemini 4 Carbon";
  if (m.includes("hydrogen")) return "Gemini 4 Hydrogen";
  if (m.includes("argon")) return "Gemini 4 Argon";
  if (m.includes("claude") || m.includes("opus") || m.includes("sonnet")) return "Claude";
  if (m.includes("3.8") || m.includes("3.7") || m.includes("3.6") || m.includes("flash")) return "Gemini Flash";
  if (m.includes("3.1") || m.includes("pro")) return "Gemini Pro";
  return model;
}

async function createConversationWithFallback(payload) {
  try {
    return await callConversationService("CreateConversation", payload);
  } catch (err) {
    const fallbackTier = resolveModelParam(payload.model);
    if (fallbackTier !== payload.model) {
      return await callConversationService("CreateConversation", { ...payload, model: fallbackTier });
    }
    throw err;
  }
}

function unquoteArg(val) {
  if (typeof val !== "string") return val;
  const trimmed = val.trim();
  if (
    (trimmed.startsWith('"') && trimmed.endsWith('"')) ||
    (trimmed.startsWith("[") && trimmed.endsWith("]")) ||
    (trimmed.startsWith("{") && trimmed.endsWith("}"))
  ) {
    try {
      return JSON.parse(trimmed);
    } catch {}
  }
  return val;
}

function fileUriToLocalPath(rawUri) {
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

function extractUserRequest(raw) {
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
  if (sender.includes("/task-") || content.startsWith('Task id "') || content.startsWith("BROWSER_HOST_FACTS")) {
    return null;
  }
  if (content.startsWith("[MOBILE_USER] ")) {
    return content.slice("[MOBILE_USER] ".length).trim();
  }
  if (content.startsWith("[MOBILE_STOP]")) {
    return "Stop current task.";
  }
  // Ignore subagent completion callbacks unless it's an explicit user/external send-message
  if (/^[0-9a-f]{8}-[0-9a-f]{4}-/i.test(sender)) {
    return null;
  }
  return content;
}

function countLines(text) {
  if (!text) return 0;
  return String(text).replace(/\r\n/g, "\n").split("\n").length;
}

function buildEditDiff(target, replacement) {
  const oldLines = target ? String(target).replace(/\r\n/g, "\n").split("\n") : [];
  const newLines = replacement ? String(replacement).replace(/\r\n/g, "\n").split("\n") : [];
  const out = [];
  const maxLines = 45;
  for (const l of oldLines.slice(0, maxLines)) out.push("- " + l);
  if (oldLines.length > maxLines) out.push(`- …(${oldLines.length - maxLines} more removed lines)`);
  for (const l of newLines.slice(0, maxLines)) out.push("+ " + l);
  if (newLines.length > maxLines) out.push(`+ …(${newLines.length - maxLines} more added lines)`);
  return out.join("\n");
}

function buildWriteDiff(content) {
  const lines = content ? String(content).replace(/\r\n/g, "\n").split("\n") : [];
  const out = lines.slice(0, 60).map((l) => "+ " + l);
  if (lines.length > 60) out.push(`+ …(${lines.length - 60} more lines)`);
  return out.join("\n");
}

function makeMediaEntry(convId, filePath, mimeType, caption = "") {
  const norm = path.normalize(filePath);
  const ext = path.extname(norm).toLowerCase();
  const mime = mimeType || MIME_BY_EXT[ext] || "image/png";
  let sizeBytes = 0;
  try {
    if (fs.existsSync(norm)) sizeBytes = fs.statSync(norm).size;
  } catch {}
  return {
    name: path.basename(norm),
    path: norm,
    mimeType: mime,
    sizeBytes,
    caption,
    urlPath: `/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(norm)}&raw=1`,
  };
}

function humanizeToolName(name) {
  const clean = String(name || "tool")
    .replace(/^mcp_[^_]+_/, "")
    .replace(/^default_api:/, "")
    .replace(/[_-]+/g, " ")
    .trim();
  if (!clean) return "Tool";
  return clean.replace(/\b[a-z]/g, (ch) => ch.toUpperCase());
}

function formatToolPresentGerund(name, rawArgs) {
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

function readTaskLogTail(convDir, taskId, maxChars = 2200) {
  if (!convDir || !taskId) return "";
  try {
    const shortId = path.basename(String(taskId).trim());
    const candidates = [
      path.join(convDir, ".system_generated", "tasks", `${shortId}.log`),
      path.join(convDir, ".system_generated", "tasks", shortId),
    ];
    for (const p of candidates) {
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

function classifyToolCall(convId, name, rawArgs, resRow, convStopped) {
  const args = {};
  if (rawArgs && typeof rawArgs === "object") {
    for (const [k, v] of Object.entries(rawArgs)) {
      args[k] = unquoteArg(v);
    }
  }
  let argsText = "";
  try { argsText = JSON.stringify(args, null, 2); } catch { argsText = String(rawArgs || ""); }
  if (argsText.length > 3500) argsText = argsText.slice(0, 3500) + "\n…(truncated)";

  let outText = resRow && resRow.content ? String(resRow.content) : "";
  if (outText.length > 4000) outText = outText.slice(0, 4000) + "\n…(truncated)";

  let status = resRow ? String(resRow.status || "DONE") : (convStopped ? "STOPPED" : "RUNNING");
  const isDaemon = Boolean(args.IsDaemon === true || String(args.IsDaemon).toLowerCase() === "true");
  if (status === "RUNNING" && isDaemon && convStopped) {
    status = "DAEMON";
  } else if (status === "RUNNING" && convStopped) {
    status = "STOPPED";
  }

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
    isReadOnly = true;
    label = "Read";
    const s = args.StartLine ? `#L${args.StartLine}${args.EndLine ? `-${args.EndLine}` : ""}` : "";
    summary = (baseName || pathStr || "file") + (s ? " " + s : "");
    // If reading an image directly and resRow didn't attach media, still make it previewable
    if (!media.length && pathStr && IMAGE_EXTS.has(path.extname(pathStr).toLowerCase()) && fs.existsSync(pathStr)) {
      media.push(makeMediaEntry(convId, pathStr, "", baseName));
    }
  } else if (name === "search_web") {
    kind = "web_search";
    isReadOnly = true;
    label = status === "DONE" ? "Searched web" : (status === "STOPPED" ? "Web search stopped" : "Searching web");
    summary = String(args.query || args.Query || args.domain || "Web query").slice(0, 88);
  } else if (name === "grep_search" || name === "find_by_name" || name === "list_dir") {
    kind = "search";
    isReadOnly = true;
    label = name === "list_dir" ? "Listed" : "Searched";
    summary = String(args.query || args.Query || args.Pattern || args.SearchPath || args.DirectoryPath || name).slice(0, 88);
  } else if (name === "edit_file" || name === "replace_file_content" || name === "multi_replace_file_content") {
    kind = "edit";
    label = "Edited";
    summary = baseName || pathStr || name;
    const tgt = args.Target || args.TargetContent || "";
    const rep = args.Replacement || args.ReplacementContent || "";
    removedLines = countLines(tgt);
    addedLines = countLines(rep);
    diffSnippet = buildEditDiff(tgt, rep);
  } else if (name === "write_file" || name === "write_to_file") {
    const isBrainArtifact = pathStr.toLowerCase().includes("\\brain\\") || pathStr.toLowerCase().includes("/brain/");
    kind = isBrainArtifact ? "artifact" : "write";
    label = isBrainArtifact ? "Created artifact" : "Wrote";
    summary = baseName || pathStr || name;
    const content = args.Content || args.CodeContent || "";
    addedLines = countLines(content);
    diffSnippet = buildWriteDiff(content);
  } else if (name === "run_command" || name === "command_status") {
    kind = "command";
    if (isDaemon) {
      label = status === "DONE" ? "Started daemon" : "Daemon running";
    } else {
      label = status === "RUNNING" ? "Running command" : (status === "STOPPED" ? "Stopped command" : "Ran");
    }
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
        ? optsRaw.map((o) => (typeof o === "string" ? o : String((o && (o.label || o.text || o.value)) || "")))
            .filter(Boolean)
        : [];
      return {
        question: String((q && q.question) || ""),
        isMultiSelect: Boolean(unquoteArg(q && (q.is_multi_select ?? q.isMultiSelect))),
        options: opts,
      };
    }).filter((q) => q.question);
    summary = questions.length ? questions[0].question.slice(0, 88) : "Clarifying question";
    if (!resRow || resRow.status !== "DONE") {
      status = convStopped ? "STOPPED" : "WAITING";
    }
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
    name,
    kind,
    label,
    summary,
    filePath: pathStr,
    fileName: baseName,
    isReadOnly,
    isDaemon,
    addedLines,
    removedLines,
    diffSnippet,
    args: argsText,
    output: outText,
    status,
    subagentConvId,
    questions,
    media,
  };
}

function readFullLinesMap(convDir, neededIndices) {
  const map = new Map();
  if (!neededIndices.size) return map;
  const fullPath = path.join(convDir, ".system_generated", "logs", "transcript_full.jsonl");
  if (!fs.existsSync(fullPath)) return map;
  try {
    const raw = fs.readFileSync(fullPath, "utf8");
    const lines = raw.split(/\r?\n/);
    for (const idx of neededIndices) {
      const line = lines[idx];
      if (!line) continue;
      try {
        const obj = JSON.parse(line);
        map.set(obj.step_index ?? idx, obj);
      } catch {}
    }
  } catch {}
  return map;
}

function friendlyArtifactMeta(fileName, fullPath, relPath) {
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
  } else if (ext === ".pdf") {
    kind = "pdf";
    title = fileName;
  } else if (ext === ".html" || ext === ".htm") {
    kind = "html";
  } else if (ext === ".json") {
    kind = "json";
  }

  let summary = "";
  if (kind === "doc" || kind === "plan" || kind === "walkthrough" || kind === "task") {
    try {
      const fd = fs.openSync(fullPath, "r");
      const buf = Buffer.alloc(1400);
      const bytesRead = fs.readSync(fd, buf, 0, 1400, 0);
      fs.closeSync(fd);
      const head = buf.toString("utf8", 0, bytesRead);
      const lines = head.split(/\r?\n/);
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

function listArtifactFiles(convId) {
  const convDir = path.join(BRAIN_ROOT, convId);
  const scratchDir = path.join(convDir, "scratch");
  const sig = `${safeStatSig(convDir)}|${safeStatSig(scratchDir)}`;
  const cached = artifactCache.get(convId);
  if (cached && cached.sig === sig) return cached.out;
  if (!fs.existsSync(convDir)) return [];
  const out = [];
  const seen = new Set();

  const pushFile = (fullPath, relName, location) => {
    const base = path.basename(fullPath);
    if (BLOCKED_BASENAMES.has(base.toLowerCase())) return;
    const ext = path.extname(base).toLowerCase();
    const isAllowed = IMAGE_EXTS.has(ext) || PREVIEWABLE_DOC_EXTS.has(ext) || TEXT_EXTS.has(ext);
    if (!isAllowed) return;
    const norm = path.normalize(fullPath);
    if (seen.has(norm)) return;
    seen.add(norm);
    try {
      const st = fs.statSync(norm);
      if (!st.isFile()) return;
      const meta = friendlyArtifactMeta(base, norm, relName);
      out.push({
        name: relName,
        fileName: base,
        path: norm,
        title: meta.title,
        kind: meta.kind,
        location,
        mimeType: MIME_BY_EXT[ext] || (IMAGE_EXTS.has(ext) ? "image/png" : "text/plain"),
        summary: meta.summary,
        sizeBytes: st.size,
        updatedMs: Math.round(st.mtimeMs),
        urlPath: `/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(norm)}&raw=1`,
      });
    } catch {}
  };

  try {
    const entries = fs.readdirSync(convDir, { withFileTypes: true });
    for (const e of entries) {
      if (e.isFile()) {
        pushFile(path.join(convDir, e.name), e.name, "artifact");
      }
    }
    const scratchDir = path.join(convDir, "scratch");
    if (fs.existsSync(scratchDir)) {
      const walkScratch = (dir, prefix, depth) => {
        if (depth > 3) return;
        for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
          const full = path.join(dir, e.name);
          const rel = prefix ? `${prefix}/${e.name}` : e.name;
          if (e.isDirectory()) walkScratch(full, rel, depth + 1);
          else if (e.isFile()) pushFile(full, rel, "scratch");
        }
      };
      walkScratch(scratchDir, "scratch", 0);
    }
  } catch {}

  out.sort((a, b) => {
    const rank = (k) => (k === "plan" ? 0 : k === "walkthrough" ? 1 : k === "task" ? 2 : k === "doc" ? 3 : 4);
    const rd = rank(a.kind) - rank(b.kind);
    return rd !== 0 ? rd : b.updatedMs - a.updatedMs;
  });
  lruSet(artifactCache, convId, { sig, out }, 120);
  return out;
}

function collectMarkdownMediaAndLinks(convId, text, mediaMap, linksMap) {
  if (!text) return;
  const imgRx = /!\[([^\]]*)\]\(([^)]+)\)/g;
  let m;
  while ((m = imgRx.exec(text)) !== null) {
    const caption = (m[1] || "").trim();
    const rawTarget = (m[2] || "").trim();
    const localPath = fileUriToLocalPath(rawTarget);
    const candidate = fs.existsSync(localPath)
      ? localPath
      : path.join(BRAIN_ROOT, convId, localPath);
    if (fs.existsSync(candidate) && fs.statSync(candidate).isFile()) {
      const entry = makeMediaEntry(convId, candidate, "", caption);
      if (!mediaMap.has(entry.path)) mediaMap.set(entry.path, entry);
    }
  }
  const linkRx = /(?<!!)\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/g;
  while ((m = linkRx.exec(text)) !== null) {
    const url = m[2].trim();
    if (!linksMap.has(url)) {
      linksMap.set(url, { title: m[1].trim(), url });
    }
  }
  const bareRx = /(?<![(\["'])(https?:\/\/[^\s<>)\]"']+)/g;
  while ((m = bareRx.exec(text)) !== null) {
    const url = m[1].replace(/[.,;:!?]+$/, "");
    if (!linksMap.has(url)) {
      linksMap.set(url, { title: url, url });
    }
  }
}

function deriveStatusMetadata(runState, flags) {
  const rs = String(runState || "RUN_STATE_IDLE");
  if (flags.hasPendingQuestion) {
    return {
      derivedState: "waiting_input",
      statusLabel: "Needs Answer",
      statusDetail: flags.questionSummary || "Waiting for your answer",
    };
  }
  if (rs === "RUN_STATE_CANCELLING") {
    return {
      derivedState: "stopping",
      statusLabel: "Stopping",
      statusDetail: "Cancelling current turn…",
    };
  }
  if (rs === "RUN_STATE_RUNNING") {
    return {
      derivedState: "running",
      statusLabel: "Running",
      statusDetail: flags.currentFocus || flags.lastToolDetail || (flags.lastTool ? `Running ${humanizeToolName(flags.lastTool)}` : "Agent active"),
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
    statusDetail: "",
  };
}

function cleanMarkdownSnippet(text, maxLen = 180) {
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

function parseTranscriptQuick(convId, runState = "RUN_STATE_IDLE") {
  const convDir = path.join(BRAIN_ROOT, convId);
  const logPath = path.join(convDir, ".system_generated", "logs", "transcript.jsonl");
  const fullPath = path.join(convDir, ".system_generated", "logs", "transcript_full.jsonl");
  const scratchDir = path.join(convDir, "scratch");
  const cacheSig = `${runState}|${safeStatSig(logPath)}|${safeStatSig(fullPath)}|${safeStatSig(convDir)}|${safeStatSig(scratchDir)}`;
  const cached = quickCache.get(convId);
  if (cached && cached.sig === cacheSig) return cached.result;
  const artifacts = listArtifactFiles(convId);
  const result = {
    currentFocus: "",
    lastTool: "",
    stepCount: 0,
    activeSteps: [],
    artifactCount: artifacts.length,
    mediaCount: artifacts.filter((a) => a.kind === "image").length,
    lastReplySnippet: "",
    totalTokens: 0,
    contextUsedTokens: 0,
    contextLimitTokens: 524288,
    contextPct: 0,
    activeModel: "",
    derivedState: "idle",
    statusLabel: "Idle",
    statusDetail: "",
  };
  if (!fs.existsSync(logPath)) {
    return { ...result, ...deriveStatusMetadata(runState, {}) };
  }
  try {
    const raw = fs.readFileSync(logPath, "utf8");
    const lines = raw.split(/\r?\n/).filter(Boolean);
    result.stepCount = lines.length;
    let lastWasUserOnly = false;
    let pendingToolActivity = false;
    let hasCompletedTurn = false;
    let lastHadQuestion = false;
    let lastHadPlan = false;
    let hasErrorOrCancel = false;
    let stopReason = "";
    let lastStartMs = 0;
    let lastEndMs = 0;
    let lastPlannerIdx = -1;
    let lastPlannerRow = null;
    let questionSummary = "";
    let lastQuestionAnswered = false;
    let lastToolDetail = "";

    for (let i = 0; i < lines.length; i++) {
      let row;
      try { row = JSON.parse(lines[i]); } catch { continue; }
      const tsMs = row.created_at ? Date.parse(row.created_at) : 0;

      if (row.type === "USER_INPUT") {
        lastWasUserOnly = true;
        pendingToolActivity = false;
        lastHadQuestion = false;
        lastQuestionAnswered = false;
        lastHadPlan = false;
        hasErrorOrCancel = false;
        lastStartMs = tsMs;
        lastEndMs = tsMs;
      } else if (row.type === "SYSTEM_MESSAGE" && typeof row.content === "string") {
        const um = extractSystemMessageAsUser(row.content);
        if (um) {
          lastWasUserOnly = true;
          pendingToolActivity = false;
          lastHadQuestion = false;
          lastQuestionAnswered = false;
          lastHadPlan = false;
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
        const inTok = Number(row.input_tokens || 0);
        const outTok = Number(row.output_tokens || 0);
        const cacheTok = Number(row.cache_read_tokens || 0);
        if (inTok + outTok + cacheTok > 0) {
          result.contextUsedTokens = inTok + outTok + cacheTok;
          result.totalTokens += inTok + outTok;
        }
        if (row.model) {
          result.activeModel = row.model;
          result.contextLimitTokens = inferContextLimit(row.model);
        }
        let hasRealTool = false;
        if (Array.isArray(row.tool_calls)) {
          for (const tc of row.tool_calls) {
            if (!tc || !tc.name) continue;
            if (tc.name === "update_focus") {
              if (tc.args && tc.args.focus) result.currentFocus = String(unquoteArg(tc.args.focus));
              continue;
            }
            if (tc.name === "update_steps") {
              if (tc.args && tc.args.steps) {
                const parsed = unquoteArg(tc.args.steps);
                if (Array.isArray(parsed)) {
                  result.activeSteps = parsed.map((s) => ({
                    title: String(s.title || ""),
                    status: String(s.status || "pending"),
                  }));
                }
              }
              continue;
            }
            hasRealTool = true;
            result.lastTool = tc.name;
            lastToolDetail = formatToolPresentGerund(tc.name, tc.args);
            if (tc.name === "ask_question") {
              lastHadQuestion = true;
              const parsedQs = tc.args ? unquoteArg(tc.args.questions) : null;
              if (Array.isArray(parsedQs) && parsedQs[0] && parsedQs[0].question) {
                questionSummary = String(parsedQs[0].question).slice(0, 88);
              }
            }
            if ((tc.name === "write_file" || tc.name === "write_to_file") && tc.args && String(tc.args.Path || tc.args.AbsolutePath || "").toLowerCase().includes("implementation_plan.md")) {
              lastHadPlan = true;
            }
          }
        }
        const hasThinking = Boolean(row.thinking && String(row.thinking).trim());
        const hasContent = Boolean(row.content && String(row.content).trim());
        const contentTruncated = Array.isArray(row.truncated_fields) && row.truncated_fields.includes("content");
        if (hasContent || contentTruncated) {
          pendingToolActivity = false;
          hasErrorOrCancel = false;
          stopReason = "";
          hasCompletedTurn = true;
          if (hasContent) {
            result.lastReplySnippet = cleanMarkdownSnippet(row.content, 180);
          }
        } else if (hasRealTool || hasThinking) {
          pendingToolActivity = true;
        }
      }
    }

    if (lastPlannerRow && Array.isArray(lastPlannerRow.truncated_fields)) {
      const needTools = lastPlannerRow.truncated_fields.includes("tool_calls");
      const needContent = lastPlannerRow.truncated_fields.includes("content");
      if (needTools || needContent) {
        const fm = readFullLinesMap(convDir, new Set([lastPlannerIdx]));
        const full = fm.get(lastPlannerRow.step_index ?? lastPlannerIdx);
        if (full && needTools && Array.isArray(full.tool_calls)) {
          for (const tc of full.tool_calls) {
            if (tc && tc.name === "ask_question") {
              lastHadQuestion = true;
              const parsedQs = tc.args ? unquoteArg(tc.args.questions) : null;
              if (Array.isArray(parsedQs) && parsedQs[0] && parsedQs[0].question) {
                questionSummary = String(parsedQs[0].question).slice(0, 88);
              }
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

    const questionPendingNow = lastHadQuestion && !lastQuestionAnswered && !hasCompletedTurn;
    const stoppedMidTurn = runState === "RUN_STATE_IDLE" && !questionPendingNow && (pendingToolActivity || hasErrorOrCancel || lastWasUserOnly);
    if (stoppedMidTurn && !stopReason) {
      stopReason = lastWasUserOnly
        ? "Stopped before replying"
        : (result.lastTool ? `Stopped after ${result.lastTool}` : "Stopped mid-turn");
    }
    const lastDurationSec = (lastStartMs && lastEndMs >= lastStartMs)
      ? Math.max(1, Math.round((lastEndMs - lastStartMs) / 1000))
      : 0;

    const status = deriveStatusMetadata(runState, {
      currentFocus: result.currentFocus,
      lastTool: result.lastTool,
      lastToolDetail,
      stoppedMidTurn,
      stopReason,
      hasPendingQuestion: questionPendingNow,
      questionSummary,
      hasPendingPlan: lastHadPlan && runState === "RUN_STATE_IDLE",
      hasCompletedTurn,
      lastDurationSec,
    });
    Object.assign(result, status);
  } catch {}
  lruSet(quickCache, convId, { sig: cacheSig, result }, 120);
  return result;
}

function recordFileChange(map, tool) {
  if (!tool.filePath || (tool.kind !== "edit" && tool.kind !== "write")) return;
  const key = tool.filePath;
  const prev = map.get(key) || {
    path: tool.filePath,
    name: tool.fileName || path.basename(tool.filePath),
    added: 0,
    removed: 0,
    diffs: [],
  };
  prev.added += tool.addedLines || 0;
  prev.removed += tool.removedLines || 0;
  if (tool.diffSnippet) prev.diffs.push(tool.diffSnippet);
  map.set(key, prev);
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

function parseTranscriptFull(convId, afterStep = -1, runState = "RUN_STATE_IDLE") {
  const isRunning = runState === "RUN_STATE_RUNNING";
  const convDir = path.join(BRAIN_ROOT, convId);
  const logPath = path.join(convDir, ".system_generated", "logs", "transcript.jsonl");
  const fullPath = path.join(convDir, ".system_generated", "logs", "transcript_full.jsonl");
  const scratchDir = path.join(convDir, "scratch");
  let liveTaskSig = "";
  if (isRunning) {
    try {
      const td = path.join(convDir, ".system_generated", "tasks");
      if (fs.existsSync(td)) {
        const names = fs.readdirSync(td);
        if (names.length) {
          const last = path.join(td, names[names.length - 1]);
          liveTaskSig = safeStatSig(last);
        }
      }
    } catch {}
  }
  const cacheSig = `${runState}|${safeStatSig(logPath)}|${safeStatSig(fullPath)}|${safeStatSig(convDir)}|${safeStatSig(scratchDir)}|${liveTaskSig}`;
  if (afterStep === -1) {
    const cached = transcriptCache.get(convId);
    if (cached && cached.sig === cacheSig) {
      return { ...cached.payload };
    }
  }
  const artifacts = listArtifactFiles(convId);
  const artifactByName = new Map(artifacts.map((a) => [a.fileName.toLowerCase(), a]));
  const mediaMap = new Map();
  const linksMap = new Map();
  const referencedPaths = new Set();
  const backgroundTasks = [];
  const subagentRefsMap = new Map();

  for (const a of artifacts) {
    referencedPaths.add(path.normalize(a.path));
    if (a.kind === "image") {
      mediaMap.set(path.normalize(a.path), makeMediaEntry(convId, a.path, a.mimeType, a.title));
    }
  }

  let latestFocus = "";
  let activeSteps = [];

  if (!fs.existsSync(logPath)) {
    return {
      items: [],
      latestFocus,
      activeSteps,
      artifacts,
      media: Array.from(mediaMap.values()),
      links: [],
      filesChanged: [],
      backgroundTasks: [],
      subagents: [],
      context: {
        activeModel: "",
        contextUsedTokens: 0,
        contextLimitTokens: 524288,
        contextPct: 0,
        inputTokens: 0,
        cacheReadTokens: 0,
        outputTokens: 0,
        cumulativeInputTokens: 0,
        cumulativeOutputTokens: 0,
        cumulativeCacheTokens: 0,
        userPromptTokens: 0,
        toolPayloadTokens: 0,
        turnCount: 0,
        totalDurationSec: 0,
      },
      ...deriveStatusMetadata(runState, {}),
      totalSteps: 0,
    };
  }

  const raw = fs.readFileSync(logPath, "utf8");
  const lines = raw.split(/\r?\n/).filter(Boolean);
  const rows = [];
  const neededFull = new Set();
  const taskDoneMap = new Map();

  for (let i = 0; i < lines.length; i++) {
    try {
      const obj = JSON.parse(lines[i]);
      rows.push(obj);
      if (
        Array.isArray(obj.truncated_fields) &&
        (obj.truncated_fields.includes("content") ||
          obj.truncated_fields.includes("thinking") ||
          obj.truncated_fields.includes("tool_calls"))
      ) {
        neededFull.add(i);
      }
      if (obj.type === "SYSTEM_MESSAGE" && typeof obj.content === "string") {
        const m = obj.content.match(/Task id "([^"]+)" finished with result:\s*([\s\S]*?)(?:\nLog:|$)/);
        if (m && m[1]) {
          taskDoneMap.set(m[1].trim(), m[2].trim());
        }
      }
    } catch {}
  }

  const fullMap = readFullLinesMap(convDir, neededFull);
  const items = [];
  const allChangesMap = new Map();

  let cumulativeInputTokens = 0;
  let cumulativeOutputTokens = 0;
  let cumulativeCacheTokens = 0;
  let latestInputTokens = 0;
  let latestCacheTokens = 0;
  let latestOutputTokens = 0;
  let activeModel = "";
  let userPromptChars = 0;
  let toolPayloadChars = 0;
  let turnCount = 0;
  let totalDurationSec = 0;
  let lastDurationSec = 0;
  let lastWasUserOnly = false;
  let lastHadQuestion = false;
  let lastHadPlan = false;
  let hasCompletedTurn = false;
  let hasErrorOrCancel = false;
  let stopReason = "";
  let lastToolDetail = "";

  let pending = null;
  const resetPending = () => {
    pending = {
      startMs: 0,
      endMs: 0,
      thoughts: [],
      steps: [],
      exploredCount: 0,
      turnChanges: new Map(),
      turnArtifacts: new Map(),
      turnMedia: new Map(),
      model: "",
      timestamp: "",
      stepIndex: 0,
    };
  };
  resetPending();

  const flushPendingAsAssistant = (text, model, timestamp, stepIndex, liveFlag, stoppedFlag) => {
    const hasActivity = pending.thoughts.length > 0 || pending.steps.length > 0;
    const filesChanged = finalizeFileChanges(pending.turnChanges);
    const turnArtifacts = Array.from(pending.turnArtifacts.values());
    const turnMedia = Array.from(pending.turnMedia.values());
    let durationSec = 0;
    if (pending.startMs > 0 && pending.endMs >= pending.startMs) {
      durationSec = Math.max(1, Math.round((pending.endMs - pending.startMs) / 1000));
    }
    totalDurationSec += durationSec;
    lastDurationSec = durationSec;

    if (!text && !hasActivity && !filesChanged.length && !turnArtifacts.length && !turnMedia.length && !stoppedFlag) {
      resetPending();
      return;
    }
    if (text) {
      collectMarkdownMediaAndLinks(convId, text, mediaMap, linksMap);
    }
    if (stepIndex > afterStep) {
      items.push({
        stepIndex,
        kind: "assistant",
        timestamp,
        model,
        text: text || "",
        isLive: Boolean(liveFlag),
        wasStopped: Boolean(stoppedFlag),
        activity: hasActivity
          ? {
              durationSec,
              thoughts: pending.thoughts,
              steps: pending.steps,
              exploredCount: pending.exploredCount,
            }
          : null,
        filesChanged,
        artifacts: turnArtifacts,
        media: turnMedia,
      });
    }
    resetPending();
  };

  for (let i = 0; i < rows.length; i++) {
    const row = rows[i];
    const stepIdx = typeof row.step_index === "number" ? row.step_index : i;
    const fullRow = fullMap.get(stepIdx);
    const merged = fullRow ? { ...row, ...fullRow } : row;

    if (merged.type === "USER_INPUT") {
      if (pending.thoughts.length || pending.steps.length || pending.turnChanges.size) {
        flushPendingAsAssistant("", pending.model, pending.timestamp, pending.stepIndex, false, true);
      }
      const text = extractUserRequest(merged.content || "");
      if (text) {
        turnCount++;
        userPromptChars += text.length;
        lastWasUserOnly = true;
        lastHadQuestion = false;
        lastHadPlan = false;
        hasErrorOrCancel = false;
        if (stepIdx > afterStep) {
          items.push({
            stepIndex: stepIdx,
            kind: "user",
            timestamp: merged.created_at || "",
            model: "",
            text,
            isLive: false,
            wasStopped: false,
            activity: null,
            filesChanged: [],
            artifacts: [],
            media: [],
          });
        }
      }
    } else if (merged.type === "SYSTEM_MESSAGE" && typeof merged.content === "string") {
      const um = extractSystemMessageAsUser(merged.content);
      if (um) {
        if (pending.thoughts.length || pending.steps.length || pending.turnChanges.size) {
          flushPendingAsAssistant("", pending.model, pending.timestamp, pending.stepIndex, false, true);
        }
        turnCount++;
        userPromptChars += um.length;
        lastWasUserOnly = true;
        lastHadQuestion = false;
        lastHadPlan = false;
        if (stepIdx > afterStep) {
          items.push({
            stepIndex: stepIdx,
            kind: "user",
            timestamp: merged.created_at || "",
            model: "",
            text: um,
            isLive: false,
            wasStopped: false,
            activity: null,
            filesChanged: [],
            artifacts: [],
            media: [],
          });
        }
      } else if (
        /\b(turn|run|execution|request)\s+(was\s+)?(interrupted|cancelled|canceled|aborted|stopped)\b/i.test(merged.content) &&
        !merged.content.includes("finished with result:")
      ) {
        hasErrorOrCancel = true;
        stopReason = "Stopped / interrupted";
      }
    } else if (merged.type === "PLANNER_RESPONSE") {
      lastWasUserOnly = false;
      const tsMs = merged.created_at ? Date.parse(merged.created_at) : 0;
      if (!pending.startMs && tsMs) pending.startMs = tsMs;
      if (tsMs) pending.endMs = tsMs;
      if (merged.model) {
        pending.model = merged.model;
        activeModel = merged.model;
      }
      if (merged.created_at) pending.timestamp = merged.created_at;
      pending.stepIndex = stepIdx;

      const inTok = Number(merged.input_tokens || 0);
      const outTok = Number(merged.output_tokens || 0);
      const cacheTok = Number(merged.cache_read_tokens || 0);
      if (inTok + outTok + cacheTok > 0) {
        latestInputTokens = inTok;
        latestCacheTokens = cacheTok;
        latestOutputTokens = outTok;
        cumulativeInputTokens += inTok;
        cumulativeOutputTokens += outTok;
        cumulativeCacheTokens += cacheTok;
      }

      const thinkingText = merged.thinking ? String(merged.thinking).trim() : "";
      if (thinkingText) {
        pending.thoughts.push(thinkingText);
      }

      const toolCalls = Array.isArray(merged.tool_calls) ? merged.tool_calls : [];
      const pairedResults = [];
      let lookahead = i + 1;
      for (let k = 0; k < toolCalls.length && lookahead < rows.length; k++) {
        while (lookahead < rows.length && rows[lookahead].type === "SYSTEM_MESSAGE") {
          lookahead++;
        }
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
          if (tc.args && tc.args.focus) latestFocus = String(unquoteArg(tc.args.focus));
          continue;
        }
        if (tc.name === "update_steps") {
          if (tc.args && tc.args.steps) {
            const parsed = unquoteArg(tc.args.steps);
            if (Array.isArray(parsed)) {
              activeSteps = parsed.map((s) => ({
                title: String(s.title || ""),
                status: String(s.status || "pending"),
              }));
            }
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
        // Only the tail of an actively running conversation can genuinely be RUNNING; historical turns are closed when idle or once text was emitted
        const turnClosed = !isRunning || Boolean(contentText) || i < rows.length - 4;
        lastToolDetail = formatToolPresentGerund(tc.name, tc.args);
        const toolItem = classifyToolCall(convId, tc.name, tc.args, resRow, turnClosed);
        if (taskId && (toolItem.status === "RUNNING" || toolItem.status === "DAEMON")) {
          const tail = readTaskLogTail(convDir, taskId, 2000);
          if (tail) {
            toolItem.output = tail;
          }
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
            summary: toolItem.summary,
            status: toolItem.status,
            isDaemon: toolItem.isDaemon,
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
        if (toolItem.kind === "artifact" && toolItem.fileName && toolItem.fileName.toLowerCase() === "implementation_plan.md") {
          lastHadPlan = true;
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
        flushPendingAsAssistant(
          contentText,
          merged.model || pending.model,
          merged.created_at || pending.timestamp,
          stepIdx,
          false,
          false
        );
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
    flushPendingAsAssistant(
      "",
      pending.model,
      pending.timestamp,
      pending.stepIndex,
      isRunning,
      stoppedMidTurn
    );
  } else if (!isRunning && (lastWasUserOnly || hasErrorOrCancel)) {
    stoppedMidTurn = true;
    if (!stopReason) {
      stopReason = lastWasUserOnly ? "Stopped before replying" : "Stopped / interrupted";
    }
  }

  // Also scan artifacts for embedded images/links so Media & Links galleries stay complete
  for (const a of artifacts) {
    if (a.kind === "doc" || a.kind === "plan" || a.kind === "walkthrough" || a.kind === "task") {
      try {
        if (a.sizeBytes <= 256 * 1024) {
          const txt = fs.readFileSync(a.path, "utf8");
          collectMarkdownMediaAndLinks(convId, txt, mediaMap, linksMap);
        }
      } catch {}
    }
  }

  for (const me of mediaMap.values()) {
    referencedPaths.add(path.normalize(me.path));
  }

  const contextLimitTokens = inferContextLimit(activeModel);
  const contextUsedTokens = latestInputTokens + latestCacheTokens + latestOutputTokens;
  const contextPct = contextLimitTokens > 0 && contextUsedTokens > 0
    ? Math.min(100, Math.round((contextUsedTokens / contextLimitTokens) * 1000) / 10)
    : 0;

  let pendingQuestion = false;
  let questionSummary = "";
  for (let idx = items.length - 1; idx >= 0; idx--) {
    if (items[idx].kind === "user") break;
    if (items[idx].kind === "assistant") {
      if (items[idx].text && items[idx].text.trim()) break;
      if (items[idx].activity && items[idx].activity.steps.length) {
        for (let s = items[idx].activity.steps.length - 1; s >= 0; s--) {
          const st = items[idx].activity.steps[s];
          if (st.kind === "question") {
            if (st.status !== "DONE") {
              pendingQuestion = true;
              questionSummary = st.summary || "";
            }
            break;
          }
        }
      }
      break;
    }
  }

  const realStoppedMidTurn = stoppedMidTurn && !pendingQuestion;
  const statusMeta = deriveStatusMetadata(runState, {
    currentFocus: latestFocus,
    lastTool: backgroundTasks.length ? backgroundTasks[backgroundTasks.length - 1].summary : "",
    lastToolDetail,
    stoppedMidTurn: realStoppedMidTurn,
    stopReason,
    hasPendingQuestion: pendingQuestion,
    questionSummary,
    hasPendingPlan: lastHadPlan && !isRunning,
    hasCompletedTurn,
    lastDurationSec,
  });

  const payload = {
    items,
    latestFocus,
    activeSteps,
    artifacts,
    media: Array.from(mediaMap.values()),
    links: Array.from(linksMap.values()),
    filesChanged: finalizeFileChanges(allChangesMap),
    backgroundTasks,
    subagents: Array.from(subagentRefsMap.values()),
    referencedPaths: Array.from(referencedPaths),
    context: {
      activeModel,
      contextUsedTokens,
      contextLimitTokens,
      contextPct,
      inputTokens: latestInputTokens,
      cacheReadTokens: latestCacheTokens,
      outputTokens: latestOutputTokens,
      cumulativeInputTokens,
      cumulativeOutputTokens,
      cumulativeCacheTokens,
      userPromptTokens: Math.round(userPromptChars / 4),
      toolPayloadTokens: Math.round(toolPayloadChars / 4),
      turnCount,
      totalDurationSec,
    },
    ...statusMeta,
    totalSteps: rows.length,
  };
  if (afterStep === -1) {
    lruSet(transcriptCache, convId, { sig: cacheSig, payload }, 32);
    return { ...payload };
  }
  return payload;
}

function inferWorkspaceRoots(convId, referencedPaths) {
  const roots = new Set();
  for (const p of referencedPaths || []) {
    const norm = path.normalize(p);
    const scratchIdx = norm.toLowerCase().indexOf(`${path.sep}scratch${path.sep}`.toLowerCase());
    if (scratchIdx >= 0) {
      const after = norm.slice(scratchIdx + `${path.sep}scratch${path.sep}`.length);
      const firstSeg = after.split(path.sep)[0];
      if (firstSeg) {
        const candidate = norm.slice(0, scratchIdx + `${path.sep}scratch${path.sep}`.length) + firstSeg;
        if (fs.existsSync(candidate) && fs.statSync(candidate).isDirectory()) {
          roots.add(candidate);
        }
      }
    }
    const projectsIdx = norm.toLowerCase().indexOf(`${path.sep}projects${path.sep}`.toLowerCase());
    if (projectsIdx >= 0) {
      const after = norm.slice(projectsIdx + `${path.sep}projects${path.sep}`.length);
      const firstSeg = after.split(path.sep)[0];
      if (firstSeg) {
        const candidate = norm.slice(0, projectsIdx + `${path.sep}projects${path.sep}`.length) + firstSeg;
        if (fs.existsSync(candidate) && fs.statSync(candidate).isDirectory()) {
          roots.add(candidate);
        }
      }
    }
  }
  return Array.from(roots);
}

function isPathAllowedForConv(convId, targetPath, allowedConvPaths = []) {
  const norm = path.resolve(targetPath);
  const low = norm.toLowerCase();
  const base = path.basename(low);
  if (BLOCKED_BASENAMES.has(base)) return false;
  if (low.includes(`${path.sep}.ssh${path.sep}`) || low.includes(`${path.sep}.gemini${path.sep}config${path.sep}`)) {
    return false;
  }

  const convRoot = path.resolve(path.join(BRAIN_ROOT, convId));
  const uploadRoot = path.resolve(path.join(BRAIN_ROOT, "_mobile_uploads"));
  if (norm === convRoot || norm.startsWith(convRoot + path.sep)) return true;
  if (norm === uploadRoot || norm.startsWith(uploadRoot + path.sep)) return true;

  for (const rp of allowedConvPaths) {
    if (path.resolve(rp) === norm) return true;
  }

  const workspaces = inferWorkspaceRoots(convId, allowedConvPaths);
  for (const ws of workspaces) {
    const wsRes = path.resolve(ws);
    if (norm === wsRes || norm.startsWith(wsRes + path.sep)) return true;
  }
  return false;
}

function listWorkspaceFiles(convId, query = "") {
  const parsed = parseTranscriptFull(convId, -1, "RUN_STATE_IDLE");
  const workspaces = inferWorkspaceRoots(convId, parsed.referencedPaths);
  const out = [];
  const seen = new Set();
  const q = query.trim().toLowerCase();

  for (const a of parsed.artifacts) {
    if (q && !a.name.toLowerCase().includes(q) && !a.title.toLowerCase().includes(q)) continue;
    seen.add(path.resolve(a.path));
    out.push({
      name: a.fileName,
      relPath: a.name,
      path: a.path,
      root: a.location,
      kind: a.kind,
      sizeBytes: a.sizeBytes,
    });
  }

  const skipDirs = new Set([".git", "node_modules", "build", "dist", ".next", "__pycache__", ".venv", "venv"]);
  const walk = (rootDir, rootName, curDir, depth) => {
    if (depth > 4 || out.length >= 160) return;
    let entries;
    try { entries = fs.readdirSync(curDir, { withFileTypes: true }); } catch { return; }
    for (const e of entries) {
      if (out.length >= 160) return;
      if (e.name.startsWith(".") && e.name !== ".agents") continue;
      if (e.isDirectory()) {
        if (!skipDirs.has(e.name)) walk(rootDir, rootName, path.join(curDir, e.name), depth + 1);
      } else if (e.isFile()) {
        const full = path.resolve(path.join(curDir, e.name));
        if (seen.has(full)) continue;
        const ext = path.extname(e.name).toLowerCase();
        if (!IMAGE_EXTS.has(ext) && !PREVIEWABLE_DOC_EXTS.has(ext) && !TEXT_EXTS.has(ext)) continue;
        const rel = path.relative(rootDir, full).replace(/\\/g, "/");
        if (q && !rel.toLowerCase().includes(q) && !e.name.toLowerCase().includes(q)) continue;
        seen.add(full);
        try {
          const st = fs.statSync(full);
          out.push({
            name: e.name,
            relPath: rel,
            path: full,
            root: rootName,
            kind: IMAGE_EXTS.has(ext) ? "image" : (ext === ".pdf" ? "pdf" : "file"),
            sizeBytes: st.size,
          });
        } catch {}
      }
    }
  };

  for (const ws of workspaces) {
    walk(ws, path.basename(ws), ws, 0);
  }
  return { workspaces, files: out };
}

async function inspectGitWorkspace(convId) {
  const parsed = parseTranscriptFull(convId, -1, "RUN_STATE_IDLE");
  const workspaces = inferWorkspaceRoots(convId, parsed.referencedPaths);
  const results = [];

  for (const ws of workspaces) {
    if (!fs.existsSync(path.join(ws, ".git"))) continue;
    try {
      const { stdout: statusOut } = await execFileAsync("git", ["-C", ws, "status", "--short"], { timeout: 5000 });
      const { stdout: branchOut } = await execFileAsync("git", ["-C", ws, "rev-parse", "--abbrev-ref", "HEAD"], { timeout: 5000 });
      const { stdout: diffStat } = await execFileAsync("git", ["-C", ws, "diff", "--numstat"], { timeout: 5000 });
      const files = [];
      const statMap = new Map();
      for (const l of String(diffStat || "").split(/\r?\n/)) {
        const parts = l.split("\t");
        if (parts.length >= 3) {
          statMap.set(parts[2].trim(), {
            added: Number(parts[0]) || 0,
            removed: Number(parts[1]) || 0,
          });
        }
      }
      for (const l of String(statusOut || "").split(/\r?\n/)) {
        if (!l.trim()) continue;
        const code = l.slice(0, 2).trim();
        const fileRel = l.slice(3).trim();
        const full = path.join(ws, fileRel);
        let diff = "";
        try {
          const { stdout: fdiff } = await execFileAsync("git", ["-C", ws, "diff", "--", fileRel], { timeout: 5000 });
          diff = String(fdiff || "").slice(0, 5000);
        } catch {}
        const st = statMap.get(fileRel) || { added: 0, removed: 0 };
        files.push({
          status: code || "M",
          name: path.basename(fileRel),
          path: full,
          relPath: fileRel,
          added: st.added,
          removed: st.removed,
          diff,
        });
      }
      results.push({
        workspace: ws,
        workspaceName: path.basename(ws),
        branch: String(branchOut || "").trim(),
        files,
      });
    } catch {}
  }
  return results;
}

const usageCache = new Map();
function computeUsageSummary(conversations = []) {
  const now = Date.now();
  if (usageMemo.data && now - usageMemo.ts < 4000) {
    return usageMemo.data;
  }
  const cutoff5h = now - 5 * 3600 * 1000;
  const cutoff7d = now - 7 * 24 * 3600 * 1000;

  const emptyBucket = () => ({
    inputTokens: 0,
    outputTokens: 0,
    cacheReadTokens: 0,
    totalTokens: 0,
    turns: 0,
    responses: 0,
    byModel: {},
  });

  const w5h = emptyBucket();
  const w7d = emptyBucket();
  const allTime = emptyBucket();

  const addToBucket = (b, modelFam, inTok, outTok, cacheTok, isTurn) => {
    b.inputTokens += inTok;
    b.outputTokens += outTok;
    b.cacheReadTokens += cacheTok;
    b.totalTokens += inTok + outTok;
    b.responses += 1;
    if (isTurn) b.turns += 1;
    const prev = b.byModel[modelFam] || { model: modelFam, inputTokens: 0, outputTokens: 0, cacheReadTokens: 0, totalTokens: 0, responses: 0 };
    prev.inputTokens += inTok;
    prev.outputTokens += outTok;
    prev.cacheReadTokens += cacheTok;
    prev.totalTokens += inTok + outTok;
    prev.responses += 1;
    b.byModel[modelFam] = prev;
  };

  let scannedConvs = 0;
  try {
    const dirs = fs.readdirSync(BRAIN_ROOT, { withFileTypes: true });
    for (const d of dirs) {
      if (!d.isDirectory() || d.name.startsWith("_")) continue;
      const logPath = path.join(BRAIN_ROOT, d.name, ".system_generated", "logs", "transcript.jsonl");
      if (!fs.existsSync(logPath)) continue;
      let st;
      try { st = fs.statSync(logPath); } catch { continue; }
      scannedConvs++;

      let events = null;
      const cached = usageCache.get(logPath);
      if (cached && cached.mtimeMs === st.mtimeMs && cached.size === st.size) {
        events = cached.events;
      } else {
        events = [];
        try {
          const raw = fs.readFileSync(logPath, "utf8");
          for (const line of raw.split(/\r?\n/)) {
            if (!line) continue;
            try {
              const row = JSON.parse(line);
              if (row.type === "USER_INPUT") {
                events.push({ ts: Date.parse(row.created_at || "") || st.mtimeMs, user: true });
              } else if (row.type === "PLANNER_RESPONSE") {
                const inTok = Number(row.input_tokens || 0);
                const outTok = Number(row.output_tokens || 0);
                const cacheTok = Number(row.cache_read_tokens || 0);
                if (inTok + outTok + cacheTok > 0) {
                  events.push({
                    ts: Date.parse(row.created_at || "") || st.mtimeMs,
                    model: modelFamilyLabel(row.model || ""),
                    inTok,
                    outTok,
                    cacheTok,
                  });
                }
              }
            } catch {}
          }
          usageCache.set(logPath, { mtimeMs: st.mtimeMs, size: st.size, events });
        } catch {}
      }

      for (const ev of events) {
        if (ev.user) {
          allTime.turns += 1;
          if (ev.ts >= cutoff7d) w7d.turns += 1;
          if (ev.ts >= cutoff5h) w5h.turns += 1;
        } else {
          addToBucket(allTime, ev.model, ev.inTok, ev.outTok, ev.cacheTok, false);
          if (ev.ts >= cutoff7d) addToBucket(w7d, ev.model, ev.inTok, ev.outTok, ev.cacheTok, false);
          if (ev.ts >= cutoff5h) addToBucket(w5h, ev.model, ev.inTok, ev.outTok, ev.cacheTok, false);
        }
      }
    }
  } catch {}

  const cliEvents = acpManager.getCliUsageEvents();
  for (const ev of cliEvents) {
    const model = modelFamilyLabel(ev.model || "agy-cli");
    const inTok = Number(ev.inputTokens || 0);
    const outTok = Number(ev.outputTokens || 0);
    const cacheTok = Number(ev.cacheReadTokens || 0);
    addToBucket(allTime, model, inTok, outTok, cacheTok, true);
    if (ev.ts >= cutoff7d) addToBucket(w7d, model, inTok, outTok, cacheTok, true);
    if (ev.ts >= cutoff5h) addToBucket(w5h, model, inTok, outTok, cacheTok, true);
  }

  const finalizeBucket = (b) => ({
    ...b,
    byModel: Object.values(b.byModel).sort((a, x) => x.totalTokens - a.totalTokens),
  });

  const runningCount = conversations.filter((c) => c.state && c.state.runState === "RUN_STATE_RUNNING").length
    + acpManager.getStatusSummary().acpActiveCount;
  const out = {
    generatedAt: new Date(now).toISOString(),
    conversationCount: scannedConvs,
    runningCount,
    quotaNote: "Local transcript + CLI token logs (Google consumer OAuth quota % is viewable via /usage in Antigravity).",
    window5h: finalizeBucket(w5h),
    window7d: finalizeBucket(w7d),
    allTime: finalizeBucket(allTime),
  };
  usageMemo = { ts: now, sig: `${scannedConvs}:${cliEvents.length}`, data: out };
  return out;
}

function searchConversationsFullText(conversations, query) {
  const q = String(query || "").trim().toLowerCase();
  if (!q) return [];
  const hits = [];

  for (const c of conversations) {
    const title = (c.annotations && c.annotations.title) || (c.state && c.state.summary) || "";
    const proj = (c.metadata && c.metadata.projectId) || "";
    let matchSource = "";
    let snippet = "";

    if (title.toLowerCase().includes(q)) {
      matchSource = "title";
      snippet = title;
    } else if (proj.toLowerCase().includes(q)) {
      matchSource = "project";
      snippet = proj;
    } else {
      const logPath = path.join(BRAIN_ROOT, c.id, ".system_generated", "logs", "transcript.jsonl");
      if (fs.existsSync(logPath)) {
        try {
          const raw = fs.readFileSync(logPath, "utf8");
          for (const line of raw.split(/\r?\n/)) {
            if (!line) continue;
            let row;
            try { row = JSON.parse(line); } catch { continue; }
            let txt = "";
            if (row.type === "USER_INPUT") txt = extractUserRequest(row.content || "");
            else if (row.type === "PLANNER_RESPONSE" && row.content) txt = String(row.content);
            if (!txt) continue;
            const idx = txt.toLowerCase().indexOf(q);
            if (idx >= 0) {
              matchSource = row.type === "USER_INPUT" ? "prompt" : "reply";
              const start = Math.max(0, idx - 36);
              const end = Math.min(txt.length, idx + q.length + 84);
              snippet = (start > 0 ? "…" : "") + cleanMarkdownSnippet(txt.slice(start, end), 140) + (end < txt.length ? "…" : "");
              break;
            }
          }
        } catch {}
      }
    }

    if (matchSource) {
      hits.push({
        ...c,
        matchSource,
        matchSnippet: snippet,
        telemetry: parseTranscriptQuick(c.id, c.state && c.state.runState),
      });
    }
  }
  return hits;
}

function sendJson(res, status, data) {
  const payload = JSON.stringify(data);
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(payload),
    "Cache-Control": "no-store",
  });
  res.end(payload);
}

function readJsonBody(req, maxBytes = 16 * 1024 * 1024) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on("data", (chunk) => {
      size += chunk.length;
      if (size > maxBytes) {
        reject(new Error("Request body too large"));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      const text = Buffer.concat(chunks).toString("utf8").trim();
      if (!text) return resolve({});
      try { resolve(JSON.parse(text)); }
      catch { reject(new Error("Invalid JSON body")); }
    });
    req.on("error", reject);
  });
}

function isAuthorized(req) {
  const auth = req.headers["authorization"] || "";
  if (!auth.startsWith("Bearer ")) return false;
  const given = auth.slice(7).trim();
  const a = Buffer.from(given, "utf8");
  const b = Buffer.from(config.token, "utf8");
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

function handleUpload(convId, body) {
  const rawName = path.basename(String(body.filename || "attachment.png")).replace(/[^a-zA-Z0-9._-]/g, "_");
  const b64 = String(body.base64Data || "").replace(/^data:[^;]+;base64,/, "");
  if (!b64) throw new Error("base64Data is required");
  const buf = Buffer.from(b64, "base64");
  if (buf.length > 12 * 1024 * 1024) throw new Error("File too large (max 12 MB)");
  const dir = convId
    ? path.join(BRAIN_ROOT, convId, "scratch", "uploads")
    : path.join(BRAIN_ROOT, "_mobile_uploads");
  fs.mkdirSync(dir, { recursive: true });
  const finalName = `${Date.now()}_${rawName}`;
  const fullPath = path.join(dir, finalName);
  fs.writeFileSync(fullPath, buf);
  const ext = path.extname(finalName).toLowerCase();
  return {
    name: rawName,
    savedName: finalName,
    path: fullPath,
    mimeType: String(body.mimeType || MIME_BY_EXT[ext] || "application/octet-stream"),
    sizeBytes: buf.length,
    urlPath: `/api/conversations/${encodeURIComponent(convId || "_mobile_uploads")}/file?path=${encodeURIComponent(fullPath)}&raw=1`,
  };
}

function formatAttachmentsPrompt(attachments) {
  if (!Array.isArray(attachments) || !attachments.length) return "";
  const lines = ["Attached files from mobile:"];
  for (const a of attachments) {
    if (a && a.path) {
      lines.push(`- ${a.name || path.basename(a.path)}: ${a.path}`);
    }
  }
  lines.push("(Use read_file on attached paths if you need to inspect images or files.)");
  return "\n\n" + lines.join("\n");
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url || "/", `http://127.0.0.1:${config.port}`);
    const pathname = url.pathname;

    if (req.method === "GET" && pathname === "/health") {
      return sendJson(res, 200, {
        ok: true,
        bridge: "antigravity-native",
        lsConnected: Boolean(lsEnv.lsAddress && lsEnv.csrfToken),
        ...acpManager.getStatusSummary(),
        ts: new Date().toISOString(),
      });
    }

    if (pathname.startsWith("/api/") && !isAuthorized(req)) {
      return sendJson(res, 401, { error: "Unauthorized" });
    }

    if (req.method === "GET" && pathname === "/api/conversations") {
      const includeArchived = url.searchParams.get("includeArchived") === "true";
      const pageSize = Math.min(100, Math.max(1, Number(url.searchParams.get("pageSize") || 40)));
      const data = await callConversationService("ListConversations", { pageSize, includeArchived });
      const convs = Array.isArray(data.conversations) ? data.conversations : [];
      const enriched = convs.map((c) => ({
        ...c,
        source: "desktop",
        telemetry: parseTranscriptQuick(c.id, c.state && c.state.runState),
      }));
      const acpItems = acpManager.listConversationsAsBridgeItems(includeArchived);
      return sendJson(res, 200, { conversations: [...acpItems, ...enriched], nextPageToken: data.nextPageToken || "" });
    }

    if (req.method === "GET" && pathname === "/api/search") {
      const q = url.searchParams.get("q") || "";
      const data = await callConversationService("ListConversations", { pageSize: 80, includeArchived: true });
      const convs = Array.isArray(data.conversations) ? data.conversations : [];
      const results = searchConversationsFullText(convs, q);
      return sendJson(res, 200, { results });
    }

    if (req.method === "GET" && pathname === "/api/usage") {
      let convs = [];
      try {
        const data = await callConversationService("ListConversations", { pageSize: 100, includeArchived: false });
        convs = Array.isArray(data.conversations) ? data.conversations : [];
      } catch {}
      return sendJson(res, 200, computeUsageSummary(convs));
    }

    if (req.method === "POST" && pathname === "/api/uploads") {
      const body = await readJsonBody(req);
      return sendJson(res, 200, handleUpload("", body));
    }

    if (req.method === "POST" && pathname === "/api/conversations") {
      const body = await readJsonBody(req);
      const promptText = String(body.prompt || "").trim();
      if (!promptText) return sendJson(res, 400, { error: "prompt is required" });
      const fullPrompt = promptText + formatAttachmentsPrompt(body.attachments);
      if (String(body.mode || "").toLowerCase() === "acp") {
        let cwd = SCRATCH_ROOT;
        if (body.projectId && body.projectId !== "outside-of-project") {
          const cand = path.join(SCRATCH_ROOT, String(body.projectId));
          if (fs.existsSync(cand) && fs.statSync(cand).isDirectory()) cwd = cand;
        }
        const acpRes = await acpManager.createSession({
          cwd,
          title: body.title,
          prompt: fullPrompt,
          model: body.model || "orchestrator",
        });
        return sendJson(res, 200, acpRes);
      }
      const payload = {
        model: resolveModelParam(body.model || "pro"),
        prompt: [{ text: fullPrompt }],
      };
      if (body.title && String(body.title).trim()) payload.title = String(body.title).trim();
      if (body.projectId && String(body.projectId).trim()) payload.projectId = String(body.projectId).trim();
      if (Array.isArray(body.tags) && body.tags.length) payload.tags = body.tags;
      const data = await createConversationWithFallback(payload);
      return sendJson(res, 200, data);
    }

    if (req.method === "POST" && pathname === "/api/btw") {
      const body = await readJsonBody(req);
      const resBtw = await acpManager.runHeadlessBtw({
        question: body.question || body.prompt || "",
        contextSummary: "",
        cwd: SCRATCH_ROOT,
      });
      return sendJson(res, 200, resBtw);
    }

    const uploadMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/upload$/);
    if (req.method === "POST" && uploadMatch) {
      const id = decodeURIComponent(uploadMatch[1]);
      const body = await readJsonBody(req);
      return sendJson(res, 200, handleUpload(id, body));
    }

    const transcriptMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/transcript$/);
    if (req.method === "GET" && transcriptMatch) {
      const id = decodeURIComponent(transcriptMatch[1]);
      if (id.startsWith("acp:")) {
        return sendJson(res, 200, acpManager.getTranscriptPayload(id));
      }
      const afterStep = Number(url.searchParams.get("afterStep") ?? -1);
      const [convData, subResp] = await Promise.all([
        callConversationService("GetConversation", { conversationId: id }),
        callConversationService("ListConversations", {
          parentConversationId: id,
          pageSize: 30,
          includeArchived: true,
        }).catch(() => ({ conversations: [] })),
      ]);
      const conv = convData.conversation || convData;
      if (conv && typeof conv === "object") conv.source = "desktop";
      const runState = (conv && conv.state && conv.state.runState) || "RUN_STATE_IDLE";
      const parsed = parseTranscriptFull(id, Number.isFinite(afterStep) ? afterStep : -1, runState);

      try {
        const childConvs = Array.isArray(subResp && subResp.conversations) ? subResp.conversations : [];
        const byId = new Map(parsed.subagents.map((s) => [s.id, s]));
        for (const sc of childConvs) {
          const quick = parseTranscriptQuick(sc.id, sc.state && sc.state.runState);
          const existing = byId.get(sc.id);
          byId.set(sc.id, {
            id: sc.id,
            role: (existing && existing.role) || (sc.annotations && sc.annotations.title) || (sc.state && sc.state.summary) || sc.id.slice(0, 8),
            status: quick.statusLabel,
            derivedState: quick.derivedState,
            focus: quick.currentFocus || quick.lastReplySnippet,
            stepCount: quick.stepCount,
            updateTime: (sc.state && sc.state.updateTime) || "",
          });
        }
        parsed.subagents = Array.from(byId.values());
      } catch {}

      delete parsed.referencedPaths;
      return sendJson(res, 200, {
        conversation: conv,
        pendingPermissions: [],
        ...parsed,
      });
    }

    const fileMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/file$/);
    if (req.method === "GET" && fileMatch) {
      const id = decodeURIComponent(fileMatch[1]);
      const reqPath = url.searchParams.get("path") || "";
      const rawMode = url.searchParams.get("raw") === "1";
      if (!reqPath) return sendJson(res, 400, { error: "path query parameter is required" });

      let candidate = fileUriToLocalPath(reqPath);
      if (!path.isAbsolute(candidate)) {
        candidate = path.join(BRAIN_ROOT, id, candidate);
      }
      const parsed = id === "_mobile_uploads" ? { referencedPaths: [] } : parseTranscriptFull(id, -1, "RUN_STATE_IDLE");
      if (!isPathAllowedForConv(id, candidate, parsed.referencedPaths)) {
        return sendJson(res, 403, { error: "Access denied for path outside conversation scope" });
      }
      const resolved = path.resolve(candidate);
      if (!fs.existsSync(resolved) || !fs.statSync(resolved).isFile()) {
        return sendJson(res, 404, { error: "File not found" });
      }

      const st = fs.statSync(resolved);
      const ext = path.extname(resolved).toLowerCase();
      const mimeType = MIME_BY_EXT[ext] || "application/octet-stream";

      if (rawMode) {
        const bytes = fs.readFileSync(resolved);
        res.writeHead(200, {
          "Content-Type": mimeType,
          "Content-Length": bytes.length,
          "Cache-Control": "private, max-age=120",
        });
        return res.end(bytes);
      }

      const isImage = IMAGE_EXTS.has(ext) || ext === ".svg";
      const isPdf = ext === ".pdf";
      if (isImage || isPdf) {
        return sendJson(res, 200, {
          name: path.basename(resolved),
          path: resolved,
          mimeType,
          sizeBytes: st.size,
          isImage,
          isPdf,
          isBinary: true,
          urlPath: `/api/conversations/${encodeURIComponent(id)}/file?path=${encodeURIComponent(resolved)}&raw=1`,
          content: "",
        });
      }

      const maxBytes = 512 * 1024;
      const fd = fs.openSync(resolved, "r");
      const toRead = Math.min(st.size, maxBytes);
      const buf = Buffer.alloc(toRead);
      fs.readSync(fd, buf, 0, toRead, 0);
      fs.closeSync(fd);
      const text = buf.toString("utf8");
      return sendJson(res, 200, {
        name: path.basename(resolved),
        path: resolved,
        mimeType,
        sizeBytes: st.size,
        isImage: false,
        isPdf: false,
        isBinary: false,
        truncated: st.size > maxBytes,
        content: text,
      });
    }

    const filesListMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/files$/);
    if (req.method === "GET" && filesListMatch) {
      const id = decodeURIComponent(filesListMatch[1]);
      const q = url.searchParams.get("q") || "";
      return sendJson(res, 200, listWorkspaceFiles(id, q));
    }

    const gitMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/git$/);
    if (req.method === "GET" && gitMatch) {
      const id = decodeURIComponent(gitMatch[1]);
      const repos = await inspectGitWorkspace(id);
      return sendJson(res, 200, { repos });
    }

    const subagentsMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/subagents$/);
    if (req.method === "GET" && subagentsMatch) {
      const id = decodeURIComponent(subagentsMatch[1]);
      const subResp = await callConversationService("ListConversations", {
        parentConversationId: id,
        pageSize: 40,
        includeArchived: true,
      });
      const convs = Array.isArray(subResp.conversations) ? subResp.conversations : [];
      const enriched = convs.map((c) => ({
        ...c,
        telemetry: parseTranscriptQuick(c.id, c.state && c.state.runState),
      }));
      return sendJson(res, 200, { subagents: enriched });
    }

    const artifactMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/artifacts\/([^/]+)$/);
    if (req.method === "GET" && artifactMatch) {
      const id = decodeURIComponent(artifactMatch[1]);
      const rawRel = decodeURIComponent(artifactMatch[2]).replace(/\\/g, "/");
      if (!rawRel || rawRel.includes("..")) {
        return sendJson(res, 400, { error: "Invalid artifact filename" });
      }
      const fullPath = path.resolve(path.join(BRAIN_ROOT, id, rawRel));
      const convRoot = path.resolve(path.join(BRAIN_ROOT, id));
      if (!fullPath.startsWith(convRoot + path.sep) || !fs.existsSync(fullPath)) {
        return sendJson(res, 404, { error: "Artifact not found" });
      }
      const ext = path.extname(fullPath).toLowerCase();
      if (IMAGE_EXTS.has(ext) || ext === ".pdf") {
        return sendJson(res, 200, {
          name: path.basename(fullPath),
          path: fullPath,
          isImage: IMAGE_EXTS.has(ext),
          isPdf: ext === ".pdf",
          urlPath: `/api/conversations/${encodeURIComponent(id)}/file?path=${encodeURIComponent(fullPath)}&raw=1`,
          content: "",
        });
      }
      const content = fs.readFileSync(fullPath, "utf8");
      return sendJson(res, 200, { name: rawRel, path: fullPath, content });
    }

    const permMatch = pathname.match(/^\/api\/(?:conversations|acp\/sessions)\/([^/]+)\/permission$/);
    if (req.method === "POST" && permMatch) {
      const id = decodeURIComponent(permMatch[1]);
      const body = await readJsonBody(req);
      return sendJson(res, 200, acpManager.resolvePermission(id, body.requestId, body));
    }

    const btwMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/btw$/);
    if (req.method === "POST" && btwMatch) {
      const id = decodeURIComponent(btwMatch[1]);
      const body = await readJsonBody(req);
      let contextSummary = "";
      let cwd = SCRATCH_ROOT;
      if (id.startsWith("acp:")) {
        try {
          const payload = acpManager.getTranscriptPayload(id);
          const c = payload.conversation;
          const title = (c && c.annotations && c.annotations.title) || id;
          const snip = (c && c.telemetry && c.telemetry.lastReplySnippet) || "";
          contextSummary = `Title: ${title}${snip ? "\nLatest reply: " + snip : ""}`;
        } catch {}
      } else {
        try {
          const convResp = await callConversationService("GetConversation", { conversationId: id });
          const conv = convResp.conversation || convResp;
          const quick = parseTranscriptQuick(id, conv && conv.state && conv.state.runState);
          const title = (conv && conv.annotations && conv.annotations.title) || (conv && conv.state && conv.state.summary) || id;
          const proj = (conv && conv.metadata && conv.metadata.projectId) || "";
          if (proj && proj !== "outside-of-project") {
            const cand = path.join(SCRATCH_ROOT, proj);
            if (fs.existsSync(cand) && fs.statSync(cand).isDirectory()) cwd = cand;
          }
          contextSummary = `Title: ${title}${quick.lastReplySnippet ? "\nLatest reply: " + quick.lastReplySnippet : ""}`;
        } catch {}
      }
      const resBtw = await acpManager.runHeadlessBtw({
        question: body.question || body.prompt || "",
        contextSummary,
        cwd,
      });
      return sendJson(res, 200, resBtw);
    }

    const msgMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/message$/);
    if (req.method === "POST" && msgMatch) {
      const id = decodeURIComponent(msgMatch[1]);
      const body = await readJsonBody(req);
      const promptText = String(body.prompt || "").trim();
      if (!promptText) return sendJson(res, 400, { error: "prompt is required" });
      if (id.startsWith("acp:")) {
        const result = await acpManager.sendPrompt(id, promptText + formatAttachmentsPrompt(body.attachments));
        return sendJson(res, 200, result);
      }
      const fullPrompt = "[MOBILE_USER] " + promptText + formatAttachmentsPrompt(body.attachments);
      const result = await runAgentApi(["send-message", id, fullPrompt]);
      return sendJson(res, 200, { ok: true, conversationId: id, result });
    }

    const stopMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/stop$/);
    if (req.method === "POST" && stopMatch) {
      const id = decodeURIComponent(stopMatch[1]);
      if (id.startsWith("acp:")) {
        const result = await acpManager.cancelSession(id);
        return sendJson(res, 200, result);
      }
      const result = await runAgentApi([
        "send-message",
        "--title=Stop request",
        id,
        "[MOBILE_STOP] STOP IMMEDIATELY: Cancel your current task, cancel any active goal, and yield back to the user now without taking further actions.",
      ]);
      return sendJson(res, 200, { ok: true, conversationId: id, mode: "stop_signal_sent", result });
    }

    const followupMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/followup$/);
    if (req.method === "POST" && followupMatch) {
      const id = decodeURIComponent(followupMatch[1]);
      const body = await readJsonBody(req);
      const promptText = String(body.prompt || "").trim();
      if (!promptText) return sendJson(res, 400, { error: "prompt is required" });

      const convResp = await callConversationService("GetConversation", { conversationId: id });
      const conv = convResp.conversation || convResp;
      const quick = parseTranscriptQuick(id, conv.state && conv.state.runState);
      const title = (conv.annotations && conv.annotations.title) || (conv.state && conv.state.summary) || id;
      const projectId = (conv.metadata && conv.metadata.projectId) || "";

      const handoff = [
        `Continuing from conversation "${title}" (${id}).`,
        quick.lastReplySnippet ? `Previous context: ${quick.lastReplySnippet}` : "",
        `Transcript path: ${path.join(BRAIN_ROOT, id, ".system_generated", "logs", "transcript.jsonl")}`,
        "",
        `User follow-up: ${promptText}${formatAttachmentsPrompt(body.attachments)}`,
      ].filter(Boolean).join("\n");

      const createPayload = {
        title: `${title} · Follow-up`.slice(0, 72),
        model: resolveModelParam(body.model || "pro"),
        tags: ["mobile-followup"],
        prompt: [{ text: handoff }],
      };
      if (projectId && projectId !== "outside-of-project") {
        createPayload.projectId = projectId;
      }
      const created = await createConversationWithFallback(createPayload);
      return sendJson(res, 200, created);
    }

    const convMatch = pathname.match(/^\/api\/conversations\/([^/]+)$/);
    if (convMatch && req.method === "PATCH") {
      const id = decodeURIComponent(convMatch[1]);
      const body = await readJsonBody(req);
      const annotations = {};
      if (typeof body.title === "string") annotations.title = body.title;
      if (typeof body.pinned === "boolean") annotations.pinned = body.pinned;
      if (typeof body.starred === "boolean") annotations.starred = body.starred;
      if (typeof body.archived === "boolean") annotations.archived = body.archived;
      if (Array.isArray(body.tags)) annotations.tags = body.tags;
      if (id.startsWith("acp:")) {
        return sendJson(res, 200, acpManager.updateAnnotations(id, annotations));
      }
      const updated = await callConversationService("UpdateConversation", { conversationId: id, annotations });
      return sendJson(res, 200, updated);
    }

    if (convMatch && req.method === "DELETE") {
      const id = decodeURIComponent(convMatch[1]);
      if (id.startsWith("acp:")) {
        return sendJson(res, 200, acpManager.deleteSession(id));
      }
      const deleted = await callConversationService("DeleteConversation", { conversationId: id });
      return sendJson(res, 200, deleted);
    }

    sendJson(res, 404, { error: "Not found" });
  } catch (err) {
    sendJson(res, 500, { error: err && err.message ? err.message : String(err) });
  }
});

server.listen(config.port, "0.0.0.0", () => {
  console.log(`Antigravity Native Bridge listening on http://0.0.0.0:${config.port}`);
  console.log(`LAN: http://${config.lanHost}:${config.port} | Tailscale: http://${config.tailscaleHost}:${config.port}`);
  console.log(`LS connected: ${Boolean(lsEnv.lsAddress && lsEnv.csrfToken)}`);
});
