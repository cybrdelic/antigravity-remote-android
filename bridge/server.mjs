import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import crypto from "node:crypto";
import zlib from "node:zlib";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { fileURLToPath } from "node:url";
import { antigravityRead, claimAntigravityBankedReset, codexRead, createUsageService, readClaudeAccountMeta, readUsageCapture, resolveCodexExecutable } from "./provider-usage.mjs";
import { aggregateAllProvidersUsage, modelFamilyLabel } from "./usage-aggregator.mjs";
import { ProviderHistory } from "./provider-history.mjs";
import { NativeProviderHistory, codexStdio, loadClaudeDiscovery } from "./native-provider-history.mjs";
import { createProviderModelService, readCodexModels, readLocalClaudeModelCatalogue } from "./provider-models.mjs";
import { ProviderAnnotations } from "./provider-annotations.mjs";
import { CodexManager } from "./codex-manager.mjs";
import { ClaudeManager } from "./claude-manager.mjs";
import { AcpManager } from "./acp-manager.mjs";
import { MessageQueueManager } from "./message-queue.mjs";
import { executeGitAction, inspectGitRepos } from "./git-workspace.mjs";
import { buildHandoffPrompt, buildSseHub, cleanTitle, listProviderCommands, parseTaskLogTail } from "./conversation-tools.mjs";

import { createChatFeedCache } from "./chat-feed-cache.mjs";
import { createLocalGeminiFeed } from "./local-antigravity-feed.mjs";
import { createFeedCoordinator, detectRunningDesktopBackgroundTasks, enrichDesktopConversations } from "./feed-progress.mjs";
import {
  buildGeminiModelCandidates,
  buildModelPlaceholderMap,
  isLsConnectionError,
  normalizeDesktopConversation,
  readDesktopLogIncremental,
  readLiveLsEnv,
  resolveAgentApiCommand,
} from "./gemini-helpers.mjs";

const execFileAsync = promisify(execFile);
const readChatFeed = createChatFeedCache();
const acpManager = new AcpManager();
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const HOME_DIR = os.homedir();
const CONFIG_PATH = path.join(__dirname, "bridge-config.json");
const LS_ENV_PATH = path.join(__dirname, "ls-env.json");
const BRAIN_ROOT = process.env.ANTIGRAVITY_BRAIN_ROOT || path.join(HOME_DIR, ".gemini", "antigravity", "brain");
const localGeminiHistory = createLocalGeminiFeed({brainRoot:BRAIN_ROOT, annotationsRoot:path.join(path.dirname(BRAIN_ROOT),"annotations"),conversationsRoot:path.join(path.dirname(BRAIN_ROOT),"conversations")});
const SCRATCH_ROOT = process.env.ANTIGRAVITY_SCRATCH_ROOT || path.join(HOME_DIR, ".gemini", "antigravity", "scratch");
const AGENTAPI_BAT = process.env.ANTIGRAVITY_AGENTAPI_BAT || path.join(HOME_DIR, ".gemini", "antigravity", "bin", "agentapi.bat");

const artifactCache = new Map();
const quickCache = new Map();
const transcriptCache = new Map();
const logParseCache = new Map();
const desktopConvCache = new Map();
const desktopFeedPreviews = new Map();
let desktopFeedPreviewJob = null;
const DESKTOP_FEED_TAIL_BYTES = 64 * 1024;
let usageMemo = { ts: 0, sig: "", data: null };
let lsModelPlaceholderBySlug = new Map();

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
const VIDEO_EXTS = new Set([".mp4", ".webm", ".mov", ".m4v", ".mkv", ".avi", ".3gp"]);
const AUDIO_EXTS = new Set([".mp3", ".wav", ".m4a", ".ogg", ".oga", ".aac", ".flac", ".opus"]);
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

const THUMB_CACHE_DIR = path.join(os.tmpdir(), "antigravity-video-thumbs");
const thumbInFlight = new Map();

function mediaKindFor(ext, mimeType = "") {
  const lowExt = String(ext || "").toLowerCase();
  const lowMime = String(mimeType || "").toLowerCase();
  if (VIDEO_EXTS.has(lowExt) || lowMime.startsWith("video/")) return "video";
  if (AUDIO_EXTS.has(lowExt) || lowMime.startsWith("audio/")) return "audio";
  if (IMAGE_EXTS.has(lowExt) || lowExt === ".svg" || lowMime.startsWith("image/")) return "image";
  return "";
}

async function getOrCreateVideoThumb(resolvedPath, st) {
  const key = crypto.createHash("sha1")
    .update(`${resolvedPath}|${Math.round(st.mtimeMs)}|${st.size}`)
    .digest("hex")
    .slice(0, 24);
  const target = path.join(THUMB_CACHE_DIR, `${key}.jpg`);
  try {
    if (fs.existsSync(target) && fs.statSync(target).size > 0) {
      return target;
    }
  } catch {}
  if (thumbInFlight.has(key)) {
    return thumbInFlight.get(key);
  }
  const job = (async () => {
    try {
      fs.mkdirSync(THUMB_CACHE_DIR, { recursive: true });
      const runFfmpeg = async (seekSec) => {
        await execFileAsync(
          "ffmpeg",
          ["-y", "-ss", seekSec, "-i", resolvedPath, "-frames:v", "1", "-vf", "scale='min(640,iw)':-2", "-q:v", "5", target],
          { timeout: 9000, windowsHide: true }
        );
      };
      try {
        await runFfmpeg("00:00:00.5");
      } catch {}
      if (!fs.existsSync(target) || fs.statSync(target).size === 0) {
        try {
          await runFfmpeg("00:00:00.0");
        } catch {}
      }
      if (fs.existsSync(target) && fs.statSync(target).size > 0) {
        return target;
      }
    } catch {}
    return "";
  })().finally(() => {
    thumbInFlight.delete(key);
  });
  thumbInFlight.set(key, job);
  return job;
}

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

function getLiveLsEnv(force = false) {
  const next = readLiveLsEnv(LS_ENV_PATH, { prevState: lsEnv, force });
  lsEnv = { lsAddress: next.lsAddress, csrfToken: next.csrfToken, mtimeMs: next.mtimeMs };
  return lsEnv;
}

const config = loadOrCreateConfig();
let lsEnv = readLiveLsEnv(LS_ENV_PATH);
const providerHistory = new ProviderHistory(config.providerHistory);
const providerAnnotations = new ProviderAnnotations();
const nativeHistoryConfig = config.providerHistory?.native || {};
const nativeSetupErrors = [];
let nativeCodex, nativeClaude, catalogCodex;
if (nativeHistoryConfig.codexExecutable) {
  try {
    nativeCodex = codexStdio(nativeHistoryConfig.codexExecutable);
    catalogCodex = () => readCodexModels({ exe: nativeHistoryConfig.codexExecutable });
  } catch { nativeSetupErrors.push("Codex: native history executable configuration is invalid"); }
}
if (nativeHistoryConfig.claudeEnabled === true) {
  try { nativeClaude = await loadClaudeDiscovery(); }
  catch { nativeSetupErrors.push("Claude Code: compatible Agent SDK not installed for bridge"); }
}
const messageQueue = new MessageQueueManager();
const queueDrainCooldown = new Map();
const sseHub = buildSseHub({ heartbeatMs: 12000, coalesceMs: 200 });
const feedCoordinator = createFeedCoordinator({
  readChatFeed,
  sseHub,
  desktopFeedPreviews,
  quickCache,
});

function handleBridgeEvent(ev) {
  feedCoordinator.handleBridgeEvent(ev);
}

feedCoordinator.watchDirectory({
  dir: BRAIN_ROOT,
  scopePrefix: "desktop:",
  emitTranscriptDirty: true,
  delayMs: 180,
  shouldInvalidateFeed: (convId) => Boolean(convId),
  extractConvId: (rel) => {
    const convId = rel.split("/")[0] || "";
    return (!convId || convId.startsWith("_") || convId.startsWith(".")) ? "" : convId;
  },
});

feedCoordinator.watchDirectory({
  dir: path.join(HOME_DIR, ".claude", "projects"),
  scopePrefix: "claude:",
  emitTranscriptDirty: false,
  delayMs: 320,
});

feedCoordinator.watchDirectory({
  dir: path.join(HOME_DIR, ".codex", "sessions"),
  scopePrefix: "codex:",
  emitTranscriptDirty: false,
  delayMs: 320,
});

const codexManager = new CodexManager({
  exe: nativeHistoryConfig.codexExecutable || "",
  annotations: providerAnnotations,
  onTurnCompleted: (convId) => scheduleQueueDrain(convId, 200),
  onEvent: handleBridgeEvent,
});
const claudeManager = new ClaudeManager({
  executable: nativeHistoryConfig.claudeEnabled === true ? (nativeHistoryConfig.claudeExecutable || "") : "",
  annotations: providerAnnotations,
  onTurnCompleted: (convId) => scheduleQueueDrain(convId, 200),
  onEvent: handleBridgeEvent,
});

async function dispatchMessageToConversation(id, {
  prompt = "",
  attachments = [],
  model = "",
  effort = "",
  reasoningEffort = "",
  approvalMode = "",
  mode = "send",
} = {}) {
  const promptText = String(prompt || "").trim();
  const split = splitAttachmentInputs(attachments);
  if (!promptText && !split.allPaths.length) {
    throw Object.assign(new Error("prompt is required"), { statusCode: 400 });
  }
  const resolvedEffort = effort || reasoningEffort || "";

  if (isNativeCodexId(id)) {
    if (!codexManager.isConfigured()) throw Object.assign(new Error("Codex runtime disabled."), { statusCode: 405 });
    const fullText = promptText + formatAttachmentsPrompt(split.codexPromptFiles);
    return codexManager.sendMessage(id, {
      text: fullText,
      model,
      reasoningEffort: resolvedEffort,
      approvalMode,
      images: split.codexImages,
      mode: mode || "send",
    });
  }
  if (isNativeClaudeId(id)) {
    if (!claudeManager.isConfigured()) throw Object.assign(new Error("Claude Code runtime disabled."), { statusCode: 405 });
    const fullText = promptText + formatAttachmentsPrompt(split.claudePromptFiles);
    return claudeManager.sendMessage(id, {
      text: fullText,
      model,
      reasoningEffort: resolvedEffort,
      approvalMode,
      images: split.claudeImages,
    });
  }
  if (id.startsWith("acp:")) {
    return acpManager.sendPrompt(id, promptText + formatAttachmentsPrompt(attachments), { model });
  }
  const fullPrompt = "[MOBILE_USER] " + promptText + formatAttachmentsPrompt(attachments);
  const result = await runAgentApi(["send-message", id, fullPrompt]);
  return { ok: true, conversationId: id, result };
}

async function isConversationReadyForQueue(id) {
  if (!id || isStaticSnapshotProviderId(id)) return false;
  const cooldownUntil = queueDrainCooldown.get(id) || 0;
  if (Date.now() < cooldownUntil) return false;

  if (isNativeCodexId(id)) {
    if (!codexManager.isConfigured()) return false;
    const rawId = codexManager.rawByConvId.get(id);
    const live = rawId ? codexManager.liveByRawId.get(rawId) : null;
    if (live?.running || (live?.pendingPermissions?.size || 0) > 0) return false;
    const tr = await codexManager.getTranscriptPayload(id, { limit: 6 }).catch(() => null);
    if (!tr) return false;
    return !tr.isWorking
      && !(tr.pendingPermissions?.length)
      && tr.derivedState !== "running"
      && tr.derivedState !== "waiting_permission"
      && tr.derivedState !== "waiting_question";
  }

  if (isNativeClaudeId(id)) {
    if (!claudeManager.isConfigured()) return false;
    const rawId = claudeManager.rawByConvId.get(id);
    const live = rawId ? claudeManager.liveByRawId.get(rawId) : null;
    if (live?.running || (live?.pendingPermissions?.size || 0) > 0) return false;
    const tr = await claudeManager.getTranscriptPayload(id, { limit: 12 }).catch(() => null);
    if (!tr) return false;
    return !tr.isWorking
      && !(tr.pendingPermissions?.length)
      && tr.derivedState !== "running"
      && tr.derivedState !== "waiting_permission"
      && tr.derivedState !== "waiting_question";
  }

  if (id.startsWith("acp:")) {
    const s = acpManager.sessions.get(id);
    return Boolean(s && !s.running);
  }

  const convData = await callConversationService("GetConversation", { conversationId: id }).catch(() => null);
  const conv = convData?.conversation || convData;
  const runState = conv?.state?.runState || "";
  if (runState !== "RUN_STATE_IDLE") return false;
  const quick = parseTranscriptQuick(id, runState);
  return !quick.isWorking
    && quick.derivedState !== "running"
    && quick.derivedState !== "stopping"
    && quick.derivedState !== "waiting_input";
}

async function drainConversationQueue(id) {
  if (!id || messageQueue.isDispatching(id)) return false;
  const cur = messageQueue.getQueue(id);
  if (cur.paused || !cur.items.length) return false;
  if (!(await isConversationReadyForQueue(id))) return false;

  const item = messageQueue.popItem(id);
  if (!item) return false;
  messageQueue.markDispatching(id, true);
  try {
    queueDrainCooldown.set(id, Date.now() + 3500);
    await dispatchMessageToConversation(id, {
      prompt: item.text,
      attachments: item.attachments,
      model: item.model,
      effort: item.effort,
      approvalMode: item.approvalMode,
      mode: item.mode || "send",
    });
    feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
    return true;
  } catch (err) {
    if (err?.statusCode !== 404 && err?.statusCode !== 405 && err?.statusCode !== 400) {
      messageQueue.requeueFront(id, item);
      messageQueue.setPaused(id, true);
    }
    feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
    return false;
  } finally {
    messageQueue.markDispatching(id, false);
  }
}

function scheduleQueueDrain(convId, delayMs = 200) {
  const timer = setTimeout(() => {
    drainConversationQueue(convId).catch(() => {});
  }, delayMs);
  if (typeof timer.unref === "function") timer.unref();
}

const queueWatcherTimer = setInterval(() => {
  const ids = messageQueue.getAllQueuedConvIds();
  if (!ids.length) return;
  for (const id of ids) {
    drainConversationQueue(id).catch(() => {});
  }
}, 1500);
if (typeof queueWatcherTimer.unref === "function") queueWatcherTimer.unref();
const providerUsage = (codexManager.isConfigured() || claudeManager.isConfigured())
  ? createUsageService({
      loaders: {
        codex: async () => {
          if (codexManager.isConfigured()) {
            try { return await codexManager.readRateLimits(); } catch {}
          }
          return await codexRead({ exe: nativeHistoryConfig.codexExecutable || resolveCodexExecutable() });
        },
        "claude-code": async () => {
          const mem = claudeManager.getUsageSnapshot();
          if (mem) return mem;
          try { return await readUsageCapture("claude-code"); } catch (e) {
            return {
              id: "claude-code",
              status: e?.code === "ENOENT" ? "unavailable" : "offline",
              observedAt: null,
              source: null,
              windows: [],
            };
          }
        },
        gemini: async () => {
          const liveLs = await antigravityRead({ resolveEnv: () => getLiveLsEnv() });
          if (liveLs?.windows?.length) return liveLs;
          try { return await readUsageCapture("gemini"); } catch (e) {
            return {
              id: "gemini",
              status: e?.code === "ENOENT" ? "unsupported" : "offline",
              observedAt: null,
              source: null,
              windows: [],
            };
          }
        },
      },
    })
  : createUsageService();
const nativeProviderHistory = new NativeProviderHistory({ codex: nativeCodex, claude: nativeClaude });
const ANTIGRAVITY_CURATED_MODELS = [
  { id: "gemini-4-neon-high", label: "Gemini 4 Neon (High)", description: "Deep reasoning & complex editing", isDefault: true },
  { id: "gemini-4-neon-xhigh", label: "Gemini 4 Neon (XHigh)", description: "Maximum frontier reasoning & architecture" },
  { id: "gemini-4-neon-medium", label: "Gemini 4 Neon (Medium)", description: "Balanced frontier reasoning" },
  { id: "gemini-4-neon-low", label: "Gemini 4 Neon (Low)", description: "Fast frontier reasoning" },
  { id: "gemini-4-carbon-high", label: "Gemini 4 Carbon (High)", description: "High-precision synthesis & code audits" },
  { id: "gemini-4-carbon-medium", label: "Gemini 4 Carbon (Medium)", description: "Balanced synthesis" },
  { id: "gemini-4-carbon-low", label: "Gemini 4 Carbon (Low)", description: "Quick carbon synthesis" },
  { id: "gemini-4-hydrogen-xhigh", label: "Gemini 4 Hydrogen (XHigh)", description: "Extended fast iteration & coding" },
  { id: "gemini-4-hydrogen-high", label: "Gemini 4 Hydrogen (High)", description: "Fast everyday coding" },
  { id: "gemini-4-hydrogen-medium", label: "Gemini 4 Hydrogen (Medium)", description: "Speedy coding & exploration" },
  { id: "gemini-4-hydrogen-low", label: "Gemini 4 Hydrogen (Low)", description: "Low-latency hydrogen execution" },
  { id: "orchestrator", label: "Orchestrator (Auto)", description: "Automatic Desktop planner + fast executor handoff" },
  { id: "gemini-pro-orchestrator-neon", label: "Orchestrator (Neon)", description: "Orchestrator planning + Gemini 4 Neon execution" },
  { id: "gemini-pro-orchestrator", label: "Orchestrator (Carbon)", description: "Orchestrator planning + Gemini 4 Carbon execution" },
  { id: "gemini-pro-orchestrator-argon", label: "Orchestrator (Argon)", description: "Orchestrator planning + 3.1 Argon execution" },
  { id: "claude-opus-5-5-high", label: "Claude Opus 5.5 (High)", description: "Antigravity hosted Claude Opus 5.5" },
  { id: "claude-opus-5-5-medium", label: "Claude Opus 5.5 (Medium)", description: "Balanced Claude Opus 5.5" },
  { id: "claude-opus-5-5-low", label: "Claude Opus 5.5 (Low)", description: "Fast Claude Opus 5.5" },
  { id: "claude-sonnet-5-5-high", label: "Claude Sonnet 5.5 (High)", description: "Antigravity hosted Claude Sonnet 5.5" },
  { id: "claude-sonnet-5-5-medium", label: "Claude Sonnet 5.5 (Medium)", description: "Balanced Claude Sonnet 5.5" },
  { id: "claude-sonnet-5-5-low", label: "Claude Sonnet 5.5 (Low)", description: "Fast Claude Sonnet 5.5" },
  { id: "pro", label: "Pro (Desktop Tier)", description: "Desktop frontier model tier" },
  { id: "flash", label: "Flash (Desktop Tier)", description: "Low-latency desktop execution" },
  { id: "flash_lite", label: "Flash Lite", description: "Ultra-fast lightweight tasks" },
];

async function fetchLsUserStatus() {
  try {
    const resp = await postLsRpc("exa.language_server_pb.LanguageServerService/GetUserStatus", {}, { timeoutMs: 2500 });
    const configs = resp?.userStatus?.cascadeModelConfigData?.clientModelConfigs;
    if (Array.isArray(configs) && configs.length) {
      lsModelPlaceholderBySlug = buildModelPlaceholderMap(configs);
    }
    return resp;
  } catch {
    return null;
  }
}

async function buildGeminiModelCatalog() {
  const curLs = getLiveLsEnv();
  const canLaunch = Boolean(curLs.lsAddress || acpManager.isInstalled());
  const [acpRaw, userStatusResp] = await Promise.all([
    acpManager.isInstalled() ? acpManager.discoverAvailableModels().catch(() => []) : Promise.resolve([]),
    fetchLsUserStatus().catch(() => null),
  ]);
  const byId = new Map();

  for (const c of ANTIGRAVITY_CURATED_MODELS) {
    byId.set(c.id, {
      id: c.id,
      label: c.label,
      description: c.description || "",
      isDefault: Boolean(c.isDefault),
      efforts: [],
      defaultEffort: null,
    });
  }
  for (const m of Array.isArray(acpRaw) ? acpRaw : []) {
    const id = String(m?.modelId || "").trim();
    if (!id) continue;
    const prev = byId.get(id);
    byId.set(id, {
      id,
      label: String(m?.name || prev?.label || id).trim(),
      description: prev?.description || "Available in Antigravity ACP",
      isDefault: Boolean(prev?.isDefault),
      efforts: [],
      defaultEffort: null,
    });
  }
  const lsCfg = userStatusResp?.userStatus?.cascadeModelConfigData;
  const defPlaceholder = lsCfg?.defaultOverrideModelConfig?.modelOrAlias?.model || "";
  if (lsCfg && Array.isArray(lsCfg.clientModelConfigs)) {
    const defaultCfg = lsCfg.clientModelConfigs.find((x) => x?.modelOrAlias?.model === defPlaceholder);
    const defaultLabel = String(defaultCfg?.label || "").trim().toLowerCase();
    if (defaultLabel) {
      for (const entry of byId.values()) {
        entry.isDefault = entry.label.toLowerCase() === defaultLabel;
      }
    }
  }

  const models = Array.from(byId.values());
  const revision = crypto.createHash("sha256").update(JSON.stringify(models)).digest("hex").slice(0, 24);
  return {
    id: "gemini",
    status: canLaunch ? "ok" : "unavailable",
    source: acpRaw.length ? "antigravity-acp+desktop" : "antigravity-desktop",
    reason: canLaunch ? "ready" : "antigravity-offline",
    launchEnabled: canLaunch,
    selectionMode: canLaunch ? "live_launch" : "none",
    revision,
    models,
  };
}

const providerModels = createProviderModelService({
  codex: catalogCodex || readCodexModels,
  ...(nativeHistoryConfig.claudeExecutable
    ? { claude: () => claudeManager.readModelCatalog(__dirname) }
    : {}),
  gemini: buildGeminiModelCatalog,
  launchEnabled: {
    codex: codexManager.isConfigured(),
    "claude-code": claudeManager.isConfigured(),
    gemini: Boolean(getLiveLsEnv().lsAddress || acpManager.isInstalled()),
    antigravity: acpManager.isInstalled(),
  },
});

async function postLsRpc(servicePath, body = {}, { signal = null, timeoutMs = 12000 } = {}) {
  let curLs = getLiveLsEnv();
  if (!curLs.lsAddress || !curLs.csrfToken) {
    throw new Error("ANTIGRAVITY_LS_ADDRESS or ANTIGRAVITY_CSRF_TOKEN is unavailable");
  }
  const invoke = async (envObj) => {
    const addr = envObj.lsAddress.replace(/^localhost:/i, "127.0.0.1:");
    const url = `http://${addr}/${servicePath}`;
    const effSignal = signal || AbortSignal.timeout(timeoutMs);
    const res = await fetch(url, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "Connect-Protocol-Version": "1",
        "x-antigravity-csrf-token": envObj.csrfToken,
      },
      body: JSON.stringify(body),
      signal: effSignal,
    });
    const text = await res.text();
    if (!res.ok) {
      const err = new Error(`${servicePath} HTTP ${res.status}: ${text.slice(0, 300)}`);
      err.status = res.status;
      throw err;
    }
    return text ? JSON.parse(text) : {};
  };

  try {
    return await invoke(curLs);
  } catch (err) {
    if (!signal?.aborted && isLsConnectionError(err)) {
      const refreshed = getLiveLsEnv(true);
      if (refreshed.lsAddress && refreshed.csrfToken && (refreshed.lsAddress !== curLs.lsAddress || refreshed.csrfToken !== curLs.csrfToken)) {
        return await invoke(refreshed);
      }
    }
    throw err;
  }
}

async function callConversationService(method, body = {}, signal) {
  return postLsRpc(`product.v1.ConversationService/${method}`, body, { signal, timeoutMs: 12000 });
}

async function runAgentApi(args) {
  let curLs = getLiveLsEnv();
  if (!curLs.lsAddress || !curLs.csrfToken) {
    throw new Error("ANTIGRAVITY_LS_ADDRESS or ANTIGRAVITY_CSRF_TOKEN is unavailable");
  }
  const target = resolveAgentApiCommand(AGENTAPI_BAT);
  if (!target) {
    throw new Error("agentapi executable / wrapper not found on host");
  }

  const execWithEnv = async (envObj) => {
    const env = {
      ...process.env,
      ANTIGRAVITY_LS_ADDRESS: envObj.lsAddress,
      ANTIGRAVITY_CSRF_TOKEN: envObj.csrfToken,
    };
    delete env.ANTIGRAVITY_CONVERSATION_ID;
    return await execFileAsync(target.command, [...target.prefixArgs, ...args], {
      env,
      shell: false,
      timeout: 45000,
      windowsHide: true,
      maxBuffer: 2 * 1024 * 1024,
    });
  };

  let stdout = "";
  let stderr = "";
  try {
    ({ stdout, stderr } = await execWithEnv(curLs));
  } catch (err) {
    if (isLsConnectionError(err)) {
      const refreshed = getLiveLsEnv(true);
      if (refreshed.lsAddress && refreshed.csrfToken && (refreshed.lsAddress !== curLs.lsAddress || refreshed.csrfToken !== curLs.csrfToken)) {
        ({ stdout, stderr } = await execWithEnv(refreshed));
      } else {
        throw err;
      }
    } else {
      throw err;
    }
  }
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
  if (m === "pro" || m === "orchestrator" || m.includes("orchestrator") || m.includes("neon") || m.includes("carbon") || m.includes("argon") || m.includes("claude")) {
    return "pro";
  }
  return rawModel;
}

function inferContextLimit(model) {
  const m = String(model || "").toLowerCase();
  if (m.includes("[1m]") || m.includes("1m") || m.includes("argon") || m.includes("3.8") || m.includes("3.7") || m.includes("3.6") || m.includes("3.1")) {
    return 1048576;
  }
  if (m.includes("5.3") || m.includes("5.4")) return 272000;
  if (m.includes("codex") || m.includes("gpt-5")) return 258400;
  if (m.includes("claude") || m.includes("opus") || m.includes("sonnet") || m.includes("haiku") || m.includes("fable")) return 200000;
  return 524288;
}

// modelFamilyLabel is imported from ./usage-aggregator.mjs

async function createConversationWithFallback(payload) {
  const candidates = buildGeminiModelCandidates(payload.model, resolveModelParam, lsModelPlaceholderBySlug);
  let lastErr = null;
  for (const modelCandidate of candidates) {
    try {
      return await callConversationService("CreateConversation", { ...payload, model: modelCandidate });
    } catch (err) {
      lastErr = err;
    }
  }
  throw lastErr;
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
  const maxLines = 28;
  for (const l of oldLines.slice(0, maxLines)) out.push("- " + l);
  if (oldLines.length > maxLines) out.push(`- …(${oldLines.length - maxLines} more removed lines)`);
  for (const l of newLines.slice(0, maxLines)) out.push("+ " + l);
  if (newLines.length > maxLines) out.push(`+ …(${newLines.length - maxLines} more added lines)`);
  return out.join("\n");
}

function buildWriteDiff(content) {
  const lines = content ? String(content).replace(/\r\n/g, "\n").split("\n") : [];
  const out = lines.slice(0, 36).map((l) => "+ " + l);
  if (lines.length > 36) out.push(`+ …(${lines.length - 36} more lines)`);
  return out.join("\n");
}

function makeMediaEntry(convId, filePath, mimeType, caption = "") {
  const norm = path.normalize(filePath);
  const ext = path.extname(norm).toLowerCase();
  const mediaKind = mediaKindFor(ext, mimeType) || "image";
  const defaultMime = mediaKind === "video" ? "video/mp4" : (mediaKind === "audio" ? "audio/mpeg" : "image/png");
  const mime = mimeType || MIME_BY_EXT[ext] || defaultMime;
  let sizeBytes = 0;
  try {
    if (fs.existsSync(norm)) sizeBytes = fs.statSync(norm).size;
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
  if (argsText.length > 1200) argsText = argsText.slice(0, 1200) + "\n…(truncated)";

  let outText = resRow && resRow.content ? String(resRow.content) : "";
  if (outText.length > 1800) outText = outText.slice(0, 1800) + "\n…(truncated)";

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
    // If reading an image, video, or audio directly and resRow didn't attach media, still make it previewable
    const readExt = pathStr ? path.extname(pathStr).toLowerCase() : "";
    if (!media.length && pathStr && (IMAGE_EXTS.has(readExt) || VIDEO_EXTS.has(readExt) || AUDIO_EXTS.has(readExt)) && fs.existsSync(pathStr)) {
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
    const isAllowed = IMAGE_EXTS.has(ext) || VIDEO_EXTS.has(ext) || AUDIO_EXTS.has(ext) || PREVIEWABLE_DOC_EXTS.has(ext) || TEXT_EXTS.has(ext);
    if (!isAllowed) return;
    const norm = path.normalize(fullPath);
    if (seen.has(norm)) return;
    seen.add(norm);
    try {
      const st = fs.statSync(norm);
      if (!st.isFile()) return;
      const meta = friendlyArtifactMeta(base, norm, relName);
      const urlPath = `/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(norm)}&raw=1`;
      const thumbUrlPath = meta.kind === "video"
        ? `/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(norm)}&thumb=1`
        : (meta.kind === "image" ? urlPath : "");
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
        urlPath,
        thumbUrlPath,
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
  const localMediaLinkRx = /(?<!!)\[([^\]]*)\]\(([^)]+)\)/g;
  while ((m = localMediaLinkRx.exec(text)) !== null) {
    const caption = (m[1] || "").trim();
    const rawTarget = (m[2] || "").trim();
    if (/^https?:\/\//i.test(rawTarget) || rawTarget.startsWith("#")) continue;
    const localPath = fileUriToLocalPath(rawTarget);
    const candidate = fs.existsSync(localPath)
      ? localPath
      : path.join(BRAIN_ROOT, convId, localPath);
    if (fs.existsSync(candidate) && fs.statSync(candidate).isFile()) {
      const ext = path.extname(candidate).toLowerCase();
      if (IMAGE_EXTS.has(ext) || VIDEO_EXTS.has(ext) || AUDIO_EXTS.has(ext)) {
        const entry = makeMediaEntry(convId, candidate, "", caption);
        if (!mediaMap.has(entry.path)) mediaMap.set(entry.path, entry);
      }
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

async function refreshDesktopFeedPreview(item) {
  const id = String(item?.id || "");
  if (!/^[A-Za-z0-9_-]{8,128}$/.test(id)) return;
  const runState = String(item?.state?.runState || "");
  const directory = path.join(BRAIN_ROOT, id, ".system_generated", "logs");
  const signature = `${item?.state?.updateTime || ""}|${runState}|${safeStatSig(path.join(directory, "transcript.jsonl"))}`;
  const cached = desktopFeedPreviews.get(id);
  const ttlMs = runState === "RUN_STATE_RUNNING" ? 1200 : 60000;
  if (cached?.signature === signature && Date.now() - cached.checked < ttlMs) return;
  let preview = "";
  for (const filename of ["transcript.jsonl", "transcript_full.jsonl"]) {
    let file;
    try {
      file = await fs.promises.open(path.join(directory, filename), "r");
      const info = await file.stat();
      if (!info.isFile() || info.size === 0) continue;
      const bytes = Buffer.alloc(Math.min(DESKTOP_FEED_TAIL_BYTES, info.size));
      const start = info.size - bytes.length;
      const { bytesRead } = await file.read(bytes, 0, bytes.length, start);
      const lines = bytes.subarray(0, bytesRead).toString("utf8").split(/\r?\n/);
      for (let i = lines.length - 1; i >= (start > 0 ? 1 : 0); i--) {
        let row;
        try { row = JSON.parse(lines[i]); } catch { continue; }
        if (row?.type !== "PLANNER_RESPONSE" || typeof row.content !== "string") continue;
        preview = cleanMarkdownSnippet(row.content, 180);
        if (preview) break;
      }
    } catch {
      // Missing, rotated or temporarily locked transcripts do not affect the feed.
    } finally {
      if (file) await file.close().catch(() => {});
    }
    if (preview) break;
  }
  lruSet(desktopFeedPreviews, id, { signature, checked: Date.now(), preview: preview || cached?.preview || "" }, 160);
}

function scheduleDesktopFeedPreviews(rows) {
  if (desktopFeedPreviewJob || !rows.length) return;
  let next = 0;
  const bounded = rows.slice(0, 100);
  const refresh = async () => {
    while (next < bounded.length) await refreshDesktopFeedPreview(bounded[next++]);
  };
  desktopFeedPreviewJob = Promise.allSettled(Array.from({ length: Math.min(4, bounded.length) }, refresh))
    .finally(() => { desktopFeedPreviewJob = null; });
}

function parseTranscriptQuick(convId, runState = "RUN_STATE_IDLE") {
  const convDir = path.join(BRAIN_ROOT, convId);
  const logPath = path.join(convDir, ".system_generated", "logs", "transcript.jsonl");
  const fullPath = path.join(convDir, ".system_generated", "logs", "transcript_full.jsonl");
  const scratchDir = path.join(convDir, "scratch");
  const tasksDir = path.join(convDir, ".system_generated", "tasks");
  const cacheSig = `${runState}|${safeStatSig(logPath)}|${safeStatSig(fullPath)}|${safeStatSig(convDir)}|${safeStatSig(scratchDir)}|${safeStatSig(tasksDir)}`;
  const cached = quickCache.get(convId);
  if (cached && cached.sig === cacheSig && (!cached.result?.isWorking || Date.now() - (cached.ts || 0) < 2500)) {
    return cached.result;
  }
  const artifacts = listArtifactFiles(convId);
  const result = {
    currentFocus: "",
    lastTool: "",
    stepCount: 0,
    activeSteps: [],
    artifactCount: artifacts.length,
    mediaCount: artifacts.filter((a) => a.kind === "image" || a.kind === "video" || a.kind === "audio").length,
    lastReplySnippet: "",
    totalTokens: 0,
    contextUsedTokens: 0,
    contextLimitTokens: 524288,
    contextPct: 0,
    activeModel: "",
    derivedState: "idle",
    statusLabel: "Idle",
    isWorking: false,
    statusDetail: "",
  };
  if (!fs.existsSync(logPath)) {
    return { ...result, ...deriveStatusMetadata(runState, {}) };
  }
  try {
    const tail = readTailLinesSync(logPath, 256 * 1024);
    result.logMtimeMs = tail.mtimeMs;
    const lines = tail.lines;
    const truncatedHead = tail.truncatedHead;
    let maxStepIndex = -1;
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
    const parsedRows = [];

    for (let i = 0; i < lines.length; i++) {
      let row;
      try { row = JSON.parse(lines[i]); } catch { continue; }
      parsedRows.push(row);
      if (typeof row.step_index === "number" && row.step_index > maxStepIndex) {
        maxStepIndex = row.step_index;
      }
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
          const isTieredTrace = /-tiered-/i.test(String(row.model));
          if (!isTieredTrace) {
            result.activeModel = row.model;
            result.contextLimitTokens = inferContextLimit(row.model);
          } else if (!result.activeModel) {
            result.activeModel = "orchestrator";
            result.contextLimitTokens = inferContextLimit("orchestrator");
          }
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
            if (tc.name === "write_file" || tc.name === "write_to_file" || tc.name === "edit_file" || tc.name === "replace_file_content" || tc.name === "multi_replace_file_content") {
              const targetPathLow = String(tc.args?.Path || tc.args?.AbsolutePath || tc.args?.TargetFile || "").toLowerCase();
              const isBrainDoc = targetPathLow.includes("\\brain\\") || targetPathLow.includes("/brain/");
              if (targetPathLow.includes("implementation_plan.md")) {
                lastHadPlan = true;
              } else if (targetPathLow.includes("walkthrough.md") || (targetPathLow && !isBrainDoc)) {
                lastHadPlan = false;
              }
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

    result.stepCount = maxStepIndex >= 0 ? (maxStepIndex + 1) : lines.length;

    if (lastPlannerRow && Array.isArray(lastPlannerRow.truncated_fields)) {
      const needTools = lastPlannerRow.truncated_fields.includes("tool_calls");
      const needContent = lastPlannerRow.truncated_fields.includes("content");
      const fullLookupKey = lastPlannerRow.step_index ?? (truncatedHead ? null : lastPlannerIdx);
      if ((needTools || needContent) && fullLookupKey !== null) {
        const fm = readFullLinesMap(convDir, new Set([fullLookupKey]));
        const full = fm.get(fullLookupKey);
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

    const bg = detectRunningDesktopBackgroundTasks(parsedRows, {
      convDir,
      formatToolPresentGerund,
    });
    const hasBgRunning = bg.runningTasks.length > 0;
    if (bg.latestTaskMtimeMs > (result.logMtimeMs || 0)) {
      result.logMtimeMs = bg.latestTaskMtimeMs;
    }
    const effectiveRunState = (hasBgRunning && runState === "RUN_STATE_IDLE") ? "RUN_STATE_RUNNING" : runState;
    if (hasBgRunning && !result.currentFocus) {
      result.currentFocus = bg.runningTasks[bg.runningTasks.length - 1].focus;
    }

    const questionPendingNow = lastHadQuestion && !lastQuestionAnswered && !hasCompletedTurn;
    const stoppedMidTurn = effectiveRunState === "RUN_STATE_IDLE" && !questionPendingNow && !hasBgRunning && (pendingToolActivity || hasErrorOrCancel || lastWasUserOnly);
    if (stoppedMidTurn && !stopReason) {
      stopReason = lastWasUserOnly
        ? "Stopped before replying"
        : (result.lastTool ? `Stopped after ${result.lastTool}` : "Stopped mid-turn");
    }
    const lastDurationSec = (lastStartMs && lastEndMs >= lastStartMs)
      ? Math.max(1, Math.round((lastEndMs - lastStartMs) / 1000))
      : 0;

    const status = deriveStatusMetadata(effectiveRunState, {
      currentFocus: result.currentFocus,
      lastTool: result.lastTool,
      lastToolDetail,
      stoppedMidTurn,
      stopReason,
      hasPendingQuestion: questionPendingNow,
      questionSummary,
      hasPendingPlan: lastHadPlan && effectiveRunState === "RUN_STATE_IDLE",
      hasCompletedTurn,
      lastDurationSec,
    });
    result.isPendingTurnActivity = Boolean(hasBgRunning || (!questionPendingNow && (pendingToolActivity || lastWasUserOnly) && !hasErrorOrCancel && !hasCompletedTurn));
    Object.assign(result, status);
  } catch {}
  lruSet(quickCache, convId, { sig: cacheSig, ts: Date.now(), result }, 120);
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

function parseTranscriptFull(convId, afterStep = -1, runState = "RUN_STATE_IDLE", options = {}) {
  const isRunning = runState === "RUN_STATE_RUNNING";
  const recentFullOnly = Boolean(options?.recentFullOnly);
  const recentRowWindow = Number(options?.recentRowWindow) || 180;
  const cacheMode = recentFullOnly ? "recent" : "all";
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
  const cacheSig = `${cacheMode}|${runState}|${safeStatSig(logPath)}|${safeStatSig(fullPath)}|${safeStatSig(convDir)}|${safeStatSig(scratchDir)}|${liveTaskSig}`;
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
    if (a.kind === "image" || a.kind === "video" || a.kind === "audio") {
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

  const { rows, fullMap, taskDoneMap } = readDesktopLogIncremental({
    convId,
    convDir,
    logPath,
    cacheMap: logParseCache,
    afterStep: Number.isFinite(afterStep) ? afterStep : -1,
    recentFullOnly,
    recentRowWindow,
    readFullLines: readFullLinesMap,
  });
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
        const isTieredTrace = /-tiered-/i.test(String(merged.model));
        pending.model = isTieredTrace ? (activeModel || "orchestrator") : merged.model;
        if (!isTieredTrace) {
          activeModel = merged.model;
        } else if (!activeModel) {
          activeModel = "orchestrator";
        }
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
        const activeBgTask = Boolean(taskId && i >= rows.length - 18 && !taskDoneMap.has(taskId) && isTaskLogRecentlyActive(convDir, taskId));
        // Only the tail of an actively running conversation (or an active background render/task log) can genuinely be RUNNING
        const turnClosed = !activeBgTask && (!isRunning || Boolean(contentText) || i < rows.length - 4);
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
        } else if (
          toolItem.kind === "edit"
          || toolItem.kind === "write"
          || (toolItem.kind === "artifact" && toolItem.fileName && toolItem.fileName.toLowerCase() === "walkthrough.md")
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

  const runningBgTasks = backgroundTasks.filter((t) => !t.isDaemon && t.status === "RUNNING");
  const effectiveRunState = (runningBgTasks.length > 0 && runState === "RUN_STATE_IDLE")
    ? "RUN_STATE_RUNNING"
    : runState;
  const realStoppedMidTurn = stoppedMidTurn && !pendingQuestion && runningBgTasks.length === 0;
  const statusMeta = deriveStatusMetadata(effectiveRunState, {
    currentFocus: latestFocus || (runningBgTasks[0]?.summary ? `Running ${runningBgTasks[0].summary}` : ""),
    lastTool: backgroundTasks.length ? backgroundTasks[backgroundTasks.length - 1].summary : "",
    lastToolDetail,
    stoppedMidTurn: realStoppedMidTurn,
    stopReason,
    hasPendingQuestion: pendingQuestion,
    questionSummary,
    hasPendingPlan: lastHadPlan && !isRunning && runningBgTasks.length === 0,
    hasCompletedTurn,
    lastDurationSec,
  });

  const payload = {
    items,
    latestFocus: latestFocus || (statusMeta.derivedState === "running"
      ? (statusMeta.statusDetail || (runningBgTasks[0]?.summary ? `Running ${runningBgTasks[0].summary}` : ""))
      : ""),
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
    lruSet(transcriptCache, convId, { sig: cacheSig, payload }, 64);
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

function safeConvDirName(convId) {
  return String(convId || "_mobile_uploads").replace(/[^a-zA-Z0-9._-]/g, "_");
}

function isStaticSnapshotProviderId(id) {
  return id.startsWith("provider:") && !id.startsWith("provider:native:");
}

function isNativeCodexId(id) {
  return id.startsWith("provider:native:codex:");
}

function isNativeClaudeId(id) {
  return id.startsWith("provider:native:claude:");
}

function appendVerifiedCwdRoot(roots, explicitCwd) {
  const reqCwd = explicitCwd ? path.resolve(explicitCwd) : "";
  if (!reqCwd || !fs.existsSync(reqCwd) || !fs.statSync(reqCwd).isDirectory()) return roots;
  if (!isPathAllowedForConv("_workspace", reqCwd, [], [])) return roots;
  const cmpReq = process.platform === "win32" ? reqCwd.toLowerCase() : reqCwd;
  const has = roots.some((r) => (process.platform === "win32" ? path.resolve(r).toLowerCase() : path.resolve(r)) === cmpReq);
  if (!has) roots.push(reqCwd);
  return roots;
}

async function getConvWorkspaceInfo(convId, explicitCwd = "") {
  if (!convId || convId === "_mobile_uploads" || convId === "_workspace") {
    const roots = appendVerifiedCwdRoot([], explicitCwd);
    if (!roots.length && fs.existsSync(SCRATCH_ROOT) && fs.statSync(SCRATCH_ROOT).isDirectory()) {
      roots.push(path.resolve(SCRATCH_ROOT));
    }
    return { roots, referencedPaths: [], artifacts: [] };
  }
  if (isNativeCodexId(convId) && codexManager.isConfigured()) {
    const cwd = await codexManager.getWorkspaceRoot(convId).catch(() => "");
    let refs = [];
    try {
      const tr = await codexManager.getTranscriptPayload(convId, { limit: 15 });
      refs = tr.referencedPaths || [];
    } catch {}
    const roots = cwd && fs.existsSync(cwd) ? [path.resolve(cwd)] : [];
    for (const r of inferWorkspaceRoots(convId, refs)) {
      const rr = path.resolve(r);
      if (!roots.includes(rr)) roots.push(rr);
    }
    appendVerifiedCwdRoot(roots, explicitCwd);
    return { roots, referencedPaths: refs, artifacts: [] };
  }
  if (isNativeClaudeId(convId) && claudeManager.isConfigured()) {
    const cwd = await claudeManager.getWorkspaceRoot(convId).catch(() => "");
    let refs = [];
    try {
      const tr = await claudeManager.getTranscriptPayload(convId, { limit: 40 });
      refs = tr.referencedPaths || [];
    } catch {}
    const roots = cwd && fs.existsSync(cwd) ? [path.resolve(cwd)] : [];
    for (const r of inferWorkspaceRoots(convId, refs)) {
      const rr = path.resolve(r);
      if (!roots.includes(rr)) roots.push(rr);
    }
    appendVerifiedCwdRoot(roots, explicitCwd);
    return { roots, referencedPaths: refs, artifacts: [] };
  }
  if (convId.startsWith("acp:")) {
    const sess = acpManager.sessions.get(convId);
    const roots = sess?.cwd && fs.existsSync(sess.cwd) ? [path.resolve(sess.cwd)] : [];
    appendVerifiedCwdRoot(roots, explicitCwd);
    return { roots, referencedPaths: [], artifacts: [] };
  }
  const parsed = parseTranscriptFull(convId, -1, "RUN_STATE_IDLE");
  const roots = inferWorkspaceRoots(convId, parsed.referencedPaths);
  appendVerifiedCwdRoot(roots, explicitCwd);
  return {
    roots,
    referencedPaths: parsed.referencedPaths || [],
    artifacts: parsed.artifacts || [],
  };
}

function getMobileUploadsDirsForConv(convId) {
  const dirs = [];
  if (convId && convId !== "_mobile_uploads" && convId !== "_workspace") {
    dirs.push({
      dir: path.resolve(path.join(BRAIN_ROOT, safeConvDirName(convId), "scratch", "uploads")),
      label: "Session Uploads",
      scopeConvId: convId,
    });
  }
  dirs.push({
    dir: path.resolve(path.join(BRAIN_ROOT, "_mobile_uploads")),
    label: "Mobile Uploads",
    scopeConvId: convId && convId !== "_workspace" ? convId : "_mobile_uploads",
  });
  return dirs;
}

function isPathAllowedForConv(convId, targetPath, allowedConvPaths = [], explicitRoots = []) {
  const norm = path.resolve(targetPath);
  const cmpNorm = process.platform === "win32" ? norm.toLowerCase() : norm;
  const low = norm.toLowerCase();
  const base = path.basename(low);
  if (BLOCKED_BASENAMES.has(base)) return false;
  if (low.includes(`${path.sep}.ssh${path.sep}`) || low.includes(`${path.sep}.gemini${path.sep}config${path.sep}`)) {
    return false;
  }

  const checkPrefix = (rootDir) => {
    const resRoot = path.resolve(rootDir);
    const cmpRoot = process.platform === "win32" ? resRoot.toLowerCase() : resRoot;
    return cmpNorm === cmpRoot || cmpNorm.startsWith(cmpRoot + path.sep);
  };

  if (convId && convId !== "_workspace" && convId !== "_mobile_uploads") {
    if (checkPrefix(path.join(BRAIN_ROOT, safeConvDirName(convId)))) return true;
  }
  if (checkPrefix(path.join(BRAIN_ROOT, "_mobile_uploads"))) return true;

  for (const rp of allowedConvPaths) {
    const rpRes = path.resolve(rp);
    const cmpRp = process.platform === "win32" ? rpRes.toLowerCase() : rpRes;
    if (cmpRp === cmpNorm) return true;
  }

  const workspaces = explicitRoots.length ? explicitRoots : inferWorkspaceRoots(convId, allowedConvPaths);
  for (const ws of workspaces) {
    if (checkPrefix(ws)) return true;
  }
  for (const known of buildWorkspacesDirectory().workspaces) {
    if (checkPrefix(known.path)) return true;
  }
  if (fs.existsSync(SCRATCH_ROOT) && checkPrefix(SCRATCH_ROOT)) return true;
  return false;
}

function buildFileEntry(convId, fullPath, relPath, rootName, st, { isUpload = false, isArtifact = false } = {}) {
  const ext = path.extname(fullPath).toLowerCase();
  const isImage = IMAGE_EXTS.has(ext) || ext === ".svg";
  const isVideo = VIDEO_EXTS.has(ext);
  const isAudio = AUDIO_EXTS.has(ext);
  const isPdf = ext === ".pdf";
  const fKind = isImage ? "image" : (isVideo ? "video" : (isAudio ? "audio" : (isPdf ? "pdf" : "file")));
  const routeConv = convId || "_mobile_uploads";
  const encodedConv = encodeURIComponent(routeConv);
  const encodedPath = encodeURIComponent(fullPath);
  const urlPath = (isImage || isVideo || isAudio || isPdf)
    ? `/api/conversations/${encodedConv}/file?path=${encodedPath}&raw=1`
    : "";
  const thumbUrlPath = (isVideo || isImage)
    ? `/api/conversations/${encodedConv}/file?path=${encodedPath}&thumb=1`
    : "";
  return {
    name: path.basename(fullPath),
    relPath,
    path: fullPath,
    root: rootName,
    kind: fKind,
    mimeType: MIME_BY_EXT[ext] || "application/octet-stream",
    sizeBytes: st?.size || 0,
    mtimeMs: Math.round(st?.mtimeMs || 0),
    isUpload: Boolean(isUpload),
    isArtifact: Boolean(isArtifact),
    canDelete: Boolean(isUpload),
    urlPath,
    thumbUrlPath,
  };
}

async function listWorkspaceFiles(convId, query = "", opts = {}) {
  const explicitCwd = String(opts.cwd || "").trim();
  const subDir = String(opts.dir || "").replace(/\\/g, "/").replace(/^\/+|\/+$/g, "");
  const scopeFilter = String(opts.scope || "all").toLowerCase();
  const routeConv = convId || "_mobile_uploads";
  const { roots: workspaces, artifacts } = await getConvWorkspaceInfo(routeConv, explicitCwd);
  const out = [];
  const seen = new Set();
  const q = query.trim().toLowerCase();
  const seenKey = (p) => (process.platform === "win32" ? path.resolve(p).toLowerCase() : path.resolve(p));

  const pushUploadDir = (dirPath, rootLabel) => {
    if (!fs.existsSync(dirPath)) return;
    let entries = [];
    try { entries = fs.readdirSync(dirPath, { withFileTypes: true }); } catch { return; }
    entries.sort((a, b) => b.name.localeCompare(a.name));
    for (const e of entries) {
      if (!e.isFile()) continue;
      if (BLOCKED_BASENAMES.has(e.name.toLowerCase())) continue;
      const full = path.resolve(path.join(dirPath, e.name));
      const key = seenKey(full);
      if (seen.has(key)) continue;
      const displayName = e.name.replace(/^\d{10,15}_/, "") || e.name;
      if (q && !displayName.toLowerCase().includes(q) && !e.name.toLowerCase().includes(q)) continue;
      seen.add(key);
      try {
        const st = fs.statSync(full);
        const item = buildFileEntry(routeConv, full, displayName, rootLabel, st, { isUpload: true });
        item.name = displayName;
        out.push(item);
      } catch {}
    }
  };

  if (scopeFilter === "all" || scopeFilter === "uploads") {
    for (const u of getMobileUploadsDirsForConv(routeConv)) {
      pushUploadDir(u.dir, u.label);
    }
    for (const a of artifacts) {
      if (q && !a.name.toLowerCase().includes(q) && !a.title.toLowerCase().includes(q)) continue;
      const key = seenKey(a.path);
      if (seen.has(key)) continue;
      seen.add(key);
      try {
        const st = fs.existsSync(a.path) ? fs.statSync(a.path) : { size: a.sizeBytes, mtimeMs: a.updatedMs || 0 };
        out.push(buildFileEntry(routeConv, path.resolve(a.path), a.name, a.location || "Artifact", st, { isArtifact: true }));
      } catch {}
    }
  }

  const directories = [];
  const dirSeen = new Set();
  const skipDirs = new Set([".git", "node_modules", "build", "dist", ".next", "__pycache__", ".venv", "venv", ".gradle", "target"]);
  const maxTotal = 350;

  if (scopeFilter !== "uploads") {
    const walk = (rootDir, rootName, curDir, depth, maxDepth) => {
      if (depth > maxDepth || out.length >= maxTotal) return;
      let entries;
      try { entries = fs.readdirSync(curDir, { withFileTypes: true }); } catch { return; }
      entries.sort((a, b) => {
        if (a.isDirectory() !== b.isDirectory()) return a.isDirectory() ? -1 : 1;
        return a.name.localeCompare(b.name);
      });
      for (const e of entries) {
        if (out.length >= maxTotal) return;
        if (e.name.startsWith(".") && e.name !== ".agents") continue;
        const childFull = path.resolve(path.join(curDir, e.name));
        if (e.isDirectory()) {
          if (skipDirs.has(e.name)) continue;
          const relDir = path.relative(rootDir, childFull).replace(/\\/g, "/");
          if (depth === 0 && !q) {
            const dKey = rootName + "/" + relDir;
            if (!dirSeen.has(dKey)) {
              dirSeen.add(dKey);
              directories.push({ name: e.name, relPath: relDir, root: rootName, path: childFull });
            }
          }
          if (depth < maxDepth) {
            walk(rootDir, rootName, childFull, depth + 1, maxDepth);
          }
        } else if (e.isFile()) {
          const key = seenKey(childFull);
          if (seen.has(key)) continue;
          const ext = path.extname(e.name).toLowerCase();
          if (!IMAGE_EXTS.has(ext) && !VIDEO_EXTS.has(ext) && !AUDIO_EXTS.has(ext) && !PREVIEWABLE_DOC_EXTS.has(ext) && !TEXT_EXTS.has(ext)) continue;
          const rel = path.relative(rootDir, childFull).replace(/\\/g, "/");
          if (q && !rel.toLowerCase().includes(q) && !e.name.toLowerCase().includes(q)) continue;
          seen.add(key);
          try {
            const st = fs.statSync(childFull);
            out.push(buildFileEntry(routeConv, childFull, rel, rootName, st));
          } catch {}
        }
      }
    };

    for (const ws of workspaces) {
      const wsRes = path.resolve(ws);
      let startDir = wsRes;
      if (subDir && !q) {
        const cand = path.resolve(path.join(wsRes, subDir));
        const cmpWs = process.platform === "win32" ? wsRes.toLowerCase() : wsRes;
        const cmpCand = process.platform === "win32" ? cand.toLowerCase() : cand;
        if ((cmpCand === cmpWs || cmpCand.startsWith(cmpWs + path.sep)) && fs.existsSync(cand) && fs.statSync(cand).isDirectory()) {
          startDir = cand;
        } else {
          continue;
        }
      }
      walk(wsRes, path.basename(wsRes) || wsRes, startDir, 0, q ? 5 : (subDir ? 2 : 3));
    }
  }

  return { workspaces, dir: subDir, directories, files: out };
}

async function inspectGitWorkspace(convId) {
  const { roots: workspaces } = await getConvWorkspaceInfo(convId);
  return inspectGitRepos(workspaces);
}

const usageCache = new Map();
let cachedClaudeMeta = { ts: 0, plan: "", tier: "" };
async function getClaudePlanCached() {
  const now = Date.now();
  if (now - cachedClaudeMeta.ts < 60_000) return cachedClaudeMeta;
  const meta = await readClaudeAccountMeta().catch(() => ({ plan: "", tier: "" }));
  cachedClaudeMeta = { ts: now, ...meta };
  return cachedClaudeMeta;
}

async function buildEnrichedProviderUsage() {
  const [snap, claudeMeta] = await Promise.all([
    providerUsage(),
    getClaudePlanCached(),
  ]);
  const providers = [];
  for (const row of Array.isArray(snap?.providers) ? snap.providers : []) {
    let p = row;
    if (row.id === "claude-code") {
      const liveMem = claudeManager.getUsageSnapshot();
      const liveMs = liveMem?.observedAt ? Date.parse(liveMem.observedAt) : 0;
      const rowMs = row.observedAt ? Date.parse(row.observedAt) : 0;
      if (liveMem?.windows?.length && liveMs > rowMs) {
        p = liveMem;
      } else if (row.status === "unavailable" || !row.windows?.length) {
        const disk = liveMem || await readUsageCapture("claude-code").catch(() => null);
        if (disk?.windows?.length && disk.observedAt) {
          const validWindows = disk.windows.filter((w) => !w.resetAt || Date.parse(w.resetAt) > Date.now());
          if (validWindows.length) {
            const ageMs = Date.now() - Date.parse(disk.observedAt);
            const status = ageMs > 120_000 ? "stale" : (validWindows.length < disk.windows.length ? "partial" : disk.status);
            p = { ...disk, status, windows: validWindows };
          }
        }
      }
      p = {
        ...p,
        plan: claudeMeta.plan || "Claude Code",
        note: p.windows?.length
          ? (p.status === "stale" ? "Last captured SDK quota windows (tap Refresh to probe live)." : "Live Claude Agent SDK quota windows.")
          : (claudeManager.isConfigured() ? "Tap Refresh or send a Claude message to capture live 5h & 7d limits." : "Claude CLI unavailable on bridge."),
      };
    } else if (row.id === "codex") {
      p = {
        ...p,
        plan: "ChatGPT / Codex",
        note: p.windows?.length ? "Live Codex app-server rate limits." : "",
      };
    } else if (row.id === "gemini") {
      p = {
        ...p,
        plan: p.plan || "Antigravity Pro",
        note: p.note || (p.windows?.length
          ? "Live Antigravity model pools."
          : "Antigravity LS offline; 5h & 7d token load is tracked below."),
      };
    }
    providers.push(p);
  }
  return { version: 1, providers };
}

function computeUsageSummary(conversations = [], claudePlan = "") {
  const now = Date.now();
  const cliEvents = acpManager.getCliUsageEvents();
  const codexRunning = Array.from(codexManager.liveByRawId.values()).filter((s) => s.running).length;
  const claudeRunning = Array.from(claudeManager.liveByRawId.values()).filter((s) => s.running).length;
  const geminiRunning = conversations.filter((c) => c.state && c.state.runState === "RUN_STATE_RUNNING").length
    + acpManager.getStatusSummary().acpActiveCount;

  const sig = `${cliEvents.length}:${geminiRunning}:${codexRunning}:${claudeRunning}:${claudePlan}`;
  if (usageMemo.data && usageMemo.sig === sig && now - usageMemo.ts < 4000) {
    return usageMemo.data;
  }

  const out = aggregateAllProvidersUsage({
    brainRoot: BRAIN_ROOT,
    codexSessionsRoot: path.join(HOME_DIR, ".codex", "sessions"),
    claudeProjectsRoot: path.join(HOME_DIR, ".claude", "projects"),
    cliEvents,
    geminiRunning,
    codexRunning,
    claudeRunning,
    claudePlan,
    usageCache,
    now,
  });
  usageMemo = { ts: now, sig, data: out };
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

function sendJson(res, status, data, req = null, extraHeaders = {}) {
  const payload = JSON.stringify(data);
  const rawBuf = Buffer.from(payload, "utf8");
  const acceptEnc = String((req && req.headers && req.headers["accept-encoding"]) || "").toLowerCase();
  const headers = {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
    "Vary": "Accept-Encoding",
    ...extraHeaders,
  };
  if (rawBuf.length >= 1024 && acceptEnc.includes("gzip")) {
    const gz = zlib.gzipSync(rawBuf, { level: 5 });
    headers["Content-Encoding"] = "gzip";
    headers["Content-Length"] = gz.length;
    res.writeHead(status, headers);
    return res.end(gz);
  }
  headers["Content-Length"] = rawBuf.length;
  res.writeHead(status, headers);
  return res.end(rawBuf);
}

function sendNotModified(res, etag) {
  res.writeHead(304, {
    "ETag": etag,
    "Cache-Control": "no-store",
  });
  return res.end();
}

const MAX_UPLOAD_BYTES = 48 * 1024 * 1024;
const MAX_JSON_BODY_BYTES = 72 * 1024 * 1024;
const CODEX_IMAGE_EXTS = new Set([".png", ".jpg", ".jpeg", ".webp", ".gif"]);
const CLAUDE_IMAGE_EXTS = new Set([".png", ".jpg", ".jpeg", ".webp"]);

function readJsonBody(req, maxBytes = MAX_JSON_BODY_BYTES) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on("data", (chunk) => {
      size += chunk.length;
      if (size > maxBytes) {
        reject(Object.assign(new Error("Request body too large"), { statusCode: 413 }));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      const text = Buffer.concat(chunks).toString("utf8").trim();
      if (!text) return resolve({});
      try { resolve(JSON.parse(text)); }
      catch { reject(Object.assign(new Error("Invalid JSON body"), { statusCode: 400 })); }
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

function sanitizeUploadFilename(name) {
  const base = path.basename(String(name || "attachment.bin")).replace(/[^a-zA-Z0-9._-]/g, "_");
  return base || "attachment.bin";
}

function resolveUploadTargetDir(convId, workspaceDir = "") {
  const ws = String(workspaceDir || "").trim();
  if (ws) {
    const resolvedWs = path.resolve(ws);
    if (fs.existsSync(resolvedWs) && fs.statSync(resolvedWs).isDirectory()
        && isPathAllowedForConv(convId || "_workspace", resolvedWs, [], [resolvedWs])) {
      return path.join(resolvedWs, ".cybr-uploads");
    }
  }
  return convId && convId !== "_mobile_uploads" && convId !== "_workspace"
    ? path.join(BRAIN_ROOT, safeConvDirName(convId), "scratch", "uploads")
    : path.join(BRAIN_ROOT, "_mobile_uploads");
}

function buildUploadResponse(convId, rawName, finalName, fullPath, mimeType, sizeBytes) {
  const ext = path.extname(finalName).toLowerCase();
  const resolvedMime = String(mimeType || MIME_BY_EXT[ext] || "application/octet-stream");
  const isImage = IMAGE_EXTS.has(ext) || ext === ".svg" || resolvedMime.startsWith("image/");
  const isVideo = VIDEO_EXTS.has(ext) || resolvedMime.startsWith("video/");
  const isAudio = AUDIO_EXTS.has(ext) || resolvedMime.startsWith("audio/");
  const isPdf = ext === ".pdf" || resolvedMime === "application/pdf";
  const scopeConv = encodeURIComponent(convId || "_mobile_uploads");
  const encPath = encodeURIComponent(fullPath);
  return {
    name: rawName,
    savedName: finalName,
    path: fullPath,
    mimeType: resolvedMime,
    sizeBytes,
    isImage,
    isVideo,
    isAudio,
    isPdf,
    urlPath: `/api/conversations/${scopeConv}/file?path=${encPath}&raw=1`,
    thumbUrlPath: (isImage || isVideo) ? `/api/conversations/${scopeConv}/file?path=${encPath}&thumb=1` : "",
  };
}

function handleUpload(convId, body) {
  const rawName = sanitizeUploadFilename(body.filename || "attachment.png");
  const b64 = String(body.base64Data || "").replace(/^data:[^;]+;base64,/, "");
  if (!b64) throw Object.assign(new Error("base64Data is required"), { statusCode: 400 });
  const buf = Buffer.from(b64, "base64");
  if (buf.length > MAX_UPLOAD_BYTES) {
    throw Object.assign(new Error("File too large (max 48 MB)"), { statusCode: 413 });
  }
  const dir = resolveUploadTargetDir(convId, body.workspace || "");
  fs.mkdirSync(dir, { recursive: true });
  const finalName = `${Date.now()}_${rawName}`;
  const fullPath = path.join(dir, finalName);
  fs.writeFileSync(fullPath, buf);
  return buildUploadResponse(convId, rawName, finalName, fullPath, body.mimeType, buf.length);
}

function handleStreamUpload(req, convId, { filename = "upload.bin", mimeType = "", workspace = "" } = {}) {
  return new Promise((resolve, reject) => {
    const rawName = sanitizeUploadFilename(filename);
    const dir = resolveUploadTargetDir(convId, workspace);
    fs.mkdirSync(dir, { recursive: true });
    const finalName = `${Date.now()}_${rawName}`;
    const fullPath = path.join(dir, finalName);
    const tmpPath = `${fullPath}.part-${crypto.randomBytes(4).toString("hex")}`;
    const ws = fs.createWriteStream(tmpPath);
    let sizeBytes = 0;
    let settled = false;

    const fail = (err) => {
      if (settled) return;
      settled = true;
      try { ws.destroy(); } catch {}
      try { if (fs.existsSync(tmpPath)) fs.unlinkSync(tmpPath); } catch {}
      reject(err);
    };

    req.on("data", (chunk) => {
      if (settled) return;
      sizeBytes += chunk.length;
      if (sizeBytes > MAX_UPLOAD_BYTES) {
        req.destroy();
        fail(Object.assign(new Error("File too large (max 48 MB)"), { statusCode: 413 }));
        return;
      }
      if (!ws.write(chunk)) {
        req.pause();
        ws.once("drain", () => { if (!settled) req.resume(); });
      }
    });
    req.on("aborted", () => fail(Object.assign(new Error("Upload aborted"), { statusCode: 499 })));
    req.on("error", fail);
    ws.on("error", fail);
    req.on("end", () => {
      if (settled) return;
      ws.end(() => {
        if (settled) return;
        try {
          if (sizeBytes === 0) {
            try { if (fs.existsSync(tmpPath)) fs.unlinkSync(tmpPath); } catch {}
            return fail(Object.assign(new Error("Empty upload payload"), { statusCode: 400 }));
          }
          fs.renameSync(tmpPath, fullPath);
          settled = true;
          resolve(buildUploadResponse(convId, rawName, finalName, fullPath, mimeType, sizeBytes));
        } catch (e) {
          fail(e);
        }
      });
    });
  });
}

function splitAttachmentInputs(attachments) {
  const allPaths = [];
  const codexImages = [];
  const codexPromptFiles = [];
  const claudeImages = [];
  const claudePromptFiles = [];
  if (!Array.isArray(attachments)) {
    return { allPaths, codexImages, codexPromptFiles, claudeImages, claudePromptFiles };
  }
  for (const a of attachments) {
    const rawPath = typeof a === "string" ? a : a?.path;
    if (typeof rawPath !== "string" || !rawPath || !fs.existsSync(rawPath)) continue;
    allPaths.push(rawPath);
    const ext = path.extname(rawPath).toLowerCase();
    const item = typeof a === "string" ? { name: path.basename(rawPath), path: rawPath } : a;
    if (CODEX_IMAGE_EXTS.has(ext)) codexImages.push(rawPath);
    else codexPromptFiles.push(item);

    let sizeBytes = 0;
    try { sizeBytes = fs.statSync(rawPath).size; } catch {}
    if (CLAUDE_IMAGE_EXTS.has(ext) && sizeBytes > 0 && sizeBytes <= 4 * 1024 * 1024) {
      claudeImages.push(rawPath);
    } else {
      claudePromptFiles.push(item);
    }
  }
  return { allPaths, codexImages, codexPromptFiles, claudeImages, claudePromptFiles };
}

function resolveWorkspaceCwd(body) {
  if (body?.cwd && typeof body.cwd === "string") {
    const trimmed = body.cwd.trim();
    if (trimmed && fs.existsSync(trimmed) && fs.statSync(trimmed).isDirectory()) {
      return path.resolve(trimmed);
    }
  }
  if (body?.projectId && body.projectId !== "outside-of-project") {
    const cand = path.join(SCRATCH_ROOT, String(body.projectId));
    if (fs.existsSync(cand) && fs.statSync(cand).isDirectory()) return cand;
  }
  return fs.existsSync(SCRATCH_ROOT) ? SCRATCH_ROOT : HOME_DIR;
}

function buildWorkspacesDirectory() {
  const map = new Map();
  const addWs = (wsPath, provider, sessionCount = 0, branch = "") => {
    if (!wsPath || typeof wsPath !== "string") return;
    let resolved;
    try { resolved = path.resolve(wsPath); } catch { return; }
    if (!fs.existsSync(resolved)) return;
    const key = process.platform === "win32" ? resolved.toLowerCase() : resolved;
    const cur = map.get(key) || {
      path: resolved,
      name: path.basename(resolved) || resolved,
      providers: [],
      sessionCount: 0,
      branch: "",
    };
    if (provider && !cur.providers.includes(provider)) cur.providers.push(provider);
    cur.sessionCount += sessionCount;
    if (!cur.branch && branch) cur.branch = branch;
    map.set(key, cur);
  };

  if (fs.existsSync(SCRATCH_ROOT)) {
    try {
      for (const d of fs.readdirSync(SCRATCH_ROOT, { withFileTypes: true })) {
        if (d.isDirectory() && !d.name.startsWith(".")) {
          addWs(path.join(SCRATCH_ROOT, d.name), "gemini", 0);
        }
      }
    } catch {}
  }
  for (const w of codexManager.listKnownWorkspaces()) {
    addWs(w.path, "codex", w.sessionCount, w.branch);
  }
  for (const w of claudeManager.listKnownWorkspaces()) {
    addWs(w.path, "claude", w.sessionCount, w.branch);
  }
  return {
    defaultWorkspace: fs.existsSync(SCRATCH_ROOT) ? SCRATCH_ROOT : HOME_DIR,
    workspaces: Array.from(map.values()).sort((a, b) => (b.sessionCount - a.sessionCount) || a.name.localeCompare(b.name)),
  };
}

function extractAttachmentPaths(attachments) {
  const out = [];
  if (!Array.isArray(attachments)) return out;
  for (const a of attachments) {
    const p = typeof a === "string" ? a : a?.path;
    if (typeof p === "string" && p && fs.existsSync(p)) out.push(p);
  }
  return out;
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

async function processUploadHttp(req, url, convId) {
  const ctype = String(req.headers["content-type"] || "").toLowerCase();
  if (ctype.includes("application/json")) {
    const body = await readJsonBody(req);
    return handleUpload(convId, body);
  }
  const filename = url.searchParams.get("filename")
    || req.headers["x-filename"]
    || "upload.bin";
  const mimeType = url.searchParams.get("mimeType")
    || req.headers["x-mime-type"]
    || ctype
    || "";
  const workspace = url.searchParams.get("workspace")
    || req.headers["x-workspace"]
    || "";
  return handleStreamUpload(req, convId, { filename, mimeType, workspace });
}

function computeTranscriptEtag(id, payload, extraKey = "") {
  const conv = payload.conversation || {};
  const runState = (conv && conv.state && conv.state.runState) || payload.derivedState || "";
  const updateTime = (conv && conv.state && conv.state.updateTime) || "";
  const items = Array.isArray(payload.items) ? payload.items : [];
  const last = items.length ? items[items.length - 1] : null;
  const lastSteps = last?.activity?.steps || [];
  const lastStep = lastSteps.length ? lastSteps[lastSteps.length - 1] : null;
  const subSig = (payload.subagents || [])
    .map((s) => `${s.id}:${s.derivedState}:${s.stepCount}:${s.updateTime || ""}`)
    .join(",");
  const qVer = messageQueue.getVersion(id);
  const annModel = (conv?.annotations?.model || payload?.context?.activeModel || "");
  const tailKey = `${items.length}:${last?.kind || ""}:${last?.isLive ? 1 : 0}:${last?.text?.length || 0}:${lastSteps.length}:${lastStep?.status || ""}:${lastStep?.output?.length || 0}`;
  const raw = `${id}|${runState}|${updateTime}|${payload.totalSteps || 0}|${payload.derivedState || ""}|${payload.latestFocus || ""}|${tailKey}|${payload.media?.length || 0}|${payload.artifacts?.length || 0}|${subSig}|q:${qVer}|m:${annModel}|${extraKey}`;
  return `"tr-${crypto.createHash("sha1").update(raw).digest("base64url")}"`;
}

function compactTranscriptTurns(payload) {
  const items = Array.isArray(payload?.items) ? payload.items : [];
  if (!items.length) return payload;
  const tailKeepStart = Math.max(0, items.length - 3);
  const compactItems = items.map((it, idx) => {
    const isTail = idx >= tailKeepStart;
    if (isTail) return it;
    const fc = Array.isArray(it.filesChanged)
      ? it.filesChanged.map((f) => ({ ...f, diff: f.diff ? String(f.diff).slice(0, 320) : "" }))
      : it.filesChanged;
    const act = it.activity
      ? {
          ...it.activity,
          thoughts: Array.isArray(it.activity.thoughts)
            ? it.activity.thoughts.map((t) => String(t).slice(0, 320))
            : [],
          steps: Array.isArray(it.activity.steps)
            ? it.activity.steps.map((s) => ({
                ...s,
                args: s.args ? String(s.args).slice(0, 220) : "",
                output: s.output ? String(s.output).slice(0, 220) : "",
                diffSnippet: s.diffSnippet ? String(s.diffSnippet).slice(0, 280) : "",
              }))
            : [],
        }
      : it.activity;
    return { ...it, filesChanged: fc, activity: act };
  });
  const bg = Array.isArray(payload.backgroundTasks)
    ? payload.backgroundTasks.map((b) => ({ ...b, output: b.output ? String(b.output).slice(0, 400) : "" }))
    : payload.backgroundTasks;
  return { ...payload, items: compactItems, backgroundTasks: bg };
}

function sendTranscriptResp(res, req, id, payload, { cacheKey = "", allowEtag = true, compact = false } = {}) {
  const finalPayload = compact ? compactTranscriptTurns(payload) : payload;
  const etag = allowEtag ? computeTranscriptEtag(id, finalPayload, cacheKey) : "";
  if (allowEtag && req.headers["if-none-match"] === etag) {
    return sendNotModified(res, etag);
  }
  return sendJson(res, 200, finalPayload, req, etag ? { ETag: etag } : {});
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url || "/", `http://127.0.0.1:${config.port}`);
    const pathname = url.pathname;

    if (req.method === "GET" && pathname === "/health") {
      const curLs = getLiveLsEnv();
      const codexRunning = Array.from(codexManager.liveByRawId.values()).filter((s) => s.running).length;
      const claudeRunning = Array.from(claudeManager.liveByRawId.values()).filter((s) => s.running).length;
      return sendJson(res, 200, {
        ok: true,
        bridge: "antigravity-native",
        authenticated: isAuthorized(req),
        lsConnected: Boolean(curLs.lsAddress && curLs.csrfToken),
        codexEnabled: codexManager.isConfigured(),
        claudeEnabled: claudeManager.isConfigured(),
        codexRunningCount: codexRunning,
        claudeRunningCount: claudeRunning,
        ...acpManager.getStatusSummary(),
        ts: new Date().toISOString(),
      });
    }

    if (pathname.startsWith("/api/") && !isAuthorized(req)) {
      return sendJson(res, 401, { error: "Unauthorized" });
    }

    if (req.method === "GET" && pathname === "/api/workspaces") {
      await Promise.allSettled([
        codexManager.isConfigured() && codexManager.metaByRawId.size === 0
          ? codexManager.listThreads({ limit: 35, archived: false }) : Promise.resolve(),
        claudeManager.isConfigured() && claudeManager.metaByRawId.size === 0
          ? claudeManager.listSessions({ limit: 45, archived: false }) : Promise.resolve(),
      ]);
      return sendJson(res, 200, buildWorkspacesDirectory());
    }

    if (pathname === "/api/models/providers") {
      res.setHeader("Cache-Control", "no-store");
      if (req.method !== "GET") return sendJson(res, 405, { error: "Model catalogue is read-only." });
      if (url.searchParams.get("refresh") === "1") {
        acpManager.modelsFetchedAt = 0;
        if (typeof providerModels.invalidate === "function") providerModels.invalidate();
      }
      return sendJson(res, 200, await providerModels());
    }

    if (pathname === "/api/provider-history/page") {
      res.setHeader("Cache-Control", "no-store");
      if (req.method !== "GET") return sendJson(res, 405, { error: "Provider history is read-only." });
      const provider = url.searchParams.get("provider") || "";
      const archived = url.searchParams.get("archived") === "true";
      const cursor = url.searchParams.get("cursor") || "";
      try {
        if (provider === "codex" && codexManager.isConfigured()) {
          const page = await codexManager.listThreads({ cursor, limit: 30, archived });
          return sendJson(res, 200, { conversations: page.rows, nextCursor: page.nextCursor, warning: "", truncated: false });
        }
        if (provider === "claude" && claudeManager.isConfigured()) {
          const page = await claudeManager.listSessions({ limit: 50, offset: /^\d+$/.test(cursor) ? Number(cursor) : 0, archived });
          return sendJson(res, 200, { conversations: page.rows, nextCursor: page.nextCursor, warning: "", truncated: false });
        }
        const page = await nativeProviderHistory.list(provider, { archived, cursor });
        return sendJson(res, 200, { conversations: page.rows, nextCursor: page.nextCursor, warning: page.warning, truncated: page.truncated });
      } catch (err) {
        return sendJson(res, err.statusCode || 503, { error: err.statusCode ? err.message : "Provider history unavailable." });
      }
    }

    // CLAUDE_RICH_V1: locally persisted image bytes; never fetch/write files or remote URLs.
    const claudeAttachment = pathname.match(/^\/api\/conversations\/([^/]+)\/attachments\/([A-Za-z0-9_-]{24})$/);
    if (claudeAttachment && isNativeClaudeId(decodeURIComponent(claudeAttachment[1]))) {
      if (req.method !== "GET") return sendJson(res, 405, { error: "Provider attachments are read-only." });
      const id = decodeURIComponent(claudeAttachment[1]);
      const image = claudeManager.readAttachment(id, claudeAttachment[2]) || nativeProviderHistory.readClaudeAttachment(id, claudeAttachment[2]);
      if (!image) return sendJson(res, 404, { error: "Provider attachment unavailable." });
      res.writeHead(200, {
        "Content-Type": image.mime,
        "Content-Length": image.bytes.length,
        "Cache-Control": "private, no-store",
        "X-Content-Type-Options": "nosniff",
        "Content-Disposition": "inline",
      });
      return res.end(image.bytes);
    }

    // Static opt-in snapshot transcripts remain strictly read-only.
    const providerRoute = pathname.match(/^\/api\/conversations\/([^/]+)(?:\/(.*))?$/);
    if (providerRoute && isStaticSnapshotProviderId(decodeURIComponent(providerRoute[1]))) {
      if (req.method !== "GET" || providerRoute[2] !== "transcript") {
        return sendJson(res, 405, { error: "Provider history is read-only." });
      }
      const providerId = decodeURIComponent(providerRoute[1]);
      res.setHeader("Cache-Control", "no-store");
      let transcript;
      try { transcript = await providerHistory.read(providerId); }
      catch (err) { return sendJson(res, err.statusCode || 503, { error: err.statusCode ? err.message : "Provider transcript unavailable." }); }
      return transcript ? sendJson(res, 200, transcript) : sendJson(res, 404, { error: "Selected provider transcript is unavailable." });
    }

    if (req.method === "GET" && pathname === "/api/conversations") {
      const includeArchived = url.searchParams.get("includeArchived") === "true";
      const pageSize = Math.min(100, Math.max(1, Number(url.searchParams.get("pageSize") || 25)));
      const view = includeArchived ? "archive" : "active";
      const reads = [[
        "Antigravity", readChatFeed("desktop:" + view + ":" + pageSize,
          () => callConversationService("ListConversations", { pageSize, includeArchived },
            AbortSignal.timeout(30000))),
      ]];
      if (codexManager.isConfigured() || claudeManager.isConfigured()) {
        if (codexManager.isConfigured()) {
          reads.push(["Codex", readChatFeed("codex:" + view, async () => {
            const active = await codexManager.listThreads({ limit: 35, archived: false });
            const arch = includeArchived
              ? await codexManager.listThreads({ limit: 25, archived: true }).catch(() => ({ rows: [] }))
              : { rows: [] };
            return { rows: [...active.rows, ...arch.rows], nextCursors: { codex: active.nextCursor || "" } };
          })]);
        }
        if (claudeManager.isConfigured()) {
          reads.push(["Claude Code", readChatFeed("claude:" + view, async () => {
            const active = await claudeManager.listSessions({ limit: 45, archived: false });
            const arch = includeArchived
              ? await claudeManager.listSessions({ limit: 25, archived: true }).catch(() => ({ rows: [] }))
              : { rows: [] };
            return { rows: [...active.rows, ...arch.rows], nextCursors: { claude: active.nextCursor || "" } };
          })]);
        }
        reads.push(["Local history", readChatFeed("legacy", () => providerHistory.list())]);
      } else {
        reads.push(["Local history", readChatFeed("native:" + view, async () => {
          const merged = await nativeProviderHistory.mergedFirstPage(providerHistory);
          if (!includeArchived || !nativeCodex) return merged;
          const archived = await nativeProviderHistory.list("codex", { archived: true }).catch(() => null);
          if (!archived) return merged;
          return {
            rows: [...merged.rows, ...archived.rows],
            nextCursors: { ...merged.nextCursors, codex: archived.nextCursor || "" },
            errors: [...merged.errors, ...(archived.warning ? [archived.warning] : [])],
          };
        })]);
      }
      const [desktop, ...providers] = await Promise.all(reads.map(async ([label, read]) => ({ label, ...await read })));
      const results = [desktop, ...providers];
      const errors = [...nativeSetupErrors];
      const nextCursors = { codex: "", claude: "" };
      const nativeRows = [];
      for (const result of results) {
        if (result.delayed) errors.push(result.label + " is still syncing");
        else if (!result.available && result.label === "Antigravity") errors.push("Antigravity history unavailable");
      }
      for (const result of providers) {
        if (!result.available) continue;
        nativeRows.push(...(result.data.rows || []));
        errors.push(...(result.data.errors || []));
        Object.assign(nextCursors, result.data.nextCursors);
      }
      const data = desktop.available ? desktop.data : {};
      const localDesktopRows = !desktop.available && !includeArchived ? localGeminiHistory.list().slice(0, pageSize) : [];
      if (localDesktopRows.length) errors.push("Gemini: showing locally stored history while live sync is unavailable");
      const feedStatus = results.some(result => result.delayed || !result.available) ? "partial" : "ready";
      const convs = Array.isArray(data.conversations) ? data.conversations : [];
      scheduleDesktopFeedPreviews(convs);
      const enriched = enrichDesktopConversations(convs, {
        parseQuick: parseTranscriptQuick,
        deriveStatusMetadata,
        quickCache,
        desktopFeedPreviews,
        providerAnnotations,
        extraConvIds: feedCoordinator.recentlyTouchedIds,
      }).map((c) => {
        const norm = normalizeDesktopConversation(c);
        if (norm.id) lruSet(desktopConvCache, norm.id, norm, 250);
        return norm;
      });
      const acpItems = acpManager.listConversationsAsBridgeItems(includeArchived).map((item) => ({
        ...item,
        provider: "gemini",
        providerLabel: "Gemini ACP",
      }));
      const existingDesktopIds = new Set([...acpItems, ...enriched].map(c=>c.id));
      const localCandidates = localDesktopRows.filter((c) => !existingDesktopIds.has(c.id));
      scheduleDesktopFeedPreviews(localCandidates);
      const localWithPreview = enrichDesktopConversations(localCandidates, {
        parseQuick: parseTranscriptQuick,
        deriveStatusMetadata,
        quickCache,
        desktopFeedPreviews,
        providerAnnotations,
        extraConvIds: feedCoordinator.recentlyTouchedIds,
      }).map((c) => normalizeDesktopConversation(c, { providerLabel: c.providerLabel || "Gemini (local history)" }));
      const allConvs = [...acpItems, ...enriched, ...localWithPreview, ...nativeRows].map((c) => {
        const qCount = messageQueue.getQueue(c.id).items.length;
        return qCount > 0 ? { ...c, queuedCount: qCount } : c;
      });
      const payload = {
        conversations: allConvs,
        feedStatus,
        providerHistoryErrors: errors,
        providerHistoryNextCursors: nextCursors,
        nextPageToken: data.nextPageToken || "",
      };
      const listEtag = '"list-' + crypto.createHash("sha256").update(JSON.stringify(payload)).digest("base64url") + '"';
      if (req.headers["if-none-match"] === listEtag) return sendNotModified(res, listEtag);
      return sendJson(res, 200, payload, req, { ETag: listEtag });
    }

    if (req.method === "GET" && pathname === "/api/search") {
      const q = url.searchParams.get("q") || "";
      const { rows, errors } = await providerHistory.list();
      const [desktopRes, codexHits, claudeHits] = await Promise.all([
        callConversationService("ListConversations", { pageSize: 80, includeArchived: true }).catch(() => null),
        codexManager.isConfigured() ? codexManager.search(q, 20).catch(() => []) : Promise.resolve([]),
        claudeManager.isConfigured() ? claudeManager.search(q, 20).catch(() => []) : Promise.resolve([]),
      ]);
      if (!desktopRes && !rows.length && !errors.length && !codexHits.length && !claudeHits.length) {
        throw new Error("Search backends unavailable");
      }
      const convs = Array.isArray(desktopRes?.conversations) ? desktopRes.conversations : [];
      const results = searchConversationsFullText(convs, q).map((r) => ({ ...r, provider: "gemini", providerLabel: "Gemini" }));
      const term = q.toLowerCase().trim();
      const staticHits = term ? rows.filter((c) => [c.providerLabel, c.annotations.title, c.state.summary].some((x) => x.toLowerCase().includes(term))) : [];
      return sendJson(res, 200, { results: [...results, ...codexHits, ...claudeHits, ...staticHits] });
    }

    if (req.method === "GET" && pathname === "/api/events") {
      sseHub.addClient(req, res, url.searchParams.get("convId") || "");
      return;
    }

    if (req.method === "GET" && pathname === "/api/usage/providers") {
      res.setHeader("Cache-Control", "no-store");
      return sendJson(res, 200, await buildEnrichedProviderUsage());
    }

    if (req.method === "POST" && pathname === "/api/usage/providers/probe") {
      res.setHeader("Cache-Control", "no-store");
      if (claudeManager.isConfigured()) {
        await claudeManager.probeRateLimits({ force: true }).catch(() => {});
      }
      return sendJson(res, 200, await buildEnrichedProviderUsage());
    }

    if (req.method === "POST" && pathname === "/api/usage/antigravity/claim-reset") {
      const body = await readJsonBody(req);
      try {
        const claim = await claimAntigravityBankedReset({
          resolveEnv: () => {
            lsEnv = resolveLsEnv();
            return lsEnv;
          },
          resetId: body.resetId || "",
          project: body.project || "",
        });
        const usage = await buildEnrichedProviderUsage();
        return sendJson(res, 200, { ok: true, claim, ...usage });
      } catch (err) {
        return sendJson(res, err?.statusCode || 400, { error: err?.message || "Failed to claim quota reset" });
      }
    }

    if (req.method === "GET" && pathname === "/api/usage") {
      let convs = [];
      try {
        const desktop = await readChatFeed("desktop:active:25", () =>
          callConversationService("ListConversations", { pageSize: 25, includeArchived: false },
            AbortSignal.timeout(30000)));
        convs = desktop.available && Array.isArray(desktop.data?.conversations)
          ? desktop.data.conversations
          : [];
      } catch {}
      const claudeMeta = await getClaudePlanCached();
      const summary = computeUsageSummary(convs, claudeMeta.plan);
      return sendJson(res, 200, summary);
    }

    if (req.method === "POST" && (pathname === "/api/uploads" || pathname === "/api/files/upload")) {
      try {
        return sendJson(res, 200, await processUploadHttp(req, url, ""));
      } catch (err) {
        return sendJson(res, err?.statusCode || 400, { error: err?.message || "Upload failed" });
      }
    }

    if (req.method === "GET" && pathname === "/api/files") {
      const q = url.searchParams.get("q") || "";
      const cwd = url.searchParams.get("cwd") || "";
      const dir = url.searchParams.get("dir") || "";
      const scope = url.searchParams.get("scope") || "all";
      return sendJson(res, 200, await listWorkspaceFiles("_workspace", q, { cwd, dir, scope }));
    }

    if (req.method === "POST" && pathname === "/api/conversations") {
      const body = await readJsonBody(req);
      const promptText = String(body.prompt || "").trim();
      const split = splitAttachmentInputs(body.attachments);
      if (!promptText && !split.allPaths.length) return sendJson(res, 400, { error: "prompt is required" });

      const targetProvider = String(body.provider || body.mode || "").toLowerCase().trim();
      const resolvedCwd = resolveWorkspaceCwd(body);

      if (targetProvider === "codex") {
        if (!codexManager.isConfigured()) {
          return sendJson(res, 503, { error: "Codex executable is not configured on bridge." });
        }
        const created = await codexManager.createSession({
          cwd: resolvedCwd,
          title: body.title,
          prompt: promptText + formatAttachmentsPrompt(split.codexPromptFiles),
          model: body.model || "",
          reasoningEffort: body.effort || body.reasoningEffort || "",
          approvalMode: body.approvalMode || "ask",
          images: split.codexImages,
        });
        readChatFeed.invalidate();
        sseHub.emit("conversations_dirty", { convId: created?.conversationId || created?.conversation?.id || "" });
        return sendJson(res, 200, created);
      }

      if (targetProvider === "claude" || targetProvider === "claude-code") {
        if (!claudeManager.isConfigured()) {
          return sendJson(res, 503, { error: "Claude Code runtime is not configured on bridge." });
        }
        const created = await claudeManager.createSession({
          cwd: resolvedCwd,
          title: body.title,
          prompt: promptText + formatAttachmentsPrompt(split.claudePromptFiles),
          model: body.model || "",
          reasoningEffort: body.effort || body.reasoningEffort || "",
          approvalMode: body.approvalMode || "ask",
          images: split.claudeImages,
        });
        readChatFeed.invalidate();
        sseHub.emit("conversations_dirty", { convId: created?.conversationId || created?.conversation?.id || "" });
        return sendJson(res, 200, created);
      }

      const fullPrompt = promptText + formatAttachmentsPrompt(body.attachments);
      if (targetProvider === "acp") {
        const acpRes = await acpManager.createSession({
          cwd: resolvedCwd,
          title: body.title,
          prompt: fullPrompt,
          model: body.model || "orchestrator",
        });
        readChatFeed.invalidate();
        sseHub.emit("conversations_dirty", { convId: acpRes?.conversationId || acpRes?.conversation?.id || "" });
        return sendJson(res, 200, acpRes);
      }

      const payload = {
        model: body.model || "gemini-4-neon-high",
        prompt: [{ text: fullPrompt }],
      };
      if (body.title && String(body.title).trim()) payload.title = String(body.title).trim();
      if (body.projectId && String(body.projectId).trim()) payload.projectId = String(body.projectId).trim();
      else if (body.cwd && path.dirname(resolvedCwd).toLowerCase() === path.resolve(SCRATCH_ROOT).toLowerCase()) {
        payload.projectId = path.basename(resolvedCwd);
      }
      if (Array.isArray(body.tags) && body.tags.length) payload.tags = body.tags;
      const data = await createConversationWithFallback(payload);
      readChatFeed.invalidate("desktop:");
      const newConvId = data?.conversationId || data?.conversation?.id || "";
      const normConv = normalizeDesktopConversation(data?.conversation || (data?.id ? data : {}), {
        id: newConvId,
        title: payload.title || promptText.slice(0, 72),
        model: payload.model,
        projectId: payload.projectId || "",
        runState: "RUN_STATE_RUNNING",
        updateTime: new Date().toISOString(),
        telemetry: {
          activeModel: payload.model,
          derivedState: "running",
          statusLabel: "Working",
          isWorking: true,
          activeSinceMs: Date.now(),
        },
      });
      if (newConvId) {
        lruSet(desktopConvCache, newConvId, normConv, 250);
        sseHub.emit("conversations_dirty", { convId: newConvId });
      }
      return sendJson(res, 200, {
        ...data,
        ...(newConvId ? { conversationId: newConvId, conversation: normConv } : {}),
      });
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
      try {
        return sendJson(res, 200, await processUploadHttp(req, url, id));
      } catch (err) {
        return sendJson(res, err?.statusCode || 400, { error: err?.message || "Upload failed" });
      }
    }

    const transcriptMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/transcript$/);
    if (req.method === "GET" && transcriptMatch) {
      const id = decodeURIComponent(transcriptMatch[1]);
      const cursor = url.searchParams.get("cursor") || "";
      const limit = Number(url.searchParams.get("limit") || 0) || undefined;
      const compact = url.searchParams.get("compact") === "1";
      if (id.startsWith("acp:")) {
        return sendTranscriptResp(res, req, id, { ...acpManager.getTranscriptPayload(id), queue: messageQueue.getQueue(id) }, { compact });
      }
      if (isNativeCodexId(id)) {
        if (codexManager.isConfigured()) {
          const payload = await codexManager.getTranscriptPayload(id, { cursor, limit });
          delete payload.referencedPaths;
          payload.queue = messageQueue.getQueue(id);
          return sendTranscriptResp(res, req, id, payload, { allowEtag: !cursor, cacheKey: `codex:${limit || 10}:${compact ? 1 : 0}`, compact });
        }
        res.setHeader("Cache-Control", "no-store");
        const ro = await nativeProviderHistory.read(id, { cursor });
        return ro ? sendJson(res, 200, { ...ro, queue: messageQueue.getQueue(id) }) : sendJson(res, 404, { error: "Codex transcript unavailable." });
      }
      if (isNativeClaudeId(id)) {
        if (claudeManager.isConfigured()) {
          const payload = await claudeManager.getTranscriptPayload(id, { cursor, limit });
          delete payload.referencedPaths;
          payload.queue = messageQueue.getQueue(id);
          return sendTranscriptResp(res, req, id, payload, { allowEtag: !cursor, cacheKey: `claude:${limit || 80}:${compact ? 1 : 0}`, compact });
        }
        res.setHeader("Cache-Control", "no-store");
        const ro = await nativeProviderHistory.read(id, { cursor });
        return ro ? sendJson(res, 200, { ...ro, queue: messageQueue.getQueue(id) }) : sendJson(res, 404, { error: "Claude transcript unavailable." });
      }
      const afterStep = Number(url.searchParams.get("afterStep") ?? -1);
      let lsOk = false;
      const convData = await callConversationService("GetConversation", { conversationId: id }, AbortSignal.timeout(4500))
        .then((resp) => {
          lsOk = true;
          return resp;
        })
        .catch(() => ({}));
      const rawLsConv = convData.conversation || (convData.id ? convData : null);
      const cachedConv = desktopConvCache.get(id) || localGeminiHistory.find(id) || null;
      let conv = normalizeDesktopConversation(rawLsConv || cachedConv || {}, { id });
      if (lsOk && rawLsConv) {
        lruSet(desktopConvCache, id, conv, 250);
      }
      let runState = (conv && conv.state && conv.state.runState) || "RUN_STATE_IDLE";
      if (!lsOk && runState !== "RUN_STATE_RUNNING") {
        const quick = parseTranscriptQuick(id, cachedConv?.state?.runState || "RUN_STATE_IDLE");
        const freshMs = quick.logMtimeMs ? (Date.now() - quick.logMtimeMs) : Infinity;
        if (quick.isPendingTurnActivity && freshMs < 30_000) {
          runState = "RUN_STATE_RUNNING";
          conv = normalizeDesktopConversation(conv, { runState });
        }
      }
      const afterStepVal = Number.isFinite(afterStep) ? afterStep : -1;
      const parsed = parseTranscriptFull(id, afterStepVal, runState, {
        recentFullOnly: afterStepVal === -1 && Boolean(limit) && !cursor,
      });

      if (parsed.subagents && parsed.subagents.length > 0) {
        parsed.subagents = parsed.subagents.map((s) => {
          if (!s?.id) return s;
          const quick = parseTranscriptQuick(s.id, "RUN_STATE_IDLE");
          return {
            ...s,
            status: quick.stepCount ? quick.statusLabel : s.status,
            derivedState: quick.stepCount ? quick.derivedState : s.derivedState,
            focus: quick.currentFocus || quick.lastReplySnippet || s.focus,
            stepCount: quick.stepCount || s.stepCount || 0,
          };
        });
      }

      const desktopAnn = providerAnnotations.get(id) || {};
      if (desktopAnn.model && parsed.context && !parsed.context.activeModel) {
        parsed.context.activeModel = desktopAnn.model;
      }
      conv = normalizeDesktopConversation(conv, {
        id,
        runState,
        telemetry: {
          activeModel: parsed.context?.activeModel || conv?.annotations?.model || "",
          currentFocus: parsed.latestFocus || "",
          derivedState: parsed.derivedState || "idle",
          statusLabel: parsed.statusLabel || "Idle",
          statusDetail: parsed.statusDetail || "",
          isWorking: parsed.derivedState === "running",
          activeSinceMs: parsed.activeSinceMs || 0,
          stepCount: parsed.totalSteps || 0,
        },
      });

      let pagedItems = parsed.items;
      let nextCursor = "";
      let hasMoreOlder = false;
      if (afterStep === -1 && (limit || cursor)) {
        const allItems = Array.isArray(parsed.items) ? parsed.items : [];
        const pageLimit = Math.max(8, Math.min(Number(limit) || 24, 150));
        const endIdx = cursor && /^\d+$/.test(cursor) ? Math.min(allItems.length, Number(cursor)) : allItems.length;
        const startIdx = Math.max(0, endIdx - pageLimit);
        pagedItems = allItems.slice(startIdx, endIdx);
        nextCursor = startIdx > 0 ? String(startIdx) : "";
        hasMoreOlder = startIdx > 0;
      }

      const queueState = messageQueue.getQueue(id);
      const payloadOut = {
        conversation: conv,
        pendingPermissions: [],
        queue: queueState,
        isWorking: parsed.derivedState === "running",
        ...parsed,
        items: pagedItems,
        nextCursor,
        hasMoreOlder,
      };
      delete payloadOut.referencedPaths;
      return sendTranscriptResp(res, req, id, payloadOut, {
        allowEtag: afterStep === -1 && !cursor,
        cacheKey: `gem:${limit || "all"}:${compact ? 1 : 0}`,
        compact,
      });
    }

    const fileMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/file$/);
    if ((req.method === "GET" || req.method === "HEAD" || req.method === "DELETE") && fileMatch) {
      const id = decodeURIComponent(fileMatch[1]);
      const reqPath = url.searchParams.get("path") || "";
      const explicitCwd = url.searchParams.get("cwd") || "";
      const rawMode = url.searchParams.get("raw") === "1";
      const thumbMode = url.searchParams.get("thumb") === "1";
      if (!reqPath) return sendJson(res, 400, { error: "path query parameter is required" });

      let candidate = fileUriToLocalPath(reqPath);
      if (!path.isAbsolute(candidate)) {
        candidate = path.join(BRAIN_ROOT, safeConvDirName(id), candidate);
      }
      const wsInfo = (id === "_mobile_uploads" || id === "_workspace")
        ? await getConvWorkspaceInfo(id, explicitCwd)
        : await getConvWorkspaceInfo(id, explicitCwd);
      if (!isPathAllowedForConv(id, candidate, wsInfo.referencedPaths, wsInfo.roots)) {
        return sendJson(res, 403, { error: "Access denied for path outside conversation scope" });
      }
      const resolved = path.resolve(candidate);
      if (!fs.existsSync(resolved) || !fs.statSync(resolved).isFile()) {
        return sendJson(res, 404, { error: "File not found" });
      }
      if (req.method === "DELETE") {
        const cmpRes = process.platform === "win32" ? resolved.toLowerCase() : resolved;
        const uploadDirs = [
          ...getMobileUploadsDirsForConv(id).map((u) => u.dir),
          ...wsInfo.roots.map((r) => path.resolve(path.join(r, ".cybr-uploads"))),
        ];
        const canDelete = uploadDirs.some((d) => {
          const cd = process.platform === "win32" ? path.resolve(d).toLowerCase() : path.resolve(d);
          return cmpRes.startsWith(cd + path.sep);
        });
        if (!canDelete) {
          return sendJson(res, 403, { error: "Only uploaded files can be deleted from mobile" });
        }
        fs.unlinkSync(resolved);
        return sendJson(res, 200, { ok: true, deleted: resolved });
      }

      const st = fs.statSync(resolved);
      const ext = path.extname(resolved).toLowerCase();
      const mimeType = MIME_BY_EXT[ext] || "application/octet-stream";

      if (thumbMode) {
        if (IMAGE_EXTS.has(ext) || ext === ".svg") {
          res.writeHead(200, {
            "Content-Type": mimeType,
            "Content-Length": st.size,
            "Cache-Control": "private, max-age=3600",
          });
          if (req.method === "HEAD") return res.end();
          const stream = fs.createReadStream(resolved);
          stream.on("error", () => { try { res.destroy(); } catch {} });
          res.on("close", () => stream.destroy());
          return stream.pipe(res);
        }
        if (VIDEO_EXTS.has(ext)) {
          const thumbPath = await getOrCreateVideoThumb(resolved, st);
          if (thumbPath && fs.existsSync(thumbPath)) {
            const tst = fs.statSync(thumbPath);
            res.writeHead(200, {
              "Content-Type": "image/jpeg",
              "Content-Length": tst.size,
              "Cache-Control": "private, max-age=3600",
            });
            if (req.method === "HEAD") return res.end();
            const stream = fs.createReadStream(thumbPath);
            stream.on("error", () => { try { res.destroy(); } catch {} });
            res.on("close", () => stream.destroy());
            return stream.pipe(res);
          }
          return sendJson(res, 404, { error: "Thumbnail unavailable" });
        }
        return sendJson(res, 404, { error: "No thumbnail for file type" });
      }

      if (rawMode) {
        const rangeHeader = req.headers.range;
        if (rangeHeader && String(rangeHeader).startsWith("bytes=")) {
          const spec = String(rangeHeader).slice(6).split(",")[0].trim();
          const dashIdx = spec.indexOf("-");
          let start = NaN;
          let end = NaN;
          if (dashIdx >= 0 && st.size > 0) {
            const startStr = spec.slice(0, dashIdx).trim();
            const endStr = spec.slice(dashIdx + 1).trim();
            if (startStr === "" && endStr !== "") {
              const suffixLen = Number(endStr);
              if (Number.isFinite(suffixLen) && suffixLen > 0) {
                start = Math.max(0, st.size - suffixLen);
                end = st.size - 1;
              }
            } else if (startStr !== "") {
              start = Number(startStr);
              end = endStr === "" ? (st.size - 1) : Math.min(st.size - 1, Number(endStr));
            }
          }
          if (!Number.isFinite(start) || !Number.isFinite(end) || start < 0 || start > end || end >= st.size || st.size === 0) {
            res.writeHead(416, { "Content-Range": `bytes */${st.size}` });
            return res.end();
          }
          res.writeHead(206, {
            "Content-Type": mimeType,
            "Accept-Ranges": "bytes",
            "Content-Range": `bytes ${start}-${end}/${st.size}`,
            "Content-Length": end - start + 1,
            "Cache-Control": "private, max-age=120",
          });
          if (req.method === "HEAD") return res.end();
          const stream = fs.createReadStream(resolved, { start, end });
          stream.on("error", () => { try { res.destroy(); } catch {} });
          res.on("close", () => stream.destroy());
          return stream.pipe(res);
        }

        res.writeHead(200, {
          "Content-Type": mimeType,
          "Accept-Ranges": "bytes",
          "Content-Length": st.size,
          "Cache-Control": "private, max-age=120",
        });
        if (req.method === "HEAD") return res.end();
        const stream = fs.createReadStream(resolved);
        stream.on("error", () => { try { res.destroy(); } catch {} });
        res.on("close", () => stream.destroy());
        return stream.pipe(res);
      }

      const isImage = IMAGE_EXTS.has(ext) || ext === ".svg";
      const isPdf = ext === ".pdf";
      const isVideo = VIDEO_EXTS.has(ext);
      const isAudio = AUDIO_EXTS.has(ext);
      if (isImage || isPdf || isVideo || isAudio) {
        const urlPath = `/api/conversations/${encodeURIComponent(id)}/file?path=${encodeURIComponent(resolved)}&raw=1`;
        const thumbUrlPath = isVideo
          ? `/api/conversations/${encodeURIComponent(id)}/file?path=${encodeURIComponent(resolved)}&thumb=1`
          : (isImage ? urlPath : "");
        return sendJson(res, 200, {
          name: path.basename(resolved),
          path: resolved,
          mimeType,
          sizeBytes: st.size,
          isImage,
          isPdf,
          isVideo,
          isAudio,
          isBinary: true,
          urlPath,
          thumbUrlPath,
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
        isVideo: false,
        isAudio: false,
        isBinary: false,
        truncated: st.size > maxBytes,
        thumbUrlPath: "",
        content: text,
      });
    }

    const filesListMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/files$/);
    if (req.method === "GET" && filesListMatch) {
      const id = decodeURIComponent(filesListMatch[1]);
      const q = url.searchParams.get("q") || "";
      const cwd = url.searchParams.get("cwd") || "";
      const dir = url.searchParams.get("dir") || "";
      const scope = url.searchParams.get("scope") || "all";
      return sendJson(res, 200, await listWorkspaceFiles(id, q, { cwd, dir, scope }));
    }

    const gitMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/git$/);
    if (req.method === "GET" && gitMatch) {
      const id = decodeURIComponent(gitMatch[1]);
      const repos = await inspectGitWorkspace(id);
      return sendJson(res, 200, { repos });
    }

    const gitActionMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/git\/action$/);
    if (req.method === "POST" && gitActionMatch) {
      const id = decodeURIComponent(gitActionMatch[1]);
      const body = await readJsonBody(req);
      const { roots } = await getConvWorkspaceInfo(id);
      try {
        const result = await executeGitAction({
          roots,
          workspace: body.workspace || "",
          action: body.action || "",
          filePath: body.filePath || "",
          message: body.message || "",
          stageAll: Boolean(body.stageAll),
          branch: body.branch || "",
          confirm: body.confirm === true,
        });
        const repos = await inspectGitRepos(roots);
        sseHub.emit("transcript_dirty", { convId: id });
        return sendJson(res, 200, { ...result, repos });
      } catch (err) {
        return sendJson(res, err?.statusCode || 400, { error: err?.message || "Git action failed" });
      }
    }

    const taskLogMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/tasks\/([^/]+)\/log$/);
    if (req.method === "GET" && taskLogMatch) {
      const id = decodeURIComponent(taskLogMatch[1]);
      const taskId = decodeURIComponent(taskLogMatch[2]);
      const offsetParam = url.searchParams.get("offset");
      const offset = offsetParam !== null ? Number(offsetParam) : -1;
      const convDir = path.join(BRAIN_ROOT, safeConvDirName(id));
      const logData = parseTaskLogTail(convDir, taskId, { offset, maxBytes: 65536 });
      return sendJson(res, 200, logData);
    }

    const commandsListMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/commands$/);
    if (req.method === "GET" && commandsListMatch) {
      const id = decodeURIComponent(commandsListMatch[1]);
      if (isNativeCodexId(id)) {
        const revertPoints = codexManager.isConfigured() ? await codexManager.getRevertPoints(id).catch(() => []) : [];
        return sendJson(res, 200, listProviderCommands({ provider: "codex", revertPoints }));
      }
      if (isNativeClaudeId(id)) {
        const claudeCommands = claudeManager.isConfigured() ? await claudeManager.getSupportedCommands(id).catch(() => []) : [];
        return sendJson(res, 200, listProviderCommands({ provider: "claude", claudeCommands }));
      }
      return sendJson(res, 200, listProviderCommands({ provider: "gemini" }));
    }

    const subagentTranscriptMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/subagents\/([^/]+)\/transcript$/);
    if (req.method === "GET" && subagentTranscriptMatch) {
      const id = decodeURIComponent(subagentTranscriptMatch[1]);
      const subId = decodeURIComponent(subagentTranscriptMatch[2]);
      try {
        if (isNativeClaudeId(id) && claudeManager.isConfigured()) {
          return sendJson(res, 200, await claudeManager.getSubagentTranscript(id, subId));
        }
        if (isNativeCodexId(id) && codexManager.isConfigured()) {
          const targetId = isNativeCodexId(subId) ? subId : `provider:native:codex:${subId}`;
          const payload = await codexManager.getTranscriptPayload(targetId, { limit: 60 });
          delete payload.referencedPaths;
          return sendJson(res, 200, payload);
        }
        const subParsed = parseTranscriptFull(subId, -1, "RUN_STATE_IDLE");
        delete subParsed.referencedPaths;
        return sendJson(res, 200, { id: subId, ...subParsed });
      } catch (err) {
        return sendJson(res, err?.statusCode || 404, { error: err?.message || "Subagent transcript unavailable" });
      }
    }

    const subagentsMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/subagents$/);
    if (req.method === "GET" && subagentsMatch) {
      const id = decodeURIComponent(subagentsMatch[1]);
      if (isNativeClaudeId(id) && claudeManager.isConfigured()) {
        return sendJson(res, 200, { subagents: await claudeManager.getSubagents(id) });
      }
      if (isNativeCodexId(id) && codexManager.isConfigured()) {
        const tr = await codexManager.getTranscriptPayload(id, { limit: 25 }).catch(() => ({ subagents: [] }));
        return sendJson(res, 200, { subagents: tr.subagents || [] });
      }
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
      const isImage = IMAGE_EXTS.has(ext) || ext === ".svg";
      const isPdf = ext === ".pdf";
      const isVideo = VIDEO_EXTS.has(ext);
      const isAudio = AUDIO_EXTS.has(ext);
      if (isImage || isPdf || isVideo || isAudio) {
        const st = fs.statSync(fullPath);
        const urlPath = `/api/conversations/${encodeURIComponent(id)}/file?path=${encodeURIComponent(fullPath)}&raw=1`;
        const thumbUrlPath = isVideo
          ? `/api/conversations/${encodeURIComponent(id)}/file?path=${encodeURIComponent(fullPath)}&thumb=1`
          : (isImage ? urlPath : "");
        return sendJson(res, 200, {
          name: path.basename(fullPath),
          path: fullPath,
          mimeType: MIME_BY_EXT[ext] || "application/octet-stream",
          sizeBytes: st.size,
          isImage,
          isPdf,
          isVideo,
          isAudio,
          urlPath,
          thumbUrlPath,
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
      let out;
      if (isNativeCodexId(id) && codexManager.isConfigured()) {
        out = codexManager.resolvePermission(id, body.requestId, body);
      } else if (isNativeClaudeId(id) && claudeManager.isConfigured()) {
        out = claudeManager.resolvePermission(id, body.requestId, body);
      } else {
        out = acpManager.resolvePermission(id, body.requestId, body);
      }
      feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
      return sendJson(res, 200, out);
    }

    const btwMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/btw$/);
    if (req.method === "POST" && btwMatch) {
      const id = decodeURIComponent(btwMatch[1]);
      const body = await readJsonBody(req);
      let contextSummary = "";
      let cwd = SCRATCH_ROOT;
      if (isNativeCodexId(id) && codexManager.isConfigured()) {
        const ws = await codexManager.getWorkspaceRoot(id).catch(() => "");
        if (ws && fs.existsSync(ws)) cwd = ws;
        const tr = await codexManager.getTranscriptPayload(id, { limit: 8 }).catch(() => null);
        if (tr?.conversation) {
          contextSummary = `Title: ${tr.conversation.annotations.title}${tr.conversation.telemetry.lastReplySnippet ? "\nLatest reply: " + tr.conversation.telemetry.lastReplySnippet : ""}`;
        }
      } else if (isNativeClaudeId(id) && claudeManager.isConfigured()) {
        const ws = await claudeManager.getWorkspaceRoot(id).catch(() => "");
        if (ws && fs.existsSync(ws)) cwd = ws;
        const tr = await claudeManager.getTranscriptPayload(id, { limit: 16 }).catch(() => null);
        if (tr?.conversation) {
          contextSummary = `Title: ${tr.conversation.annotations.title}${tr.conversation.telemetry.lastReplySnippet ? "\nLatest reply: " + tr.conversation.telemetry.lastReplySnippet : ""}`;
        }
      } else if (id.startsWith("acp:")) {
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

    const queueItemMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/queue\/([^/]+)$/);
    if (queueItemMatch) {
      const id = decodeURIComponent(queueItemMatch[1]);
      const qid = decodeURIComponent(queueItemMatch[2]);
      if (req.method === "PATCH") {
        const body = await readJsonBody(req);
        try {
          if (body.action === "send_now" || body.action === "steer") {
            const removed = messageQueue.removeItem(id, qid);
            if (!removed.removed) return sendJson(res, 404, { error: "Queued message not found" });
            const item = removed.removed;
            const textToSend = typeof body.text === "string" && body.text.trim() ? body.text : item.text;
            try {
              const dispatched = await dispatchMessageToConversation(id, {
                prompt: textToSend,
                attachments: item.attachments,
                model: item.model,
                effort: item.effort,
                approvalMode: item.approvalMode,
                mode: body.action === "steer" ? "steer" : (item.mode || "send"),
              });
              feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
              return sendJson(res, 200, { ok: true, dispatched, queue: removed.queue });
            } catch (err) {
              messageQueue.requeueFront(id, item);
              return sendJson(res, err?.statusCode || 500, { error: err?.message || "Dispatch failed", queue: messageQueue.getQueue(id) });
            }
          }
          const result = messageQueue.updateItem(id, qid, {
            ...(typeof body.text === "string" || typeof body.prompt === "string" ? { text: body.text ?? body.prompt } : {}),
            ...(body.direction ? { direction: body.direction } : {}),
            ...(typeof body.index === "number" ? { index: body.index } : {}),
            ...(typeof body.mode === "string" ? { mode: body.mode } : {}),
          });
          feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
          return sendJson(res, 200, { ok: true, ...result });
        } catch (err) {
          return sendJson(res, err?.statusCode || 400, { error: err?.message || "Queue update failed" });
        }
      }
      if (req.method === "DELETE") {
        try {
          const result = messageQueue.removeItem(id, qid);
          feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
          return sendJson(res, 200, { ok: true, ...result });
        } catch (err) {
          return sendJson(res, err?.statusCode || 404, { error: err?.message || "Queue item not found" });
        }
      }
    }

    const queueMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/queue$/);
    if (queueMatch) {
      const id = decodeURIComponent(queueMatch[1]);
      if (req.method === "GET") {
        return sendJson(res, 200, { convId: id, ...messageQueue.getQueue(id) });
      }
      if (req.method === "POST") {
        const body = await readJsonBody(req);
        try {
          if (body.pauseQueue === true) messageQueue.setPaused(id, true);
          const result = messageQueue.enqueue(id, {
            text: body.prompt ?? body.text ?? "",
            attachments: Array.isArray(body.attachments) ? body.attachments : [],
            mode: body.mode || "send",
            model: body.model || "",
            effort: body.effort || body.reasoningEffort || "",
            approvalMode: body.approvalMode || "",
          });
          if (!result.queue.paused) {
            scheduleQueueDrain(id, 120);
          }
          feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
          return sendJson(res, 200, { ok: true, ...result });
        } catch (err) {
          return sendJson(res, err?.statusCode || 400, { error: err?.message || "Failed to enqueue message" });
        }
      }
      if (req.method === "PATCH") {
        const body = await readJsonBody(req);
        const paused = Boolean(body.paused);
        const queue = messageQueue.setPaused(id, paused);
        if (!paused) scheduleQueueDrain(id, 100);
        feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
        return sendJson(res, 200, { ok: true, queue });
      }
      if (req.method === "DELETE") {
        const queue = messageQueue.clearQueue(id);
        feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
        return sendJson(res, 200, { ok: true, queue });
      }
    }

    const commandMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/command$/);
    if (req.method === "POST" && commandMatch) {
      const id = decodeURIComponent(commandMatch[1]);
      const body = await readJsonBody(req);
      const cmd = String(body.command || "").trim().toLowerCase().replace(/^\/+/, "");
      try {
        if (cmd === "compact") {
          if (isNativeCodexId(id) && codexManager.isConfigured()) {
            const out = await codexManager.compactThread(id);
            feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
            return sendJson(res, 200, out);
          }
          if (isNativeClaudeId(id) && claudeManager.isConfigured()) {
            const out = await claudeManager.compactSession(id);
            feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
            return sendJson(res, 200, out);
          }
          return sendJson(res, 400, { error: "/compact is supported on Codex and Claude Code sessions." });
        }
        if (cmd === "review") {
          if (isNativeCodexId(id) && codexManager.isConfigured()) {
            const out = await codexManager.reviewThread(id, {
              delivery: body.delivery || "inline",
              scope: body.scope || "uncommitted",
              branch: body.branch || "",
              commitSha: body.commitSha || "",
              instructions: body.instructions || body.args || "",
            });
            feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
            return sendJson(res, 200, out);
          }
          const prompt = body.args
            ? `Review these changes carefully and summarize bugs, edge cases, and fixes:\n${body.args}`
            : "Review all uncommitted git changes in this repository and summarize issues, bugs, and suggested fixes.";
          const dispatched = await dispatchMessageToConversation(id, { prompt });
          feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
          return sendJson(res, 200, { ok: true, command: "review", dispatched });
        }
        if (cmd === "revert") {
          if (isNativeCodexId(id) && codexManager.isConfigured()) {
            const out = await codexManager.revertThread(id, { beforeTurnId: body.beforeTurnId || body.turnId || "" });
            feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
            return sendJson(res, 200, out);
          }
          return sendJson(res, 400, { error: "/revert is supported on Codex threads." });
        }
        if (isNativeClaudeId(id) && claudeManager.isConfigured()) {
          const argStr = String(body.args || "").trim();
          const slashPrompt = `/${cmd}${argStr ? ` ${argStr}` : ""}`;
          const dispatched = await dispatchMessageToConversation(id, { prompt: slashPrompt });
          return sendJson(res, 200, { ok: true, command: cmd, dispatched });
        }
        return sendJson(res, 400, { error: `Unknown command: /${cmd}` });
      } catch (err) {
        return sendJson(res, err?.statusCode || 400, { error: err?.message || "Command execution failed" });
      }
    }

    const msgMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/message$/);
    if (req.method === "POST" && msgMatch) {
      const id = decodeURIComponent(msgMatch[1]);
      const body = await readJsonBody(req);
      try {
        const result = await dispatchMessageToConversation(id, body);
        quickCache.delete(id);
        readChatFeed.invalidate();
        sseHub.emit("transcript_dirty", { convId: id });
        sseHub.emit("conversations_dirty", { convId: id });
        return sendJson(res, 200, result);
      } catch (err) {
        return sendJson(res, err?.statusCode || 500, { error: err?.message || "Send failed" });
      }
    }

    const stopMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/stop$/);
    if (req.method === "POST" && stopMatch) {
      const id = decodeURIComponent(stopMatch[1]);
      if (messageQueue.getQueue(id).items.length > 0) {
        messageQueue.setPaused(id, true);
      }
      const qState = messageQueue.getQueue(id);
      if (isNativeCodexId(id)) {
        if (!codexManager.isConfigured()) return sendJson(res, 405, { error: "Codex runtime disabled." });
        const stopped = await codexManager.stopTurn(id);
        feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
        return sendJson(res, 200, { ...stopped, queue: qState });
      }
      if (isNativeClaudeId(id)) {
        if (!claudeManager.isConfigured()) return sendJson(res, 405, { error: "Claude Code runtime disabled." });
        const stopped = await claudeManager.stopTurn(id);
        feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
        return sendJson(res, 200, { ...stopped, queue: qState });
      }
      if (id.startsWith("acp:")) {
        const result = await acpManager.cancelSession(id);
        feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
        return sendJson(res, 200, { ...result, queue: qState });
      }
      const result = await runAgentApi([
        "send-message",
        "--title=Stop request",
        id,
        "[MOBILE_STOP] STOP IMMEDIATELY: Cancel your current task, cancel any active goal, and yield back to the user now without taking further actions.",
      ]);
      quickCache.delete(id);
      feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
      return sendJson(res, 200, { ok: true, conversationId: id, mode: "stop_signal_sent", result, queue: qState });
    }

    const followupMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/followup$/);
    if (req.method === "POST" && followupMatch) {
      const id = decodeURIComponent(followupMatch[1]);
      const body = await readJsonBody(req);
      const promptText = String(body.prompt || "").trim();
      const split = splitAttachmentInputs(body.attachments);

      if (isNativeCodexId(id)) {
        if (!codexManager.isConfigured()) return sendJson(res, 405, { error: "Codex runtime disabled." });
        const forked = await codexManager.forkThread(id, { model: body.model || "" });
        if (promptText || split.allPaths.length) {
          await codexManager.sendMessage(forked.conversationId, {
            text: promptText + formatAttachmentsPrompt(split.codexPromptFiles),
            model: body.model || "",
            reasoningEffort: body.effort || body.reasoningEffort || "",
            approvalMode: body.approvalMode || "",
            images: split.codexImages,
          });
        }
        readChatFeed.invalidate();
        sseHub.emit("conversations_dirty", { convId: forked.conversationId });
        return sendJson(res, 200, forked);
      }

      if (isNativeClaudeId(id)) {
        if (!claudeManager.isConfigured()) return sendJson(res, 405, { error: "Claude Code runtime disabled." });
        const forked = await claudeManager.forkSession(id, { title: body.title || "" });
        if (promptText || split.allPaths.length) {
          await claudeManager.sendMessage(forked.conversationId, {
            text: promptText + formatAttachmentsPrompt(split.claudePromptFiles),
            model: body.model || "",
            reasoningEffort: body.effort || body.reasoningEffort || "",
            approvalMode: body.approvalMode || "",
            images: split.claudeImages,
          });
        }
        readChatFeed.invalidate();
        sseHub.emit("conversations_dirty", { convId: forked.conversationId });
        return sendJson(res, 200, forked);
      }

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
        model: body.model || "gemini-4-neon-high",
        tags: ["mobile-followup"],
        prompt: [{ text: handoff }],
      };
      if (projectId && projectId !== "outside-of-project") {
        createPayload.projectId = projectId;
      }
      const created = await createConversationWithFallback(createPayload);
      readChatFeed.invalidate("desktop:");
      const followId = created?.conversationId || created?.conversation?.id || "";
      const normFollow = normalizeDesktopConversation(created?.conversation || (created?.id ? created : {}), {
        id: followId,
        title: createPayload.title,
        model: createPayload.model,
        projectId: projectId || "",
        runState: "RUN_STATE_RUNNING",
        updateTime: new Date().toISOString(),
        telemetry: {
          activeModel: createPayload.model,
          derivedState: "running",
          statusLabel: "Working",
          isWorking: true,
          activeSinceMs: Date.now(),
        },
      });
      if (followId) {
        lruSet(desktopConvCache, followId, normFollow, 250);
        sseHub.emit("conversations_dirty", { convId: followId });
      }
      return sendJson(res, 200, {
        ...created,
        ...(followId ? { conversationId: followId, conversation: normFollow } : {}),
      });
    }

    const handoffMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/handoff$/);
    if (req.method === "POST" && handoffMatch) {
      const id = decodeURIComponent(handoffMatch[1]);
      const body = await readJsonBody(req);
      const targetProvider = String(body.targetProvider || "").trim().toLowerCase();
      const targetModel = String(body.targetModel || "").trim();
      const targetEngine = String(body.targetEngine || "desktop").trim().toLowerCase();
      const userPrompt = String(body.prompt || "").trim();
      if (!targetProvider) return sendJson(res, 400, { error: "targetProvider is required" });

      let sourceTitle = id;
      let sourceProvider = isNativeCodexId(id) ? "Codex" : (isNativeClaudeId(id) ? "Claude Code" : (id.startsWith("acp:") ? "Antigravity ACP" : "Antigravity Gemini"));
      let sourceModel = "";
      let sourceTranscript = null;
      let sourceProjectId = "";
      let cwd = String(body.cwd || "").trim();

      try {
        if (isNativeCodexId(id) && codexManager.isConfigured()) {
          sourceTranscript = await codexManager.getTranscriptPayload(id);
          sourceTitle = sourceTranscript?.conversation?.annotations?.title || sourceTitle;
          sourceModel = sourceTranscript?.conversation?.metadata?.model || "";
        } else if (isNativeClaudeId(id) && claudeManager.isConfigured()) {
          sourceTranscript = await claudeManager.getTranscriptPayload(id);
          sourceTitle = sourceTranscript?.conversation?.annotations?.title || sourceTitle;
          sourceModel = sourceTranscript?.conversation?.metadata?.model || "";
        } else if (id.startsWith("acp:")) {
          sourceTranscript = acpManager.getTranscript(id);
          sourceTitle = sourceTranscript?.conversation?.annotations?.title || sourceTitle;
          sourceModel = sourceTranscript?.conversation?.metadata?.model || "";
        } else {
          const convResp = await callConversationService("GetConversation", { conversationId: id }).catch(() => null);
          const conv = convResp?.conversation || convResp;
          sourceTitle = conv?.annotations?.title || conv?.state?.summary || id;
          sourceProjectId = conv?.metadata?.projectId || "";
          const full = parseTranscriptFull(id, -1, conv?.state?.runState || "RUN_STATE_IDLE");
          sourceTranscript = { timeline: full?.timeline || [], conversation: conv };
          sourceModel = full?.telemetry?.lastModel || "";
        }
      } catch {}

      if (!cwd) {
        const wsInfo = await getConvWorkspaceInfo(id).catch(() => ({ roots: [] }));
        cwd = (wsInfo.roots && wsInfo.roots[0]) || os.homedir();
      }

      const handoffText = buildHandoffPrompt({
        sourceTitle,
        sourceProvider,
        sourceModel,
        cwd,
        transcript: sourceTranscript,
        userPrompt,
      });
      const newTitle = `${cleanTitle(sourceTitle, "Session")} · ${targetProvider === "codex" ? "Codex" : targetProvider === "claude" ? "Claude" : "Gemini"}`.slice(0, 72);

      if (targetProvider === "codex") {
        if (!codexManager.isConfigured()) return sendJson(res, 405, { error: "Codex runtime disabled." });
        const created = await codexManager.createThread({
          cwd,
          model: targetModel,
          reasoningEffort: body.effort || "",
          approvalMode: body.approvalMode || "ask",
          prompt: handoffText,
          title: newTitle,
        });
        sseHub.emit("conversations_dirty", { convId: created.conversationId });
        return sendJson(res, 200, { ok: true, targetProvider, ...created });
      }

      if (targetProvider === "claude") {
        if (!claudeManager.isConfigured()) return sendJson(res, 405, { error: "Claude Code runtime disabled." });
        const created = await claudeManager.createSession({
          cwd,
          model: targetModel,
          reasoningEffort: body.effort || "",
          approvalMode: body.approvalMode || "ask",
          prompt: handoffText,
          title: newTitle,
        });
        sseHub.emit("conversations_dirty", { convId: created.conversationId });
        return sendJson(res, 200, { ok: true, targetProvider, ...created });
      }

      if (targetProvider === "acp" || (targetProvider === "gemini" && targetEngine === "acp")) {
        if (!acpManager.isInstalled()) return sendJson(res, 405, { error: "Official agy CLI not installed." });
        const created = await acpManager.createSession({
          cwd,
          model: targetModel || "pro",
          prompt: handoffText,
          title: newTitle,
        });
        sseHub.emit("conversations_dirty", { convId: created.conversationId });
        return sendJson(res, 200, { ok: true, targetProvider: "acp", ...created });
      }

      const createPayload = {
        title: newTitle,
        model: targetModel || "gemini-4-neon-high",
        tags: ["mobile-handoff"],
        prompt: [{ text: handoffText }],
      };
      const proj = sourceProjectId || (cwd ? path.basename(cwd) : "");
      if (proj && proj !== "outside-of-project") {
        createPayload.projectId = proj;
      }
      const created = await createConversationWithFallback(createPayload);
      const newId = created?.conversationId || created?.conversation?.id || "";
      const normHandoff = normalizeDesktopConversation(created?.conversation || (created?.id ? created : {}), {
        id: newId,
        title: newTitle,
        model: createPayload.model,
        projectId: createPayload.projectId || "",
        runState: "RUN_STATE_RUNNING",
        updateTime: new Date().toISOString(),
        telemetry: {
          activeModel: createPayload.model,
          derivedState: "running",
          statusLabel: "Working",
          isWorking: true,
          activeSinceMs: Date.now(),
        },
      });
      readChatFeed.invalidate("desktop:");
      if (newId) lruSet(desktopConvCache, newId, normHandoff, 250);
      sseHub.emit("conversations_dirty", { convId: newId });
      return sendJson(res, 200, {
        ...created,
        ok: true,
        targetProvider: "gemini",
        conversationId: newId,
        ...(newId ? { conversation: normHandoff } : {}),
      });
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
      if (typeof body.model === "string") annotations.model = body.model;
      if (typeof body.effort === "string") annotations.effort = body.effort;
      if (typeof body.approvalMode === "string") annotations.approvalMode = body.approvalMode;
      if (Array.isArray(body.tags)) annotations.tags = body.tags;

      if (isNativeCodexId(id)) {
        if (!codexManager.isConfigured()) return sendJson(res, 405, { error: "Codex runtime disabled." });
        if (typeof body.title === "string") await codexManager.renameThread(id, body.title);
        if (typeof body.archived === "boolean") await codexManager.setArchived(id, body.archived);
        const cfg = await codexManager.setSessionConfig(id, annotations);
        const saved = providerAnnotations.update(id, annotations);
        readChatFeed.invalidate();
        return sendJson(res, 200, { ok: true, annotations: { ...(cfg?.annotations || {}), ...saved } });
      }
      if (isNativeClaudeId(id)) {
        if (!claudeManager.isConfigured()) return sendJson(res, 405, { error: "Claude Code runtime disabled." });
        if (typeof body.title === "string") await claudeManager.renameSession(id, body.title);
        if (typeof body.archived === "boolean") await claudeManager.setArchived(id, body.archived);
        const cfg = await claudeManager.setSessionConfig(id, annotations);
        const saved = providerAnnotations.update(id, annotations);
        readChatFeed.invalidate();
        return sendJson(res, 200, { ok: true, annotations: { ...(cfg?.annotations || {}), ...saved } });
      }
      if (id.startsWith("acp:")) {
        readChatFeed.invalidate();
        return sendJson(res, 200, await acpManager.updateAnnotations(id, annotations));
      }
      const desktopOnlyAnn = {};
      if (typeof annotations.title === "string") desktopOnlyAnn.title = annotations.title;
      if (typeof annotations.pinned === "boolean") desktopOnlyAnn.pinned = annotations.pinned;
      if (typeof annotations.starred === "boolean") desktopOnlyAnn.starred = annotations.starred;
      if (typeof annotations.archived === "boolean") desktopOnlyAnn.archived = annotations.archived;
      if (Array.isArray(annotations.tags)) desktopOnlyAnn.tags = annotations.tags;
      if (typeof annotations.model === "string" || typeof annotations.effort === "string" || typeof annotations.approvalMode === "string") {
        providerAnnotations.update(id, {
          ...(typeof annotations.model === "string" ? { model: annotations.model } : {}),
          ...(typeof annotations.effort === "string" ? { effort: annotations.effort } : {}),
          ...(typeof annotations.approvalMode === "string" ? { approvalMode: annotations.approvalMode } : {}),
        });
      }
      const updated = Object.keys(desktopOnlyAnn).length
        ? await callConversationService("UpdateConversation", { conversationId: id, annotations: desktopOnlyAnn })
        : { ok: true, annotations };
      readChatFeed.invalidate();
      return sendJson(res, 200, updated);
    }

    if (convMatch && req.method === "DELETE") {
      const id = decodeURIComponent(convMatch[1]);
      if (isNativeCodexId(id)) {
        if (!codexManager.isConfigured()) return sendJson(res, 405, { error: "Codex runtime disabled." });
        const out = await codexManager.deleteThread(id);
        readChatFeed.invalidate();
        return sendJson(res, 200, out);
      }
      if (isNativeClaudeId(id)) {
        if (!claudeManager.isConfigured()) return sendJson(res, 405, { error: "Claude Code runtime disabled." });
        const out = await claudeManager.deleteSession(id);
        readChatFeed.invalidate();
        return sendJson(res, 200, out);
      }
      if (id.startsWith("acp:")) {
        readChatFeed.invalidate();
        return sendJson(res, 200, acpManager.deleteSession(id));
      }
      const deleted = await callConversationService("DeleteConversation", { conversationId: id });
      desktopConvCache.delete(id);
      quickCache.delete(id);
      transcriptCache.delete(id);
      logParseCache.delete(id);
      readChatFeed.invalidate("desktop:");
      sseHub.emit("conversations_dirty", { convId: id });
      return sendJson(res, 200, deleted);
    }

    sendJson(res, 404, { error: "Not found" });
  } catch (err) {
    sendJson(res, 500, { error: err && err.message ? err.message : String(err) });
  }
});

server.keepAliveTimeout = 65_000;
server.headersTimeout = 70_000;
server.requestTimeout = 300_000;
server.on("clientError", (err, socket) => {
  if (err?.code === "ECONNRESET" || !socket.writable) return;
  try { socket.end("HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n"); } catch {}
});
process.on("unhandledRejection", (reason) => {
  console.error("[bridge unhandledRejection]", reason && reason.stack ? reason.stack : reason);
});
process.on("uncaughtException", (err) => {
  console.error("[bridge uncaughtException]", err && err.stack ? err.stack : err);
});

server.listen(config.port, "0.0.0.0", () => {
  console.log(`Antigravity Native Bridge listening on http://0.0.0.0:${config.port}`);
  console.log(`LAN: http://${config.lanHost}:${config.port} | Tailscale: http://${config.tailscaleHost}:${config.port}`);
  console.log(`LS connected: ${Boolean(lsEnv.lsAddress && lsEnv.csrfToken)}`);
  setTimeout(() => {
    readChatFeed("desktop:active:25", () => callConversationService("ListConversations", { pageSize: 25, includeArchived: false }, AbortSignal.timeout(30000))).catch(() => {});
    if (codexManager.isConfigured()) {
      readChatFeed("codex:active", async () => {
        const active = await codexManager.listThreads({ limit: 35, archived: false });
        return { rows: active.rows, nextCursors: { codex: active.nextCursor || "" } };
      }).catch(() => {});
    }
    if (claudeManager.isConfigured()) {
      readChatFeed("claude:active", async () => {
        const active = await claudeManager.listSessions({ limit: 45, archived: false });
        return { rows: active.rows, nextCursors: { claude: active.nextCursor || "" } };
      }).catch(() => {});
    }
  }, 150).unref?.();
});
