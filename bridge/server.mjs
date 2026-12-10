import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import crypto from "node:crypto";
import zlib from "node:zlib";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { fileURLToPath } from "node:url";
import { Worker } from "node:worker_threads";
import { antigravityRead, claimAntigravityBankedReset, codexRead, createUsageService, readClaudeAccountMeta, readUsageCapture, resolveCodexExecutable } from "./provider-usage.mjs";
import { ProviderHistory } from "./provider-history.mjs";
import { NativeProviderHistory, codexStdio, loadClaudeDiscovery } from "./native-provider-history.mjs";
import { createProviderModelService, readCodexModels, readLocalClaudeModelCatalogue } from "./provider-models.mjs";
import { ProviderAnnotations } from "./provider-annotations.mjs";
import { ProviderSettingsStore, normalizeApprovalMode } from "./provider-settings.mjs";
import { CodexManager } from "./codex-manager.mjs";
import { ClaudeManager } from "./claude-manager.mjs";
import { AcpManager } from "./acp-manager.mjs";
import { MessageQueueManager } from "./message-queue.mjs";
import { executeGitAction, inspectGitRepos } from "./git-workspace.mjs";
import { buildHandoffPrompt, buildSseHub, cleanTitle, parseTaskLogTail } from "./conversation-tools.mjs";
import { createProviderRegistry } from "./provider-adapters.mjs";
import { formatQuestionReplyText, warnOnError } from "./shared-utils.mjs";
import { createChatFeedCache } from "./chat-feed-cache.mjs";
import { createLocalGeminiFeed } from "./local-antigravity-feed.mjs";
import { createFeedCoordinator, enrichDesktopConversations } from "./feed-progress.mjs";
import {
  buildCascadeAskQuestionPayload,
  buildGeminiModelCandidates,
  buildModelPlaceholderMap,
  isLsConnectionError,
  normalizeDesktopConversation,
  readLiveLsEnv,
  resolveAgentApiCommand,
} from "./gemini-helpers.mjs";
import {
  cleanMarkdownSnippet,
  createDesktopTranscriptTools,
  deriveStatusMetadata,
  extractUserRequest,
  lruSet,
  safeStatSig,
} from "./desktop-transcript.mjs";
import {
  MAX_JSON_BODY_BYTES,
  createWorkspaceFileTools,
  formatAttachmentsPrompt,
  isNativeClaudeId,
  isStaticSnapshotProviderId,
  safeConvDirName,
  splitAttachmentInputs,
} from "./workspace-files.mjs";

const execFileAsync = promisify(execFile);
let sseHub = null;
const readChatFeed = createChatFeedCache({
  freshMs: 25_000,
  budgetMs: 3500,
  staleWaitMs: 0,
  onRefresh: (key) => {
    const scope = String(key || "").split(":")[0] || "";
    sseHub?.emit?.("conversations_dirty", scope ? { scope } : {});
  },
});
const acpManager = new AcpManager({ onEvent: (ev) => handleBridgeEvent(ev) });
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const HOME_DIR = os.homedir();
const CONFIG_PATH = path.join(__dirname, "bridge-config.json");
const LS_ENV_PATH = path.join(__dirname, "ls-env.json");
const BRAIN_ROOT = process.env.ANTIGRAVITY_BRAIN_ROOT || path.join(HOME_DIR, ".gemini", "antigravity", "brain");
const localGeminiHistory = createLocalGeminiFeed({
  brainRoot: BRAIN_ROOT,
  annotationsRoot: path.join(path.dirname(BRAIN_ROOT), "annotations"),
  conversationsRoot: path.join(path.dirname(BRAIN_ROOT), "conversations"),
});
const SCRATCH_ROOT = process.env.ANTIGRAVITY_SCRATCH_ROOT || path.join(HOME_DIR, ".gemini", "antigravity", "scratch");
const AGENTAPI_BAT = process.env.ANTIGRAVITY_AGENTAPI_BAT || path.join(HOME_DIR, ".gemini", "antigravity", "bin", "agentapi.bat");

const artifactCache = new Map();
const quickCache = new Map();
const transcriptCache = new Map();
const logParseCache = new Map();
const desktopConvCache = new Map();
const etagPayloadCache = new Map();
const idleGemHttpCache = new Map();
const desktopFeedPreviews = new Map();
let desktopFeedPreviewJob = null;
const DESKTOP_FEED_TAIL_BYTES = 64 * 1024;
let usageMemo = { ts: 0, sig: "", data: null, encoded: null, dirty: false };
let usageRefreshPending = false;
let lsModelPlaceholderBySlug = new Map();

const {
  listArtifactFiles,
  parseTranscriptQuick,
  parseTranscriptFull,
} = createDesktopTranscriptTools({
  brainRoot: BRAIN_ROOT,
  artifactCache,
  quickCache,
  transcriptCache,
  logParseCache,
});

function loadOrCreateConfig() {
  let cfg = null;
  try {
    if (fs.existsSync(CONFIG_PATH)) {
      cfg = JSON.parse(fs.readFileSync(CONFIG_PATH, "utf8"));
    }
  } catch (e) {
    warnOnError("config:load", e);
  }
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

let lsReachable = false;
const lsReloadHooks = [];

function resetLsCachesOnReload() {
  lsReachable = false;
  lsModelPlaceholderBySlug = new Map();
  desktopConvCache.clear();
  etagPayloadCache.clear();
  idleGemHttpCache.clear();
  usageMemo.dirty = true;
  if (typeof readChatFeed?.invalidate === "function") {
    readChatFeed.invalidate();
  }
  for (const hook of lsReloadHooks) {
    try { hook(); } catch {}
  }
}

function getLiveLsEnv(force = false) {
  const next = readLiveLsEnv(LS_ENV_PATH, { prevState: lsEnv, force });
  lsEnv = { lsAddress: next.lsAddress, csrfToken: next.csrfToken, mtimeMs: next.mtimeMs };
  if (next.reloaded) {
    resetLsCachesOnReload();
    sseHub?.emit?.("conversations_dirty", { scope: "desktop" });
    sseHub?.emit?.("settings_dirty", { scope: "ls" });
  }
  return lsEnv;
}

const config = loadOrCreateConfig();
let lsEnv = readLiveLsEnv(LS_ENV_PATH);
const providerHistory = new ProviderHistory(config.providerHistory);
const providerAnnotations = new ProviderAnnotations();
const providerSettings = new ProviderSettingsStore();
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
sseHub = buildSseHub({ heartbeatMs: 12000, coalesceMs: 200 });
const feedCoordinator = createFeedCoordinator({
  readChatFeed,
  sseHub,
  desktopFeedPreviews,
  quickCache,
});

function invalidateIdleGemCache(convId = "") {
  if (!convId) {
    idleGemHttpCache.clear();
    return;
  }
  const prefix = `${convId}:`;
  for (const k of idleGemHttpCache.keys()) {
    if (k.startsWith(prefix)) idleGemHttpCache.delete(k);
  }
}

function handleBridgeEvent(ev) {
  if (ev?.convId) invalidateIdleGemCache(ev.convId);
  if (ev?.type === "turn_completed") {
    usageMemo.dirty = true;
    if (ev.convId) scheduleQueueDrain(ev.convId, 120);
  }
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
  onChange: () => {
    claudeManager?.listCache?.clear();
    claudeManager?.invalidateTranscript?.();
  },
});

feedCoordinator.watchDirectory({
  dir: path.join(HOME_DIR, ".codex", "sessions"),
  scopePrefix: "codex:",
  emitTranscriptDirty: false,
  delayMs: 320,
  onChange: () => {
    codexManager?.invalidateTranscript?.();
  },
});

const codexManager = new CodexManager({
  exe: nativeHistoryConfig.codexExecutable || "",
  annotations: providerAnnotations,
  providerSettings,
  onTurnCompleted: (convId) => scheduleQueueDrain(convId, 200),
  onEvent: handleBridgeEvent,
});
const claudeManager = new ClaudeManager({
  executable: nativeHistoryConfig.claudeEnabled === true ? (nativeHistoryConfig.claudeExecutable || "") : "",
  annotations: providerAnnotations,
  providerSettings,
  onTurnCompleted: (convId) => scheduleQueueDrain(convId, 200),
  onEvent: handleBridgeEvent,
});

function ensureConfiguredManager(kind) {
  if (kind === "codex" && !codexManager.isConfigured()) {
    throw Object.assign(new Error("Codex runtime disabled."), { statusCode: 405 });
  }
  if (kind === "claude" && !claudeManager.isConfigured()) {
    throw Object.assign(new Error("Claude Code runtime disabled."), { statusCode: 405 });
  }
}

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
  return providerRegistry.forConversation(id).sendMessage(id, {
    prompt: promptText,
    attachments,
    model,
    effort,
    reasoningEffort,
    approvalMode,
    mode,
  });
}

async function resolveGeminiPermission(id, body = {}) {
  const {
    requestId = "",
    cancelled = false,
    answers = null,
    fallbackToMessage = false,
    formattedAnswer = "",
  } = body || {};
  const replyText = formatQuestionReplyText(answers, formattedAnswer);

  let trajectoryId = "";
  let waitingStep = null;
  let stepIndex = null;
  const reqIdxMatch = String(requestId || "").match(/^(?:askq:)?(\d+)$/);
  if (reqIdxMatch) stepIndex = Number(reqIdxMatch[1]);

  try {
    const [trajRes, stepsRes] = await Promise.all([
      postLsRpc("exa.language_server_pb.LanguageServerService/GetAllCascadeTrajectories", {}, { timeoutMs: 3500 }).catch(() => ({})),
      postLsRpc("exa.language_server_pb.LanguageServerService/GetCascadeTrajectorySteps", { cascadeId: id }, { timeoutMs: 3500 }).catch(() => ({})),
    ]);
    const summary = trajRes?.trajectorySummaries?.[id] || null;
    trajectoryId = String(summary?.trajectoryId || "");
    const steps = Array.isArray(stepsRes?.steps) ? stepsRes.steps : [];
    const waitingFromSummary = Array.isArray(summary?.waitingSteps) ? summary.waitingSteps.map((w) => w?.step).filter(Boolean) : [];
    const candidates = [...waitingFromSummary, ...steps].filter(
      (s) => s && (s.type === "CORTEX_STEP_TYPE_ASK_QUESTION" || s.requestedInteraction?.askQuestion || s.askQuestion),
    );
    waitingStep = candidates.find((s) => s.status === "CORTEX_STEP_STATUS_WAITING") || candidates[candidates.length - 1] || null;
    if (waitingStep?.metadata?.sourceTrajectoryStepInfo) {
      const info = waitingStep.metadata.sourceTrajectoryStepInfo;
      trajectoryId = String(info.trajectoryId || trajectoryId);
      if (Number.isFinite(Number(info.stepIndex))) stepIndex = Number(info.stepIndex);
    }
    if (waitingStep && stepIndex === null && steps.includes(waitingStep)) {
      stepIndex = steps.indexOf(waitingStep);
    }
  } catch (e) {
    warnOnError("gemini:lsPermissionLookup", e);
  }

  if (waitingStep && Number.isFinite(stepIndex)) {
    const reqBody = buildCascadeAskQuestionPayload({
      cascadeId: id,
      step: waitingStep,
      trajectoryId,
      stepIndex,
      answers,
      cancelled,
    });
    try {
      await postLsRpc("exa.language_server_pb.LanguageServerService/HandleCascadeUserInteraction", reqBody, { timeoutMs: 5000 });
      transcriptCache.delete(id);
      quickCache.delete(id);
      desktopFeedPreviews.delete(id);
      return { ok: true, resolvedPopup: true };
    } catch (lsErr) {
      const msg = String(lsErr?.message || "LS interaction failed");
      const canFallback = !cancelled && Boolean(fallbackToMessage) && Boolean(replyText);
      if (!canFallback) {
        throw Object.assign(
          new Error(lsErr?.status === 403
            ? "Desktop question popup must be answered on laptop (bridge LS token lacks UI permission)."
            : msg),
          { statusCode: lsErr?.status || 502 },
        );
      }
      await runAgentApi(["send-message", id, `[MOBILE_USER] ${replyText}`]);
      transcriptCache.delete(id);
      quickCache.delete(id);
      desktopFeedPreviews.delete(id);
      return {
        ok: true,
        resolvedPopup: false,
        queuedMessage: true,
        notice: "Sent reply to chat, but desktop popup still requires clicking on laptop.",
      };
    }
  }

  if (!cancelled && fallbackToMessage && replyText) {
    await runAgentApi(["send-message", id, `[MOBILE_USER] ${replyText}`]);
    transcriptCache.delete(id);
    quickCache.delete(id);
    desktopFeedPreviews.delete(id);
    return { ok: true, resolvedPopup: false, queuedMessage: true, notice: "Sent reply in conversation." };
  }
  throw Object.assign(new Error("No active question or approval request waiting in this conversation."), { statusCode: 409 });
}

async function isConversationReadyForQueue(id) {
  if (!id || isStaticSnapshotProviderId(id)) return false;
  if (Date.now() < (queueDrainCooldown.get(id) || 0)) return false;
  return providerRegistry.forConversation(id).isReadyForQueue(id);
}

async function drainConversationQueue(id) {
  if (!id || messageQueue.isDispatching(id)) return false;
  if (!messageQueue.canAttempt(id)) return false;
  if (!(await isConversationReadyForQueue(id))) return false;

  const item = messageQueue.popItem(id);
  if (!item) return false;
  messageQueue.markDispatching(id, true);
  try {
    queueDrainCooldown.set(id, Date.now() + 3500);
    await dispatchMessageToConversation(id, {
      prompt: item.text, attachments: item.attachments, model: item.model,
      effort: item.effort, approvalMode: item.approvalMode, mode: item.mode || "send",
    });
    feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
    return true;
  } catch (err) {
    const code = Number(err?.statusCode || 0);
    if (![400, 404, 405].includes(code)) {
      const msg = String(err?.message || "Queue dispatch failed");
      const hardAuthOrQuota = code === 401 || code === 403 || /unauth|forbidden|quota|billing/i.test(msg);
      messageQueue.recordRetryOrPause(id, item, {
        error: msg,
        maxAttempts: 3,
        baseDelayMs: 4000,
        pauseImmediately: hardAuthOrQuota,
      });
    }
    feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
    return false;
  } finally {
    messageQueue.markDispatching(id, false);
  }
}

function scheduleQueueDrain(convId, delayMs = 200) {
  const timer = setTimeout(() => { drainConversationQueue(convId).catch(() => {}); }, delayMs);
  if (typeof timer.unref === "function") timer.unref();
}

const queueWatcherTimer = setInterval(() => {
  for (const id of messageQueue.getAllQueuedConvIds()) {
    drainConversationQueue(id).catch(() => {});
  }
}, 1500);
if (typeof queueWatcherTimer.unref === "function") queueWatcherTimer.unref();

const providerUsage = (codexManager.isConfigured() || claudeManager.isConfigured())
  ? createUsageService({
      loaders: {
        codex: async () => {
          if (codexManager.isConfigured()) {
            try { return await codexManager.readRateLimits(); }
            catch (e) { warnOnError("codex:readRateLimits", e); }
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
              observedAt: null, source: null, windows: [],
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
              observedAt: null, source: null, windows: [],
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

  const acpEfforts = acpRaw.length ? ["low", "medium", "high", "xhigh"] : [];
  const acpDefaultEffort = acpRaw.length ? "high" : null;
  for (const c of ANTIGRAVITY_CURATED_MODELS) {
    byId.set(c.id, {
      id: c.id, label: c.label, description: c.description || "", isDefault: Boolean(c.isDefault),
      efforts: acpEfforts, defaultEffort: acpDefaultEffort,
    });
  }
  for (const m of Array.isArray(acpRaw) ? acpRaw : []) {
    const id = String(m?.modelId || "").trim();
    if (!id) continue;
    const prev = byId.get(id);
    byId.set(id, {
      id, label: String(m?.name || prev?.label || id).trim(),
      description: prev?.description || "Available in Antigravity ACP",
      isDefault: Boolean(prev?.isDefault), efforts: acpEfforts, defaultEffort: acpDefaultEffort,
    });
  }
  const lsCfg = userStatusResp?.userStatus?.cascadeModelConfigData;
  const defPlaceholder = lsCfg?.defaultOverrideModelConfig?.modelOrAlias?.model || "";
  if (lsCfg && Array.isArray(lsCfg.clientModelConfigs)) {
    const defaultCfg = lsCfg.clientModelConfigs.find((x) => x?.modelOrAlias?.model === defPlaceholder);
    const defaultLabel = String(defaultCfg?.label || "").trim().toLowerCase();
    if (defaultLabel) {
      for (const entry of byId.values()) entry.isDefault = entry.label.toLowerCase() === defaultLabel;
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
  claude: async () => {
    if (claudeManager.isConfigured()) {
      const m = await claudeManager.readModelCatalog(SCRATCH_ROOT).catch(() => null);
      if (m) return m;
    }
    const exe = nativeHistoryConfig.claudeExecutable || "";
    if (!exe || nativeHistoryConfig.claudeEnabled !== true) return { id: "claude-code", status: "unavailable", models: [] };
    return readLocalClaudeModelCatalogue(exe, SCRATCH_ROOT);
  },
  gemini: buildGeminiModelCatalog,
  launchEnabled: {
    codex: codexManager.isConfigured(),
    "claude-code": claudeManager.isConfigured(),
    gemini: Boolean(getLiveLsEnv().lsAddress || acpManager.isInstalled()),
    antigravity: acpManager.isInstalled(),
  },
});

lsReloadHooks.push(() => {
  providerUsage?.invalidate?.();
  providerModels?.invalidate?.();
});

async function postLsRpc(servicePath, body = {}, { signal = null, timeoutMs = 12000 } = {}) {
  const curLs = getLiveLsEnv();
  if (!curLs.lsAddress || !curLs.csrfToken) {
    throw new Error("ANTIGRAVITY_LS_ADDRESS or ANTIGRAVITY_CSRF_TOKEN is unavailable");
  }
  const invoke = async (envObj) => {
    const addr = envObj.lsAddress.replace(/^localhost:/i, "127.0.0.1:");
    const res = await fetch(`http://${addr}/${servicePath}`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "Connect-Protocol-Version": "1",
        "x-antigravity-csrf-token": envObj.csrfToken,
      },
      body: JSON.stringify(body),
      signal: signal || AbortSignal.timeout(timeoutMs),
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
    const out = await invoke(curLs);
    if (!lsReachable) {
      lsReachable = true;
      sseHub?.emit?.("conversations_dirty", { scope: "desktop" });
    }
    return out;
  } catch (err) {
    if (!signal?.aborted && isLsConnectionError(err)) {
      const prevAddr = curLs.lsAddress;
      const prevTok = curLs.csrfToken;
      const refreshed = getLiveLsEnv(true);
      if (refreshed.lsAddress && refreshed.csrfToken && (refreshed.lsAddress !== prevAddr || refreshed.csrfToken !== prevTok)) {
        const retried = await invoke(refreshed);
        lsReachable = true;
        return retried;
      }
      lsReachable = false;
    }
    throw err;
  }
}

async function callConversationService(method, body = {}, signal) {
  return postLsRpc(`product.v1.ConversationService/${method}`, body, { signal, timeoutMs: 12000 });
}

async function runAgentApi(args) {
  const curLs = getLiveLsEnv();
  if (!curLs.lsAddress || !curLs.csrfToken) {
    throw new Error("ANTIGRAVITY_LS_ADDRESS or ANTIGRAVITY_CSRF_TOKEN is unavailable");
  }
  const target = resolveAgentApiCommand(AGENTAPI_BAT);
  if (!target) throw new Error("agentapi executable / wrapper not found on host");

  const execWithEnv = async (envObj) => {
    const env = {
      ...process.env,
      ANTIGRAVITY_LS_ADDRESS: envObj.lsAddress,
      ANTIGRAVITY_CSRF_TOKEN: envObj.csrfToken,
    };
    delete env.ANTIGRAVITY_CONVERSATION_ID;
    return execFileAsync(target.command, [...target.prefixArgs, ...args], {
      env, shell: false, timeout: 45000, windowsHide: true, maxBuffer: 2 * 1024 * 1024,
    });
  };

  let stdout = "", stderr = "";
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
      if (parsed?.error) throw new Error(String(parsed.error));
      return parsed;
    } catch (e) {
      if (e?.message && txt.includes('"error"')) throw e;
    }
  }
  return (stderr && String(stderr).trim()) ? { ok: true, stderr: String(stderr).trim() } : { ok: true };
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

async function createNormalizedGeminiConversation(createPayload, promptPreview) {
  const data = await createConversationWithFallback(createPayload);
  readChatFeed.invalidate("desktop:");
  const newConvId = data?.conversationId || data?.conversation?.id || "";
  const normConv = normalizeDesktopConversation(data?.conversation || (data?.id ? data : {}), {
    id: newConvId,
    title: createPayload.title || promptPreview.slice(0, 72),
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
  if (newConvId) {
    lruSet(desktopConvCache, newConvId, normConv, 250);
    sseHub.emit("conversations_dirty", { convId: newConvId });
  }
  return { data, newConvId, normConv };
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
    } catch {}
    finally { if (file) await file.close().catch(() => {}); }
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

const USAGE_DISK_CACHE = path.join(os.tmpdir(), "cybrremote-usage-cache.v1.json");
let usageWorker = null;
let usageWorkerSeq = 1;
const usageWorkerWaiters = new Map();
let usageRefreshPromise = null;
let cachedClaudeMeta = { ts: 0, plan: "", tier: "" };
let lastAntigravityPlan = "";
async function getClaudePlanCached({ force = false } = {}) {
  const now = Date.now();
  if (!force && now - cachedClaudeMeta.ts < 60_000) return cachedClaudeMeta;
  const meta = await readClaudeAccountMeta().catch(() => ({ plan: "", tier: "" }));
  cachedClaudeMeta = { ts: now, ...meta };
  return cachedClaudeMeta;
}

async function buildEnrichedProviderUsage({ force = false } = {}) {
  const [snap, claudeMeta] = await Promise.all([providerUsage({ force }), getClaudePlanCached({ force })]);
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
      const hasApiKey = Boolean(process.env.ANTHROPIC_API_KEY && String(process.env.ANTHROPIC_API_KEY).trim());
      const authMode = hasApiKey ? "api_key" : "cli_session";
      const authSuffix = hasApiKey ? " · API key auth" : " · Local CLI auth (use API key for SDK commercial terms)";
      p = {
        ...p,
        authMode,
        plan: claudeMeta.plan || "Claude Code",
        note: (p.windows?.length
          ? (p.status === "stale" ? "Last captured SDK quota windows (tap Refresh to probe live)." : "Live Claude Agent SDK quota windows.")
          : (claudeManager.isConfigured() ? "Tap Refresh or send a Claude message to capture live 5h & 7d limits." : "Claude CLI unavailable on bridge.")) + authSuffix,
      };
    } else if (row.id === "codex") {
      p = { ...p, plan: "ChatGPT / Codex", note: p.windows?.length ? "Live Codex app-server rate limits." : "" };
    } else if (row.id === "gemini") {
      const observedPlan = typeof p.plan === "string" ? p.plan.trim() : "";
      if (observedPlan && observedPlan !== lastAntigravityPlan) {
        lastAntigravityPlan = observedPlan;
        usageMemo.dirty = true;
      }
      p = {
        ...p,
        plan: observedPlan || lastAntigravityPlan || "Antigravity",
        note: p.note || (p.windows?.length ? "Live Antigravity model pools." : "Antigravity LS offline; 5h & 7d token load is tracked below."),
      };
    }
    providers.push(p);
  }
  return { version: 1, providers };
}

function ensureUsageWorker() {
  if (usageWorker) return usageWorker;
  const w = new Worker(new URL("./usage-worker.mjs", import.meta.url));
  w.unref?.();
  w.on("message", (msg) => {
    const cb = usageWorkerWaiters.get(msg?.reqId);
    if (!cb) return;
    usageWorkerWaiters.delete(msg.reqId);
    if (msg.error) cb.reject(new Error(msg.error));
    else cb.resolve(msg);
  });
  const onStop = (err) => {
    if (usageWorker === w) usageWorker = null;
    for (const [, cb] of usageWorkerWaiters) cb.reject(err || new Error("Usage worker exited"));
    usageWorkerWaiters.clear();
  };
  w.on("error", onStop);
  w.on("exit", () => onStop(new Error("Usage worker exited")));
  usageWorker = w;
  return w;
}

function getNonBlockingDesktopConversations() {
  const peeked = typeof readChatFeed.peek === "function" ? readChatFeed.peek("desktop:active:25") : null;
  if (peeked?.available && Array.isArray(peeked.data?.conversations)) return peeked.data.conversations;
  return Array.from(desktopConvCache.values());
}

async function refreshUsageMemoAsync() {
  if (usageRefreshPromise) return usageRefreshPromise;
  usageRefreshPromise = (async () => {
    const convs = getNonBlockingDesktopConversations();
    const claudeMeta = await getClaudePlanCached();
    if (!lastAntigravityPlan) {
      await buildEnrichedProviderUsage().catch(() => null);
    }
    const now = Date.now();
    const cliEvents = acpManager.getCliUsageEvents();
    const codexRunning = Array.from(codexManager.liveByRawId.values()).filter((s) => s.running).length;
    const claudeRunning = Array.from(claudeManager.liveByRawId.values()).filter((s) => s.running).length;
    const geminiRunning = convs.filter((c) => c.state?.runState === "RUN_STATE_RUNNING").length
      + acpManager.getStatusSummary().acpActiveCount;
    const sig = `${cliEvents.length}:${geminiRunning}:${codexRunning}:${claudeRunning}:${claudeMeta.plan}:${lastAntigravityPlan}`;
    if (usageMemo.data && usageMemo.sig === sig && !usageMemo.dirty && now - usageMemo.ts < 30_000) {
      return usageMemo.data;
    }
    const reqId = usageWorkerSeq++;
    const w = ensureUsageWorker();
    const res = await new Promise((resolve, reject) => {
      usageWorkerWaiters.set(reqId, { resolve, reject });
      w.postMessage({
        reqId,
        sig,
        cacheFile: USAGE_DISK_CACHE,
        brainRoot: BRAIN_ROOT,
        codexSessionsRoot: path.join(HOME_DIR, ".codex", "sessions"),
        claudeProjectsRoot: path.join(HOME_DIR, ".claude", "projects"),
        cliEvents,
        geminiRunning,
        codexRunning,
        claudeRunning,
        geminiPlan: lastAntigravityPlan,
        claudePlan: claudeMeta.plan,
        now,
      });
    });
    const toBuf = (u) => (u ? Buffer.from(u.buffer, u.byteOffset, u.byteLength) : null);
    usageMemo = {
      ts: Date.now(),
      sig,
      data: res.data,
      encoded: { rawBuf: toBuf(res.rawBuf), gzBuf: toBuf(res.gzBuf) },
      dirty: false,
    };
    return res.data;
  })().finally(() => { usageRefreshPromise = null; });
  return usageRefreshPromise;
}

function scheduleUsageRefresh() {
  if (usageRefreshPending || usageRefreshPromise) return;
  usageRefreshPending = true;
  setImmediate(() => {
    refreshUsageMemoAsync()
      .catch(() => {})
      .finally(() => { usageRefreshPending = false; });
  });
}

function searchConversationsFullText(conversations, query) {
  const q = String(query || "").trim().toLowerCase();
  if (!q) return [];
  const hits = [];
  for (const c of conversations) {
    const title = c.annotations?.title || c.state?.summary || "";
    const proj = c.metadata?.projectId || "";
    let matchSource = "", snippet = "";

    if (title.toLowerCase().includes(q)) { matchSource = "title"; snippet = title; }
    else if (proj.toLowerCase().includes(q)) { matchSource = "project"; snippet = proj; }
    else {
      const logPath = path.join(BRAIN_ROOT, c.id, ".system_generated", "logs", "transcript.jsonl");
      if (fs.existsSync(logPath)) {
        try {
          for (const line of fs.readFileSync(logPath, "utf8").split(/\r?\n/)) {
            if (!line) continue;
            let row;
            try { row = JSON.parse(line); } catch { continue; }
            const txt = row.type === "USER_INPUT"
              ? extractUserRequest(row.content || "")
              : (row.type === "PLANNER_RESPONSE" && row.content ? String(row.content) : "");
            const idx = txt ? txt.toLowerCase().indexOf(q) : -1;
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
      hits.push({ ...c, matchSource, matchSnippet: snippet, telemetry: parseTranscriptQuick(c.id, c.state?.runState) });
    }
  }
  return hits;
}

function sendEncodedJson(res, status, entry, req = null, extraHeaders = {}) {
  const acceptEnc = String(req?.headers?.["accept-encoding"] || "").toLowerCase();
  const headers = {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
    "Vary": "Accept-Encoding",
    ...extraHeaders,
  };
  if (entry.rawBuf.length >= 1024 && acceptEnc.includes("gzip")) {
    if (!entry.gzBuf) entry.gzBuf = zlib.gzipSync(entry.rawBuf, { level: 1 });
    headers["Content-Encoding"] = "gzip";
    headers["Content-Length"] = entry.gzBuf.length;
    res.writeHead(status, headers);
    return res.end(entry.gzBuf);
  }
  headers["Content-Length"] = entry.rawBuf.length;
  res.writeHead(status, headers);
  return res.end(entry.rawBuf);
}

function sendJson(res, status, data, req = null, extraHeaders = {}) {
  const etag = extraHeaders?.ETag;
  if (etag) {
    let cached = etagPayloadCache.get(etag);
    if (!cached) {
      cached = { rawBuf: Buffer.from(JSON.stringify(data), "utf8"), gzBuf: null };
      lruSet(etagPayloadCache, etag, cached, 48);
    }
    return sendEncodedJson(res, status, cached, req, extraHeaders);
  }
  return sendEncodedJson(res, status, { rawBuf: Buffer.from(JSON.stringify(data), "utf8"), gzBuf: null }, req, extraHeaders);
}

function sendNotModified(res, etag) {
  res.writeHead(304, { "ETag": etag, "Cache-Control": "no-store" });
  return res.end();
}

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
  const a = Buffer.from(auth.slice(7).trim(), "utf8");
  const b = Buffer.from(config.token, "utf8");
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

const workspaceTools = createWorkspaceFileTools({
  homeDir: HOME_DIR,
  brainRoot: BRAIN_ROOT,
  scratchRoot: SCRATCH_ROOT,
  codexManager,
  claudeManager,
  acpManager,
  parseDesktopTranscriptFull: parseTranscriptFull,
  readJsonBody,
  sendJson,
});

function computeTranscriptEtag(id, payload, extraKey = "") {
  const conv = payload.conversation || {};
  const runState = conv?.state?.runState || payload.derivedState || "";
  const updateTime = conv?.state?.updateTime || "";
  const items = Array.isArray(payload.items) ? payload.items : [];
  const last = items.length ? items[items.length - 1] : null;
  const lastSteps = last?.activity?.steps || [];
  const lastStep = lastSteps.length ? lastSteps[lastSteps.length - 1] : null;
  const subSig = (payload.subagents || [])
    .map((s) => `${s.id}:${s.derivedState}:${s.stepCount}:${s.updateTime || ""}`)
    .join(",");
  const qVer = messageQueue.getVersion(id);
  const annModel = conv?.annotations?.model || payload?.context?.activeModel || "";
  const tailKey = `${items.length}:${last?.kind || ""}:${last?.isLive ? 1 : 0}:${last?.text?.length || 0}:${lastSteps.length}:${lastStep?.status || ""}:${lastStep?.output?.length || 0}`;
  const raw = `${id}|${runState}|${updateTime}|${payload.totalSteps || 0}|${payload.derivedState || ""}|${payload.latestFocus || ""}|${tailKey}|${payload.media?.length || 0}|${payload.artifacts?.length || 0}|${subSig}|q:${qVer}|m:${annModel}|${extraKey}`;
  return `"tr-${crypto.createHash("sha1").update(raw).digest("base64url")}"`;
}

function compactTranscriptTurns(payload) {
  if (!payload || typeof payload !== "object") return payload;
  const items = Array.isArray(payload.items) ? payload.items : [];
  const tailKeepStart = Math.max(0, items.length - 2);
  const clipStr = (v, n) => (v ? String(v).slice(0, n) : "");
  const compactItems = items.map((it, idx) => {
    const inTail = idx >= tailKeepStart;
    const fc = Array.isArray(it.filesChanged)
      ? it.filesChanged.slice(0, inTail ? 24 : 10).map((f) => ({ ...f, diff: clipStr(f.diff, inTail ? 2000 : 120) }))
      : it.filesChanged;
    const act = it.activity
      ? {
          ...it.activity,
          thoughts: Array.isArray(it.activity.thoughts)
            ? it.activity.thoughts.slice(-12).map((t) => (inTail ? clipStr(t, 1600) : clipStr(t, 160)))
            : [],
          steps: Array.isArray(it.activity.steps)
            ? it.activity.steps.map((s) => {
                const liveStep = inTail && (s.status === "RUNNING" || s.status === "DAEMON" || s.status === "WAITING");
                return {
                  ...s,
                  args: clipStr(s.args, liveStep ? 2400 : (inTail ? 900 : 120)),
                  output: clipStr(s.output, liveStep ? 3200 : (inTail ? 1200 : 120)),
                  diffSnippet: clipStr(s.diffSnippet, liveStep ? 2400 : (inTail ? 1200 : 140)),
                };
              })
            : [],
        }
      : it.activity;
    const clippedText = typeof it.text === "string" && it.text.length > (inTail ? 48000 : 14000)
      ? it.text.slice(0, inTail ? 48000 : 14000) + "\n…(truncated)"
      : it.text;
    return { ...it, text: clippedText, filesChanged: fc, activity: act };
  });
  let bg = payload.backgroundTasks;
  if (Array.isArray(bg) && bg.length > 0) {
    const activeBg = bg.filter((b) => b && (b.status === "RUNNING" || b.status === "DAEMON"));
    const recentBg = bg.slice(-30);
    const mergedBg = [];
    const seenBg = new Set();
    for (const b of [...activeBg, ...recentBg]) {
      const k = b?.taskId || mergedBg.length;
      if (!seenBg.has(k)) {
        seenBg.add(k);
        mergedBg.push({ ...b, output: b?.output ? String(b.output).slice(0, 400) : "" });
      }
      if (mergedBg.length >= 30) break;
    }
    bg = mergedBg;
  }
  const filesChanged = Array.isArray(payload.filesChanged)
    ? payload.filesChanged.slice(0, 48).map((f, idx) => ({
        ...f,
        diff: idx < 20 ? clipStr(f.diff, 1600) : "",
      }))
    : payload.filesChanged;
  const media = Array.isArray(payload.media) && payload.media.length > 48
    ? payload.media.slice(-48)
    : payload.media;
  const links = Array.isArray(payload.links) && payload.links.length > 40
    ? payload.links.slice(-40)
    : payload.links;
  const artifacts = Array.isArray(payload.artifacts) && payload.artifacts.length > 48
    ? payload.artifacts.slice(0, 48)
    : payload.artifacts;
  return { ...payload, items: compactItems, backgroundTasks: bg, filesChanged, media, links, artifacts };
}

function sendTranscriptResp(res, req, id, payload, { cacheKey = "", allowEtag = true, compact = false, onCache = null } = {}) {
  const etag = allowEtag ? computeTranscriptEtag(id, payload, cacheKey) : "";
  if (allowEtag && req.headers["if-none-match"] === etag) return sendNotModified(res, etag);
  if (etag && etagPayloadCache.has(etag)) {
    const cached = etagPayloadCache.get(etag);
    if (onCache) onCache(etag, cached);
    return sendEncodedJson(res, 200, cached, req, { ETag: etag });
  }
  const finalPayload = compact ? compactTranscriptTurns(payload) : payload;
  const encoded = { rawBuf: Buffer.from(JSON.stringify(finalPayload), "utf8"), gzBuf: null };
  if (etag) {
    lruSet(etagPayloadCache, etag, encoded, 48);
    if (onCache) onCache(etag, encoded);
  }
  return sendEncodedJson(res, 200, encoded, req, etag ? { ETag: etag } : {});
}

const providerRegistry = createProviderRegistry({
  codexManager,
  claudeManager,
  acpManager,
  nativeProviderHistory,
  providerAnnotations,
  providerSettings,
  messageQueue,
  ensureConfiguredManager,
  workspaceTools,
  desktopConvCache,
  desktopFeedPreviews,
  localGeminiHistory,
  idleGemHttpCache,
  quickCache,
  transcriptCache,
  logParseCache,
  readChatFeed,
  feedCoordinator,
  sseHub,
  brainRoot: BRAIN_ROOT,
  scratchRoot: SCRATCH_ROOT,
  homeDir: HOME_DIR,
  callConversationService,
  runAgentApi,
  resolveGeminiPermission,
  parseTranscriptQuick,
  parseTranscriptFull,
  normalizeDesktopConversation,
  createNormalizedGeminiConversation,
  invalidateIdleGemCache,
  sendTranscriptResp,
  sendNotModified,
  sendEncodedJson,
  sendJson,
  lruSet,
  safeStatSig,
});

// --- Route Handlers ---

async function handleListConversations(req, res, url) {
  const includeArchived = url.searchParams.get("includeArchived") === "true";
  const pageSize = Math.min(100, Math.max(1, Number(url.searchParams.get("pageSize") || 25)));
  const view = includeArchived ? "archive" : "active";
  const reads = [[
    "Antigravity", readChatFeed(`desktop:${view}:${pageSize}`, () =>
      callConversationService("ListConversations", { pageSize, includeArchived }, AbortSignal.timeout(30000))),
  ]];
  if (codexManager.isConfigured() || claudeManager.isConfigured()) {
    if (codexManager.isConfigured()) {
      reads.push(["Codex", readChatFeed(`codex:${view}`, async () => {
        const active = await codexManager.listThreads({ limit: 35, archived: false });
        const arch = includeArchived ? await codexManager.listThreads({ limit: 25, archived: true }).catch(() => ({ rows: [] })) : { rows: [] };
        return { rows: [...active.rows, ...arch.rows], nextCursors: { codex: active.nextCursor || "" } };
      })]);
    }
    if (claudeManager.isConfigured()) {
      reads.push(["Claude Code", readChatFeed(`claude:${view}`, async () => {
        const active = await claudeManager.listSessions({ limit: 45, archived: false });
        const arch = includeArchived ? await claudeManager.listSessions({ limit: 25, archived: true }).catch(() => ({ rows: [] })) : { rows: [] };
        return { rows: [...active.rows, ...arch.rows], nextCursors: { claude: active.nextCursor || "" } };
      })]);
    }
    if (Array.isArray(config.providerHistory?.transcripts) && config.providerHistory.transcripts.length > 0) {
      reads.push(["Local history", readChatFeed("legacy", () => providerHistory.list())]);
    }
  } else {
    reads.push(["Local history", readChatFeed(`native:${view}`, async () => {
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
  const errors = [...nativeSetupErrors];
  const nextCursors = { codex: "", claude: "" };
  const nativeRows = [];
  for (const result of [desktop, ...providers]) {
    if (result.delayed) errors.push(`${result.label} is still syncing`);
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

  const convs = Array.isArray(data.conversations) ? data.conversations : [];
  scheduleDesktopFeedPreviews(convs);
  const enrichOpts = {
    parseQuick: parseTranscriptQuick,
    deriveStatusMetadata,
    quickCache,
    desktopFeedPreviews,
    providerAnnotations,
    extraConvIds: feedCoordinator.recentlyTouchedIds,
  };
  const enriched = enrichDesktopConversations(convs, enrichOpts).map((c) => {
    const norm = normalizeDesktopConversation(c);
    if (norm.id) lruSet(desktopConvCache, norm.id, norm, 250);
    return norm;
  });
  const acpItems = acpManager.listConversationsAsBridgeItems(includeArchived).map((item) => ({
    ...item, provider: "gemini", providerLabel: "Gemini ACP",
  }));
  const existingDesktopIds = new Set([...acpItems, ...enriched].map((c) => c.id));
  const localCandidates = localDesktopRows.filter((c) => !existingDesktopIds.has(c.id));
  scheduleDesktopFeedPreviews(localCandidates);
  const localWithPreview = enrichDesktopConversations(localCandidates, enrichOpts)
    .map((c) => normalizeDesktopConversation(c, { providerLabel: c.providerLabel || "Gemini (local history)" }));

  const allConvs = [...acpItems, ...enriched, ...localWithPreview, ...nativeRows].map((c) => {
    const qCount = messageQueue.getQueue(c.id).items.length;
    return qCount > 0 ? { ...c, queuedCount: qCount } : c;
  });
  const payload = {
    conversations: allConvs,
    feedStatus: [desktop, ...providers].some((r) => r.delayed || !r.available) ? "partial" : "ready",
    providerHistoryErrors: errors,
    providerHistoryNextCursors: nextCursors,
    nextPageToken: data.nextPageToken || "",
  };
  const rawBuf = Buffer.from(JSON.stringify(payload), "utf8");
  const listEtag = `"list-${crypto.createHash("sha256").update(rawBuf).digest("base64url")}"`;
  if (req.headers["if-none-match"] === listEtag) return sendNotModified(res, listEtag);
  let cached = etagPayloadCache.get(listEtag);
  if (!cached) {
    cached = { rawBuf, gzBuf: null };
    lruSet(etagPayloadCache, listEtag, cached, 48);
  }
  return sendEncodedJson(res, 200, cached, req, { ETag: listEtag });
}

async function handleCreateConversation(req, res) {
  const body = await readJsonBody(req);
  const promptText = String(body.prompt || "").trim();
  const split = splitAttachmentInputs(body.attachments);
  if (!promptText && !split.allPaths.length) return sendJson(res, 400, { error: "prompt is required" });

  const resolvedCwd = workspaceTools.resolveWorkspaceCwd(body);
  const rawProv = String(body.provider || "").trim().toLowerCase();
  const gemDefaults = providerSettings.getProvider("gemini");
  const explicitMode = String(body.mode || "").trim().toLowerCase();
  const targetProvider = rawProv === "claude-code" || rawProv === "claude"
    ? "claude"
    : (rawProv === "codex"
      ? "codex"
      : (explicitMode === "acp" ? "acp"
        : (explicitMode === "desktop" ? "gemini"
          : (gemDefaults.engine === "acp" && acpManager.isInstalled() ? "acp" : "gemini"))));
  const settingsKey = targetProvider === "acp" ? "gemini" : targetProvider;
  const provDefaults = providerSettings.getProvider(settingsKey);
  const resolvedModel = String(body.model || provDefaults.model || "").trim();
  const resolvedEffort = String(body.effort || body.reasoningEffort || provDefaults.effort || "").trim();
  const resolvedApproval = normalizeApprovalMode(body.approvalMode, "") || provDefaults.approvalMode || "ask";

  if (targetProvider === "codex" || targetProvider === "claude") {
    ensureConfiguredManager(targetProvider);
    const mgr = targetProvider === "codex" ? codexManager : claudeManager;
    const isCodex = targetProvider === "codex";
    const fullText = promptText + formatAttachmentsPrompt(isCodex ? split.codexPromptFiles : split.claudePromptFiles);
    const opts = {
      cwd: resolvedCwd,
      title: body.title,
      model: resolvedModel,
      reasoningEffort: resolvedEffort,
      approvalMode: resolvedApproval,
      prompt: fullText,
      images: isCodex ? split.codexImages : split.claudeImages,
    };
    const created = isCodex ? await mgr.createThread(opts) : await mgr.createSession(opts);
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
      model: resolvedModel || "orchestrator",
      effort: resolvedEffort,
      approvalMode: resolvedApproval,
    });
    readChatFeed.invalidate();
    sseHub.emit("conversations_dirty", { convId: acpRes?.conversationId || acpRes?.conversation?.id || "" });
    return sendJson(res, 200, acpRes);
  }

  const payload = { model: resolvedModel || "gemini-4-neon-high", prompt: [{ text: fullPrompt }] };
  if (body.title && String(body.title).trim()) payload.title = String(body.title).trim();
  if (body.projectId && String(body.projectId).trim()) payload.projectId = String(body.projectId).trim();
  else if (body.cwd && path.dirname(resolvedCwd).toLowerCase() === path.resolve(SCRATCH_ROOT).toLowerCase()) {
    payload.projectId = path.basename(resolvedCwd);
  }
  if (Array.isArray(body.tags) && body.tags.length) payload.tags = body.tags;
  const { data, newConvId, normConv } = await createNormalizedGeminiConversation(payload, promptText);
  if (newConvId && (resolvedEffort || resolvedApproval)) {
    providerAnnotations.update(newConvId, {
      ...(resolvedModel ? { model: resolvedModel } : {}),
      ...(resolvedEffort ? { effort: resolvedEffort } : {}),
      ...(resolvedApproval ? { approvalMode: resolvedApproval } : {}),
    });
  }
  return sendJson(res, 200, { ...data, ...(newConvId ? { conversationId: newConvId, conversation: normConv } : {}) });
}

async function handleGetTranscript(req, res, url, id) {
  const afterStep = Number(url.searchParams.get("afterStep") ?? -1);
  const cursor = url.searchParams.get("cursor") || "";
  const limit = Number(url.searchParams.get("limit") || 0) || undefined;
  const compact = url.searchParams.get("compact") === "1";
  return providerRegistry.forConversation(id).sendTranscript(req, res, id, { afterStep, cursor, limit, compact });
}

async function handleForkFollowup(req, res, id) {
  const body = await readJsonBody(req);
  return sendJson(res, 200, await providerRegistry.forConversation(id).forkFollowup(id, body));
}

async function handleHandoff(req, res, id) {
  const body = await readJsonBody(req);
  const targetProvider = String(body.targetProvider || "").trim().toLowerCase();
  const targetModel = String(body.targetModel || "").trim();
  const targetEngine = String(body.targetEngine || "desktop").trim().toLowerCase();
  const userPrompt = String(body.prompt || "").trim();
  if (!targetProvider) return sendJson(res, 400, { error: "targetProvider is required" });

  const sourceAdapter = providerRegistry.forConversation(id);
  const src = await sourceAdapter.getHandoffSource(id).catch((e) => {
    warnOnError("handoff:source", e);
    return null;
  });
  const sourceTitle = src?.title || id;
  const sourceModel = src?.model || "";
  const sourceTranscript = src?.transcript || null;
  const sourceProjectId = src?.projectId || "";
  const cwd = await providerRegistry.resolveHandoffCwd(id, body.cwd);

  const handoffText = buildHandoffPrompt({
    sourceTitle,
    sourceProvider: sourceAdapter.label,
    sourceModel,
    cwd,
    transcript: sourceTranscript,
    userPrompt,
  });
  const targetSuffix = targetProvider === "codex"
    ? "Codex"
    : (targetProvider === "claude" ? "Claude" : (targetProvider === "acp" || targetEngine === "acp" ? "ACP" : "Gemini"));
  const newTitle = `${cleanTitle(sourceTitle, "Session")} · ${targetSuffix}`.slice(0, 72);

  if (targetProvider === "codex" || targetProvider === "claude") {
    ensureConfiguredManager(targetProvider);
    const mgr = targetProvider === "codex" ? codexManager : claudeManager;
    const resolvedEff = String(body.effort || providerSettings.resolveEffort(targetProvider) || "").trim();
    const resolvedAppr = normalizeApprovalMode(body.approvalMode, "") || providerSettings.resolveApprovalMode(targetProvider) || "ask";
    const opts = { cwd, model: targetModel, reasoningEffort: resolvedEff, approvalMode: resolvedAppr, prompt: handoffText, title: newTitle };
    const created = targetProvider === "codex" ? await mgr.createThread(opts) : await mgr.createSession(opts);
    sseHub.emit("conversations_dirty", { convId: created.conversationId });
    return sendJson(res, 200, { ok: true, targetProvider, ...created });
  }
  if (targetProvider === "acp" || (targetProvider === "gemini" && targetEngine === "acp")) {
    if (!acpManager.isInstalled()) return sendJson(res, 405, { error: "Official agy CLI not installed." });
    const acpModel = targetModel || sourceModel || "gemini-4-neon-high";
    const resolvedEff = String(body.effort || providerSettings.resolveEffort("gemini") || "").trim();
    const resolvedAppr = normalizeApprovalMode(body.approvalMode, "") || providerSettings.resolveApprovalMode("gemini") || "ask";
    const created = await acpManager.createSession({
      cwd, model: acpModel, effort: resolvedEff, approvalMode: resolvedAppr, prompt: handoffText, title: newTitle,
    });
    sseHub.emit("conversations_dirty", { convId: created.conversationId });
    return sendJson(res, 200, { ok: true, targetProvider: "acp", ...created });
  }

  const createPayload = { title: newTitle, model: targetModel || "gemini-4-neon-high", tags: ["mobile-handoff"], prompt: [{ text: handoffText }] };
  const proj = sourceProjectId || (cwd ? path.basename(cwd) : "");
  if (proj && proj !== "outside-of-project") createPayload.projectId = proj;
  const { data, newConvId, normConv } = await createNormalizedGeminiConversation(createPayload, handoffText);
  return sendJson(res, 200, {
    ...data, ok: true, targetProvider: "gemini", conversationId: newConvId,
    ...(newConvId ? { conversation: normConv } : {}),
  });
}

async function handleUsageAndModelRoute(req, res, url, pathname) {
  if (pathname === "/api/settings/providers") {
    res.setHeader("Cache-Control", "no-store");
    const runtimeInfo = {
      gemini: {
        configured: Boolean(getLiveLsEnv().lsAddress || acpManager.isInstalled()),
        acpInstalled: acpManager.isInstalled(),
        lsConnected: Boolean(getLiveLsEnv().lsAddress && getLiveLsEnv().csrfToken),
      },
      codex: { configured: codexManager.isConfigured() },
      claude: {
        configured: claudeManager.isConfigured(),
        authMode: (process.env.ANTHROPIC_API_KEY && String(process.env.ANTHROPIC_API_KEY).trim()) ? "api_key" : "cli_session",
      },
    };
    if (req.method === "GET") {
      sendJson(res, 200, providerSettings.getSnapshot(runtimeInfo));
      return true;
    }
    if (req.method === "PATCH" || req.method === "PUT" || req.method === "POST") {
      const body = await readJsonBody(req);
      providerSettings.update(body);
      await Promise.allSettled([
        claudeManager.syncProviderDefaults?.(),
        codexManager.syncProviderDefaults?.(),
      ]);
      const snap = providerSettings.getSnapshot(runtimeInfo);
      sseHub.emit("settings_dirty", snap);
      sendJson(res, 200, { ok: true, ...snap });
      return true;
    }
    sendJson(res, 405, { error: "Unsupported method for /api/settings/providers" });
    return true;
  }
  if (pathname === "/api/models/providers") {
    res.setHeader("Cache-Control", "no-store");
    if (req.method !== "GET") return sendJson(res, 405, { error: "Model catalogue is read-only." }), true;
    if (url.searchParams.get("refresh") === "1") {
      acpManager.modelsFetchedAt = 0;
      if (typeof providerModels.invalidate === "function") providerModels.invalidate();
    }
    sendJson(res, 200, await providerModels());
    return true;
  }
  if (req.method === "GET" && pathname === "/api/usage/providers") {
    res.setHeader("Cache-Control", "no-store");
    sendJson(res, 200, await buildEnrichedProviderUsage());
    return true;
  }
  if (req.method === "POST" && pathname === "/api/usage/providers/probe") {
    res.setHeader("Cache-Control", "no-store");
    if (claudeManager.isConfigured()) {
      await claudeManager.probeRateLimits({ force: true }).catch((e) => warnOnError("claude:probeRateLimits", e));
    }
    if (typeof providerModels.invalidate === "function") providerModels.invalidate();
    const enriched = await buildEnrichedProviderUsage({ force: true });
    usageMemo.dirty = true;
    await refreshUsageMemoAsync().catch(() => null);
    sendJson(res, 200, enriched);
    return true;
  }
  if (req.method === "POST" && pathname === "/api/usage/antigravity/claim-reset") {
    const body = await readJsonBody(req);
    try {
      const claim = await claimAntigravityBankedReset({ resolveEnv: () => getLiveLsEnv(), resetId: body.resetId || "", project: body.project || "" });
      sendJson(res, 200, { ok: true, claim, ...(await buildEnrichedProviderUsage()) });
    } catch (err) {
      sendJson(res, err?.statusCode || 400, { error: err?.message || "Failed to claim quota reset" });
    }
    return true;
  }
  if (req.method === "GET" && pathname === "/api/usage") {
    if (usageMemo.encoded && !usageMemo.dirty && Date.now() - usageMemo.ts < 30_000) {
      sendEncodedJson(res, 200, usageMemo.encoded, req);
      return true;
    }
    if (usageMemo.encoded) {
      scheduleUsageRefresh();
      sendEncodedJson(res, 200, usageMemo.encoded, req);
      return true;
    }
    await refreshUsageMemoAsync();
    sendEncodedJson(res, 200, usageMemo.encoded, req);
    return true;
  }
  return false;
}

async function handleWorkspaceAndArtifactRoute(req, res, url, pathname) {
  if (req.method === "GET" && pathname === "/api/workspaces") {
    await Promise.allSettled([
      codexManager.isConfigured() && codexManager.metaByRawId.size === 0 ? codexManager.listThreads({ limit: 35, archived: false }) : Promise.resolve(),
      claudeManager.isConfigured() && claudeManager.metaByRawId.size === 0 ? claudeManager.listSessions({ limit: 45, archived: false }) : Promise.resolve(),
    ]);
    sendJson(res, 200, workspaceTools.buildWorkspacesDirectory());
    return true;
  }
  if (req.method === "POST" && (pathname === "/api/uploads" || pathname === "/api/files/upload")) {
    try { sendJson(res, 200, await workspaceTools.processUploadHttp(req, url, "")); }
    catch (err) { sendJson(res, err?.statusCode || 400, { error: err?.message || "Upload failed" }); }
    return true;
  }
  if (req.method === "GET" && pathname === "/api/files") {
    sendJson(res, 200, await workspaceTools.listWorkspaceFiles("_workspace", url.searchParams.get("q") || "", {
      cwd: url.searchParams.get("cwd") || "", dir: url.searchParams.get("dir") || "", scope: url.searchParams.get("scope") || "all",
    }));
    return true;
  }

  const uploadMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/upload$/);
  if (req.method === "POST" && uploadMatch) {
    try { sendJson(res, 200, await workspaceTools.processUploadHttp(req, url, decodeURIComponent(uploadMatch[1]))); }
    catch (err) { sendJson(res, err?.statusCode || 400, { error: err?.message || "Upload failed" }); }
    return true;
  }

  const fileMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/file$/);
  if ((req.method === "GET" || req.method === "HEAD" || req.method === "DELETE") && fileMatch) {
    await workspaceTools.serveConversationFile(req, res, url, decodeURIComponent(fileMatch[1]));
    return true;
  }

  const filesListMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/files$/);
  if (req.method === "GET" && filesListMatch) {
    sendJson(res, 200, await workspaceTools.listWorkspaceFiles(decodeURIComponent(filesListMatch[1]), url.searchParams.get("q") || "", {
      cwd: url.searchParams.get("cwd") || "", dir: url.searchParams.get("dir") || "", scope: url.searchParams.get("scope") || "all",
    }));
    return true;
  }

  const gitMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/git$/);
  if (req.method === "GET" && gitMatch) {
    sendJson(res, 200, { repos: await workspaceTools.inspectGitWorkspace(decodeURIComponent(gitMatch[1])) });
    return true;
  }

  const gitActionMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/git\/action$/);
  if (req.method === "POST" && gitActionMatch) {
    const id = decodeURIComponent(gitActionMatch[1]);
    const body = await readJsonBody(req);
    const { roots } = await workspaceTools.getConvWorkspaceInfo(id);
    try {
      const result = await executeGitAction({
        roots, workspace: body.workspace || "", action: body.action || "", filePath: body.filePath || "",
        message: body.message || "", stageAll: Boolean(body.stageAll), branch: body.branch || "", confirm: body.confirm === true,
      });
      const repos = await inspectGitRepos(roots);
      sseHub.emit("transcript_dirty", { convId: id });
      sendJson(res, 200, { ...result, repos });
    } catch (err) {
      sendJson(res, err?.statusCode || 400, { error: err?.message || "Git action failed" });
    }
    return true;
  }

  const taskLogMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/tasks\/([^/]+)\/log$/);
  if (req.method === "GET" && taskLogMatch) {
    const id = decodeURIComponent(taskLogMatch[1]);
    const taskId = decodeURIComponent(taskLogMatch[2]);
    const offsetParam = url.searchParams.get("offset");
    const offset = offsetParam !== null ? Number(offsetParam) : -1;
    if (providerRegistry.forConversation(id).kind === "claude" && claudeManager.isConfigured()) {
      sendJson(res, 200, await claudeManager.getTaskLog(id, taskId, { offset, maxBytes: 65536 }));
      return true;
    }
    sendJson(res, 200, parseTaskLogTail(path.join(BRAIN_ROOT, safeConvDirName(id)), taskId, {
      offset, maxBytes: 65536,
    }));
    return true;
  }

  const artifactMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/artifacts\/([^/]+)$/);
  if (req.method === "GET" && artifactMatch) {
    const id = decodeURIComponent(artifactMatch[1]);
    const rawRel = decodeURIComponent(artifactMatch[2]).replace(/\\/g, "/");
    if (!rawRel || rawRel.includes("..")) { sendJson(res, 400, { error: "Invalid artifact filename" }); return true; }
    const convRoot = path.resolve(path.join(BRAIN_ROOT, id));
    const fullPath = path.resolve(path.join(convRoot, rawRel));
    if (!fullPath.startsWith(convRoot + path.sep) || !fs.existsSync(fullPath)) { sendJson(res, 404, { error: "Artifact not found" }); return true; }
    const st = fs.statSync(fullPath);
    const ext = path.extname(fullPath).toLowerCase();
    const imageExts = [".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".svg"];
    const videoExts = [".mp4", ".webm", ".mov", ".m4v", ".mkv", ".avi", ".3gp"];
    const mediaExts = [...imageExts, ...videoExts, ".pdf", ".mp3", ".wav", ".m4a", ".ogg", ".oga", ".aac", ".flac", ".opus"];
    if (mediaExts.includes(ext)) {
      const isImage = imageExts.includes(ext);
      const isVideo = videoExts.includes(ext);
      const isPdf = ext === ".pdf";
      const isAudio = !isImage && !isVideo && !isPdf;
      const urlPath = `/api/conversations/${encodeURIComponent(id)}/file?path=${encodeURIComponent(fullPath)}&raw=1`;
      const thumbUrlPath = isVideo ? `/api/conversations/${encodeURIComponent(id)}/file?path=${encodeURIComponent(fullPath)}&thumb=1` : (isImage ? urlPath : "");
      sendJson(res, 200, { name: path.basename(fullPath), path: fullPath, sizeBytes: st.size, isImage, isPdf, isVideo, isAudio, urlPath, thumbUrlPath, content: "" });
    } else {
      sendJson(res, 200, { name: rawRel, path: fullPath, content: fs.readFileSync(fullPath, "utf8") });
    }
    return true;
  }
  return false;
}

async function handleQueueRoute(req, res, pathname) {
  const queueItemMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/queue\/([^/]+)$/);
  if (queueItemMatch) {
    const id = decodeURIComponent(queueItemMatch[1]);
    const qid = decodeURIComponent(queueItemMatch[2]);
    if (req.method === "PATCH") {
      const body = await readJsonBody(req);
      try {
        if (body.action === "send_now" || body.action === "steer") {
          const removed = messageQueue.removeItem(id, qid);
          if (!removed.removed) { sendJson(res, 404, { error: "Queued message not found" }); return true; }
          const item = removed.removed;
          const textToSend = typeof body.text === "string" && body.text.trim() ? body.text : item.text;
          try {
            const dispatched = await dispatchMessageToConversation(id, {
              prompt: textToSend, attachments: item.attachments, model: item.model,
              effort: item.effort, approvalMode: item.approvalMode, mode: body.action === "steer" ? "steer" : (item.mode || "send"),
            });
            feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
            sendJson(res, 200, { ok: true, dispatched, queue: removed.queue });
          } catch (err) {
            messageQueue.requeueFront(id, item);
            sendJson(res, err?.statusCode || 500, { error: err?.message || "Dispatch failed", queue: messageQueue.getQueue(id) });
          }
          return true;
        }
        const result = messageQueue.updateItem(id, qid, {
          ...(typeof body.text === "string" || typeof body.prompt === "string" ? { text: body.text ?? body.prompt } : {}),
          ...(body.direction ? { direction: body.direction } : {}),
          ...(typeof body.index === "number" ? { index: body.index } : {}),
          ...(typeof body.mode === "string" ? { mode: body.mode } : {}),
        });
        feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
        sendJson(res, 200, { ok: true, ...result });
      } catch (err) {
        sendJson(res, err?.statusCode || 400, { error: err?.message || "Queue update failed" });
      }
      return true;
    }
    if (req.method === "DELETE") {
      try {
        const result = messageQueue.removeItem(id, qid);
        feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
        sendJson(res, 200, { ok: true, ...result });
      } catch (err) {
        sendJson(res, err?.statusCode || 404, { error: err?.message || "Queue item not found" });
      }
      return true;
    }
  }

  const queueMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/queue$/);
  if (queueMatch) {
    const id = decodeURIComponent(queueMatch[1]);
    if (req.method === "GET") { sendJson(res, 200, { convId: id, ...messageQueue.getQueue(id) }); return true; }
    if (req.method === "POST") {
      const body = await readJsonBody(req);
      try {
        if (body.pauseQueue === true) messageQueue.setPaused(id, true);
        const result = messageQueue.enqueue(id, {
          text: body.prompt ?? body.text ?? "", attachments: Array.isArray(body.attachments) ? body.attachments : [],
          mode: body.mode || "send", model: body.model || "", effort: body.effort || body.reasoningEffort || "", approvalMode: body.approvalMode || "",
        });
        if (!result.queue.paused) scheduleQueueDrain(id, 120);
        feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
        sendJson(res, 200, { ok: true, ...result });
      } catch (err) {
        sendJson(res, err?.statusCode || 400, { error: err?.message || "Failed to enqueue message" });
      }
      return true;
    }
    if (req.method === "PATCH") {
      const body = await readJsonBody(req);
      const queue = messageQueue.setPaused(id, Boolean(body.paused));
      if (!body.paused) scheduleQueueDrain(id, 100);
      feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
      sendJson(res, 200, { ok: true, queue });
      return true;
    }
    if (req.method === "DELETE") {
      const queue = messageQueue.clearQueue(id);
      feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
      sendJson(res, 200, { ok: true, queue });
      return true;
    }
  }
  return false;
}

async function handleConversationActionRoute(req, res, url, pathname) {
  const transcriptMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/transcript$/);
  if (req.method === "GET" && transcriptMatch) {
    await handleGetTranscript(req, res, url, decodeURIComponent(transcriptMatch[1]));
    return true;
  }

  const commandsListMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/commands$/);
  if (req.method === "GET" && commandsListMatch) {
    const id = decodeURIComponent(commandsListMatch[1]);
    sendJson(res, 200, await providerRegistry.forConversation(id).getCommands(id));
    return true;
  }

  const subagentTranscriptMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/subagents\/([^/]+)\/transcript$/);
  if (req.method === "GET" && subagentTranscriptMatch) {
    const id = decodeURIComponent(subagentTranscriptMatch[1]);
    const subId = decodeURIComponent(subagentTranscriptMatch[2]);
    try {
      sendJson(res, 200, await providerRegistry.forConversation(id).getSubagentTranscript(id, subId));
    } catch (err) {
      sendJson(res, err?.statusCode || 404, { error: err?.message || "Subagent transcript unavailable" });
    }
    return true;
  }

  const subagentsMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/subagents$/);
  if (req.method === "GET" && subagentsMatch) {
    const id = decodeURIComponent(subagentsMatch[1]);
    sendJson(res, 200, { subagents: await providerRegistry.forConversation(id).getSubagents(id) });
    return true;
  }

  const permMatch = pathname.match(/^\/api\/(?:conversations|acp\/sessions)\/([^/]+)\/permission$/);
  if (req.method === "POST" && permMatch) {
    const id = decodeURIComponent(permMatch[1]);
    const body = await readJsonBody(req);
    try {
      const out = await providerRegistry.forConversation(id).resolvePermission(id, body);
      invalidateIdleGemCache(id);
      feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
      sendJson(res, 200, out);
    } catch (err) {
      sendJson(res, err?.statusCode || 500, { error: err?.message || "Failed to submit response" });
    }
    return true;
  }

  const btwMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/btw$/);
  if (req.method === "POST" && btwMatch) {
    const id = decodeURIComponent(btwMatch[1]);
    const body = await readJsonBody(req);
    const { contextSummary, cwd } = await providerRegistry.forConversation(id).buildBtwContext(id);
    sendJson(res, 200, await acpManager.runHeadlessBtw({ question: body.question || body.prompt || "", contextSummary, cwd }));
    return true;
  }

  const commandMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/command$/);
  if (req.method === "POST" && commandMatch) {
    const id = decodeURIComponent(commandMatch[1]);
    const body = await readJsonBody(req);
    const cmd = String(body.command || "").trim().toLowerCase().replace(/^\/+/, "");
    try {
      const out = await providerRegistry.forConversation(id).runCommand(id, cmd, body);
      feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
      sendJson(res, 200, out);
    } catch (err) {
      sendJson(res, err?.statusCode || 400, { error: err?.message || "Command execution failed" });
    }
    return true;
  }

  const msgMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/message$/);
  if (req.method === "POST" && msgMatch) {
    const id = decodeURIComponent(msgMatch[1]);
    try {
      const result = await dispatchMessageToConversation(id, await readJsonBody(req));
      quickCache.delete(id);
      readChatFeed.invalidate();
      sseHub.emit("transcript_dirty", { convId: id });
      sseHub.emit("conversations_dirty", { convId: id });
      sendJson(res, 200, result);
    } catch (err) {
      sendJson(res, err?.statusCode || 500, { error: err?.message || "Send failed" });
    }
    return true;
  }

  const stopMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/stop$/);
  if (req.method === "POST" && stopMatch) {
    const id = decodeURIComponent(stopMatch[1]);
    if (messageQueue.getQueue(id).items.length > 0) messageQueue.setPaused(id, true);
    const qState = messageQueue.getQueue(id);
    const result = await providerRegistry.forConversation(id).stopTurn(id);
    feedCoordinator.notifyListChanged(id, { extraEvents: ["transcript_dirty"] });
    sendJson(res, 200, { ...result, queue: qState });
    return true;
  }

  const followupMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/followup$/);
  if (req.method === "POST" && followupMatch) { await handleForkFollowup(req, res, decodeURIComponent(followupMatch[1])); return true; }

  const handoffMatch = pathname.match(/^\/api\/conversations\/([^/]+)\/handoff$/);
  if (req.method === "POST" && handoffMatch) { await handleHandoff(req, res, decodeURIComponent(handoffMatch[1])); return true; }

  const convMatch = pathname.match(/^\/api\/conversations\/([^/]+)$/);
  if (convMatch && req.method === "PATCH") {
    const id = decodeURIComponent(convMatch[1]);
    const body = await readJsonBody(req);
    const annotations = {};
    for (const k of ["title", "model", "effort", "approvalMode"]) if (typeof body[k] === "string") annotations[k] = body[k];
    for (const k of ["pinned", "starred", "archived"]) if (typeof body[k] === "boolean") annotations[k] = body[k];
    if (Array.isArray(body.tags)) annotations.tags = body.tags;
    sendJson(res, 200, await providerRegistry.forConversation(id).updateAnnotations(id, annotations, body));
    return true;
  }
  if (convMatch && req.method === "DELETE") {
    const id = decodeURIComponent(convMatch[1]);
    sendJson(res, 200, await providerRegistry.forConversation(id).deleteConversation(id));
    return true;
  }
  return false;
}

// --- HTTP Server ---

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url || "/", `http://127.0.0.1:${config.port}`);
    const pathname = url.pathname;

    if (req.method === "GET" && (pathname === "/health" || (pathname === "/api/health" && isAuthorized(req)))) {
      const curLs = getLiveLsEnv();
      const codexRunning = Array.from(codexManager.liveByRawId.values()).filter((s) => s.running).length;
      const claudeRunning = Array.from(claudeManager.liveByRawId.values()).filter((s) => s.running).length;
      return sendJson(res, 200, {
        ok: true, bridge: "antigravity-native", authenticated: isAuthorized(req),
        lsConnected: Boolean(curLs.lsAddress && curLs.csrfToken),
        lsReachable,
        pid: process.pid,
        codexEnabled: codexManager.isConfigured(), claudeEnabled: claudeManager.isConfigured(),
        claudeAuthMode: (process.env.ANTHROPIC_API_KEY && String(process.env.ANTHROPIC_API_KEY).trim()) ? "api_key" : "cli_session",
        codexRunningCount: codexRunning, claudeRunningCount: claudeRunning,
        ...acpManager.getStatusSummary(), ts: new Date().toISOString(),
      });
    }

    if (pathname.startsWith("/api/") && !isAuthorized(req)) return sendJson(res, 401, { error: "Unauthorized" });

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

    const claudeAttachment = pathname.match(/^\/api\/conversations\/([^/]+)\/attachments\/([A-Za-z0-9_-]{24})$/);
    if (claudeAttachment && isNativeClaudeId(decodeURIComponent(claudeAttachment[1]))) {
      if (req.method !== "GET") return sendJson(res, 405, { error: "Provider attachments are read-only." });
      const id = decodeURIComponent(claudeAttachment[1]);
      const image = claudeManager.readAttachment(id, claudeAttachment[2]) || nativeProviderHistory.readClaudeAttachment(id, claudeAttachment[2]);
      if (!image) return sendJson(res, 404, { error: "Provider attachment unavailable." });
      res.writeHead(200, {
        "Content-Type": image.mime, "Content-Length": image.bytes.length,
        "Cache-Control": "private, no-store", "X-Content-Type-Options": "nosniff", "Content-Disposition": "inline",
      });
      return res.end(image.bytes);
    }

    const providerRoute = pathname.match(/^\/api\/conversations\/([^/]+)(?:\/(.*))?$/);
    if (providerRoute && isStaticSnapshotProviderId(decodeURIComponent(providerRoute[1]))) {
      if (req.method !== "GET" || providerRoute[2] !== "transcript") return sendJson(res, 405, { error: "Provider history is read-only." });
      res.setHeader("Cache-Control", "no-store");
      let transcript;
      try { transcript = await providerHistory.read(decodeURIComponent(providerRoute[1])); }
      catch (err) { return sendJson(res, err.statusCode || 503, { error: err.statusCode ? err.message : "Provider transcript unavailable." }); }
      return transcript ? sendJson(res, 200, transcript) : sendJson(res, 404, { error: "Selected provider transcript is unavailable." });
    }

    if (req.method === "GET" && pathname === "/api/conversations") return await handleListConversations(req, res, url);
    if (req.method === "POST" && pathname === "/api/conversations") return await handleCreateConversation(req, res);
    if (req.method === "GET" && pathname === "/api/events") return sseHub.addClient(req, res, url.searchParams.get("convId") || "");
    if (req.method === "POST" && pathname === "/api/btw") {
      const body = await readJsonBody(req);
      return sendJson(res, 200, await acpManager.runHeadlessBtw({ question: body.question || body.prompt || "", contextSummary: "", cwd: SCRATCH_ROOT }));
    }
    if (req.method === "GET" && pathname === "/api/search") {
      const q = url.searchParams.get("q") || "";
      const { rows, errors } = await providerHistory.list();
      const [desktopRes, codexHits, claudeHits] = await Promise.all([
        callConversationService("ListConversations", { pageSize: 80, includeArchived: true }).catch(() => null),
        codexManager.isConfigured() ? codexManager.search(q, 20).catch(() => []) : Promise.resolve([]),
        claudeManager.isConfigured() ? claudeManager.search(q, 20).catch(() => []) : Promise.resolve([]),
      ]);
      if (!desktopRes && !rows.length && !errors.length && !codexHits.length && !claudeHits.length) throw new Error("Search backends unavailable");
      const results = searchConversationsFullText(Array.isArray(desktopRes?.conversations) ? desktopRes.conversations : [], q)
        .map((r) => ({ ...r, provider: "gemini", providerLabel: "Gemini" }));
      const acpHits = acpManager.search(q, 20);
      const term = q.toLowerCase().trim();
      const staticHits = term ? rows.filter((c) => [c.providerLabel, c.annotations.title, c.state.summary].some((x) => x.toLowerCase().includes(term))) : [];
      return sendJson(res, 200, { results: [...results, ...acpHits, ...codexHits, ...claudeHits, ...staticHits] });
    }

    if (await handleUsageAndModelRoute(req, res, url, pathname)) return;
    if (await handleWorkspaceAndArtifactRoute(req, res, url, pathname)) return;
    if (await handleQueueRoute(req, res, pathname)) return;
    if (await handleConversationActionRoute(req, res, url, pathname)) return;

    sendJson(res, 404, { error: "Not found" });
  } catch (err) {
    sendJson(res, err?.statusCode || 500, { error: err?.message ? err.message : String(err) });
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
  try {
    let lsWatchTimer = null;
    fs.watch(__dirname, (_ev, filename) => {
      if (filename && String(filename) !== "ls-env.json") return;
      clearTimeout(lsWatchTimer);
      lsWatchTimer = setTimeout(() => {
        const prevAddr = lsEnv.lsAddress;
        const prevTok = lsEnv.csrfToken;
        const next = getLiveLsEnv(true);
        if (next.lsAddress && next.csrfToken && (next.lsAddress !== prevAddr || next.csrfToken !== prevTok)) {
          console.log(`[bridge] Reloaded LS credentials from ls-env.json (${next.lsAddress})`);
          callConversationService("ListConversations", { pageSize: 25, includeArchived: false }, AbortSignal.timeout(10000)).catch(() => {});
          providerModels().catch(() => {});
        }
      }, 100);
      lsWatchTimer.unref?.();
    }).unref?.();
  } catch {}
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
    setTimeout(() => {
      providerModels().catch(() => {});
      refreshUsageMemoAsync().catch(() => {});
    }, 300).unref?.();
  }, 150).unref?.();
});
