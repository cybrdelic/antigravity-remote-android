import { createHash, randomUUID } from "node:crypto";
import fs from "node:fs";
import fsp from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import {
  ClaudeImagePool,
  claudeRichItems,
  detectClaudeExternalActivity,
  extractClaudeMainChainFromJsonl,
  mapClaudeToolUse,
  resolveClaudeSessionJsonlPath,
  safeMarkdown,
} from "./claude-rich-history.mjs";
import { readLogFileTail } from "./conversation-tools.mjs";
import { readLocalClaudeModelCatalogue } from "./provider-models.mjs";
import { claudeUsage, writeUsageCapture } from "./provider-usage.mjs";
import { normalizeApprovalMode } from "./provider-settings.mjs";
import { buildTurnOutcomeEvent, clip, CYBRREMOTE_MEDIA_INSTRUCTIONS, sha32, toIsoFromMs } from "./shared-utils.mjs";

export function claudeConvId(rawSessionId) {
  return `provider:native:claude:${sha32(rawSessionId)}`;
}

function inferClaudeContextLimit(model) {
  const m = String(model || "").toLowerCase();
  if (m.includes("[1m]") || m.includes("1m")) return 1_000_000;
  return 200_000;
}

export function isValidClaudeCodeModelId(model) {
  const m = String(model || "").trim();
  if (!m || m === "<synthetic>") return false;
  const low = m.toLowerCase();
  if (low === "claude") return false;
  // Reject Antigravity ACP effort-suffixed Claude IDs (e.g. claude-opus-5-5-high)
  if (/^claude-(?:opus|sonnet|haiku)-[\d-]+-(?:low|medium|high|xhigh)$/i.test(low)) return false;
  // Reject non-Claude provider model IDs
  if (
    low.startsWith("gemini-")
    || low.startsWith("gpt-")
    || low.startsWith("codex")
    || /^o[134](?:-|$)/.test(low)
    || low.includes("orchestrator")
    || low === "pro"
    || low === "flash"
    || low === "flash_lite"
    || low === "flash-lite"
  ) {
    return false;
  }
  return low === "default" || low === "opus" || low === "sonnet" || low === "haiku" || low === "fable" || low.startsWith("claude-");
}

export function sanitizeClaudeCodeModel(candidate, fallback = "") {
  if (isValidClaudeCodeModelId(candidate)) return String(candidate).trim();
  if (isValidClaudeCodeModelId(fallback)) return String(fallback).trim();
  return "";
}

function approvalToClaude(mode) {
  const m = normalizeApprovalMode(mode, "ask");
  if (m === "yolo") return "bypassPermissions";
  if (m === "auto") return "acceptEdits";
  if (m === "plan") return "plan";
  return "default";
}

function guessMime(filePath) {
  const ext = path.extname(String(filePath || "")).toLowerCase();
  if (ext === ".png") return "image/png";
  if (ext === ".jpg" || ext === ".jpeg") return "image/jpeg";
  if (ext === ".webp") return "image/webp";
  return "";
}

async function readUserClaudeDefaults() {
  const settingsPath = path.join(os.homedir(), ".claude", "settings.json");
  try {
    const raw = JSON.parse(await fsp.readFile(settingsPath, "utf8"));
    return {
      model: typeof raw?.model === "string" ? raw.model.trim() : "",
      effort: typeof raw?.effortLevel === "string" ? raw.effortLevel.trim() : "",
    };
  } catch {
    return { model: "", effort: "" };
  }
}

function createPromptQueue() {
  const queue = [];
  let waiting = null;
  let closed = false;

  return {
    push(item) {
      if (closed) return;
      if (waiting) {
        const resolve = waiting;
        waiting = null;
        resolve({ value: item, done: false });
      } else {
        queue.push(item);
      }
    },
    close() {
      closed = true;
      if (waiting) {
        const resolve = waiting;
        waiting = null;
        resolve({ value: undefined, done: true });
      }
    },
    async *[Symbol.asyncIterator]() {
      while (true) {
        if (queue.length > 0) {
          yield queue.shift();
          continue;
        }
        if (closed) return;
        const next = await new Promise((resolve) => {
          waiting = resolve;
        });
        if (next.done) return;
        yield next.value;
      }
    },
  };
}

export class ClaudeManager {
  #imagePool = new ClaudeImagePool();
  #sdkPromise = null;
  #probePromise = null;

  constructor({
    executable = "",
    timeoutMs = 15000,
    annotations = null,
    providerSettings = null,
    onRateLimits = null,
    onTurnCompleted = null,
    onEvent = null,
    usageDir = null,
  } = {}) {
    this.executable = String(executable || "").trim();
    this.timeoutMs = timeoutMs;
    this.annotations = annotations;
    this.providerSettings = providerSettings;
    this.onRateLimits = onRateLimits;
    this.onTurnCompleted = onTurnCompleted;
    this.onEvent = onEvent;
    this.usageDir = usageDir;

    this.rawByConvId = new Map();
    this.metaByRawId = new Map();
    this.liveByRawId = new Map();
    this.externalStateByRawId = new Map();
    this.usageByRawId = new Map();
    this.sdkRateLimits = new Map();
    this.taskLogFilesByConvId = new Map();
    this.jsonlPathByRawId = new Map();
    this.transcriptCache = new Map();
    this.listCache = new Map();
    this.lastRateObservedAt = 0;
    this.lastUserDefaults = { model: "", effort: "" };
    this.cachedSupportedCommands = [];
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

  isConfigured() {
    if (!this.executable) return false;
    if (path.isAbsolute(this.executable)) return fs.existsSync(this.executable);
    return true;
  }

  async loadSdk() {
    if (!this.#sdkPromise) {
      this.#sdkPromise = import("@anthropic-ai/claude-agent-sdk");
    }
    return this.#sdkPromise;
  }

  readAttachment(convId, token) {
    return this.#imagePool.get(convId, token);
  }

  async readModelCatalog(cwd = "") {
    if (!this.isConfigured()) {
      return { id: "claude-code", status: "unsupported", source: "claude-agent-sdk", reason: "executable-not-configured", launchEnabled: false, selectionMode: "none", revision: "", models: [] };
    }
    // Prefer reusing an active SDK Query handle if one is currently alive for speed
    for (const live of this.liveByRawId.values()) {
      if (live.query && typeof live.query.supportedModels === "function") {
        try {
          const rawModels = await Promise.race([
            live.query.supportedModels(),
            new Promise((_, rej) => setTimeout(() => rej(new Error("timeout")), 2500)),
          ]);
          const { claudeModels } = await import("./provider-models.mjs");
          const models = claudeModels(rawModels);
          if (models.length) {
            return await this.#annotateCatalogDefaults(models);
          }
        } catch {}
      }
    }

    const workDir = cwd && fs.existsSync(cwd) ? cwd : os.homedir();
    const res = await readLocalClaudeModelCatalogue(this.executable, workDir, 8000);
    if (res.models?.length) {
      return await this.#annotateCatalogDefaults(res.models, res.status);
    }
    return res;
  }

  #isOverageAllowed() {
    return Array.from(this.sdkRateLimits.values()).some((r) => r?.overageStatus === "allowed");
  }

  #safeDefaultModel(defaults) {
    const d = defaults?.model || "";
    if (!d) return "opus";
    if (d.toLowerCase().includes("fable") && !this.#isOverageAllowed()) return "opus";
    return sanitizeClaudeCodeModel(d) || "opus";
  }

  async #annotateCatalogDefaults(models, status = "ok") {
    const defaults = await readUserClaudeDefaults();
    this.lastUserDefaults = defaults;
    const usableDefModel = this.#safeDefaultModel(defaults);
    const hasExactDefault = Boolean(usableDefModel && models.some((m) => m.id === usableDefModel));
    const preferredFallback = models.some((m) => m.id === "opus") ? "opus" : "default";
    const overageOk = this.#isOverageAllowed();
    const annotated = models.map((m) => {
      const isFableModel = m.id === "fable" || m.id.toLowerCase().includes("fable");
      let desc = m.description || "";
      if (isFableModel && !overageOk) {
        desc = "Requires extra Claude usage credits · Opus 5.5 works on Pro";
      }
      return {
        ...m,
        ...(desc ? { description: desc } : {}),
        isDefault: Boolean(
          (hasExactDefault && m.id === usableDefModel)
          || (!hasExactDefault && (m.id === preferredFallback || m.isDefault))
        ),
        defaultEffort: m.efforts?.length && defaults.effort && m.efforts.some((e) => e.id === defaults.effort)
          ? defaults.effort
          : m.defaultEffort,
      };
    });
    const rev = createHash("sha256").update(JSON.stringify(annotated)).digest("hex").slice(0, 24);
    return {
      id: "claude-code",
      status,
      source: "claude-agent-sdk",
      reason: "ready",
      launchEnabled: true,
      selectionMode: "live_launch",
      revision: rev,
      models: annotated,
    };
  }

  registerSessionMeta(info) {
    if (!info?.sessionId) return "";
    const convId = claudeConvId(info.sessionId);
    this.rawByConvId.set(convId, info.sessionId);
    this.metaByRawId.set(info.sessionId, info);
    return convId;
  }

  async resolveRawId(convId) {
    if (this.rawByConvId.has(convId)) return this.rawByConvId.get(convId);
    await this.listSessions({ limit: 80 }).catch(() => {});
    return this.rawByConvId.get(convId) || "";
  }

  #getJsonlPath(rawId, cwd = "") {
    const cached = this.jsonlPathByRawId.get(rawId);
    if (cached && fs.existsSync(cached)) return cached;
    const hintCwd = cwd || this.metaByRawId.get(rawId)?.cwd || this.liveByRawId.get(rawId)?.cwd || "";
    const found = resolveClaudeSessionJsonlPath(rawId, hintCwd);
    if (found) this.jsonlPathByRawId.set(rawId, found);
    return found;
  }

  #resolveCompleteMessages(rawId, sdkMessages = [], cwd = "") {
    const rawMsgs = Array.isArray(sdkMessages) ? sdkMessages : [];
    const jsonlPath = this.#getJsonlPath(rawId, cwd);
    if (!jsonlPath) return rawMsgs;
    try {
      const text = fs.readFileSync(jsonlPath, "utf8");
      const chain = extractClaudeMainChainFromJsonl(text);
      if (chain.length > rawMsgs.length) return chain;
    } catch {}
    return rawMsgs;
  }

  async #loadTailEntriesForActivity(rawId, cwd = "") {
    const jsonlPath = this.#getJsonlPath(rawId, cwd);
    if (!jsonlPath) return null;
    let fh = null;
    try {
      fh = await fsp.open(jsonlPath, "r");
      const st = await fh.stat();
      if (!st.isFile() || !st.size) return { mtimeMs: Math.round(st.mtimeMs || 0), entries: [] };
      const maxRead = Math.min(st.size, 128 * 1024);
      const start = Math.max(0, st.size - maxRead);
      const buf = Buffer.allocUnsafe(maxRead);
      const { bytesRead } = await fh.read(buf, 0, maxRead, start);
      let chunk = buf.subarray(0, bytesRead).toString("utf8");
      if (start > 0) {
        const firstNl = chunk.indexOf("\n");
        chunk = firstNl >= 0 ? chunk.slice(firstNl + 1) : "";
      }
      const chain = extractClaudeMainChainFromJsonl(chunk);
      return { mtimeMs: Math.round(st.mtimeMs || 0), entries: chain };
    } catch {
      return null;
    } finally {
      try { await fh?.close(); } catch {}
    }
  }

  async #loadSessionMessages(rawId, cwd = "", sdk = null) {
    const loadedSdk = sdk || await this.loadSdk().catch(() => null);
    let sdkMsgs = [];
    if (loadedSdk && typeof loadedSdk.getSessionMessages === "function") {
      sdkMsgs = await loadedSdk.getSessionMessages(rawId, { includeSystemMessages: false }).catch(() => []);
    }
    return this.#resolveCompleteMessages(rawId, sdkMsgs, cwd);
  }

  #newLiveAssistantState(nowMs = Date.now()) {
    return { startedMs: nowMs, text: "", thinking: "", steps: [], stepsById: new Map() };
  }

  #resolveEffectiveApprovalMode(live, explicitMode = "") {
    const convId = live?.convId || "";
    const annAppr = convId ? this.annotations?.get(convId)?.approvalMode : "";
    const provAppr = this.providerSettings?.resolveApprovalMode?.("claude") || "";
    return normalizeApprovalMode(explicitMode, "")
      || normalizeApprovalMode(annAppr, "")
      || normalizeApprovalMode(live?.approvalMode, "")
      || normalizeApprovalMode(provAppr, "")
      || "ask";
  }

  #autoApprovePendingApprovals(live) {
    if (!live?.pendingPermissions?.size) return 0;
    let count = 0;
    for (const [reqId, perm] of Array.from(live.pendingPermissions.entries())) {
      if (perm.kind === "question") continue;
      live.pendingPermissions.delete(reqId);
      count++;
      try {
        perm.resolve?.({
          behavior: "allow",
          updatedInput: perm.input || {},
          toolUseID: perm.toolUseID,
        });
      } catch {}
    }
    if (count > 0) {
      live.currentFocus = "Working…";
      this.#emitProgressEvents(live, true);
    }
    return count;
  }

  async syncProviderDefaults() {
    const tasks = [];
    for (const live of this.liveByRawId.values()) {
      const effective = this.#resolveEffectiveApprovalMode(live);
      if (effective !== live.approvalMode) {
        live.approvalMode = effective;
        if (live.query) {
          tasks.push(live.query.setPermissionMode(approvalToClaude(effective)).catch(() => {}));
        }
      }
      if (effective === "yolo") {
        this.#autoApprovePendingApprovals(live);
      }
    }
    if (tasks.length) await Promise.allSettled(tasks);
  }

  ensureLiveSession(rawId) {
    let live = this.liveByRawId.get(rawId);
    if (!live) {
      const meta = this.metaByRawId.get(rawId) || {};
      const convId = claudeConvId(rawId);
      const annAppr = normalizeApprovalMode(this.annotations?.get(convId)?.approvalMode, "");
      live = {
        rawId,
        convId,
        cwd: meta.cwd || os.homedir(),
        model: "",
        effort: "",
        approvalMode: annAppr,
        running: false,
        activeStartedMs: 0,
        lastListDirtyEmitMs: 0,
        lastTool: "",
        lastStepCount: 0,
        _turnCompletedEmitted: false,
        stoppedMidTurn: false,
        stopReason: "",
        currentFocus: "",
        lastReplySnippet: "",
        pendingPermissions: new Map(),
        query: null,
        promptQueue: null,
        abortController: null,
        liveUserPrompt: "",
        liveAssistant: null,
        updateTime: new Date().toISOString(),
      };
      this.liveByRawId.set(rawId, live);
      this.rawByConvId.set(live.convId, rawId);
    }
    return live;
  }

  #emitProgressEvents(live, immediateList = false, throttleMs = 850) {
    if (!live) return;
    this.invalidateTranscript(live.rawId);
    this.listCache.clear();
    this.onEvent?.({ type: "transcript_dirty", convId: live.convId });
    const now = Date.now();
    if (immediateList || now - (live.lastListDirtyEmitMs || 0) >= throttleMs) {
      live.lastListDirtyEmitMs = now;
      this.onEvent?.({ type: "conversations_dirty", convId: live.convId });
    }
  }

  serializeConversation(info, archivedOverride = null) {
    const rawId = info.sessionId;
    const convId = claudeConvId(rawId);
    const live = this.liveByRawId.get(rawId);
    const ann = this.annotations?.get(convId) || {};

    const title = (ann.title && String(ann.title).trim())
      || safeMarkdown(info.customTitle || "", 90)
      || safeMarkdown(info.summary || "", 90)
      || safeMarkdown(info.firstPrompt || "", 90)
      || "Claude Code session";

    const cwd = live?.cwd || info.cwd || "";
    const usage = this.usageByRawId.get(rawId);
    const sanitizedAnnModel = sanitizeClaudeCodeModel(ann.model);
    if (ann.model && !sanitizedAnnModel && this.annotations) {
      this.annotations.update(convId, { model: "" });
    }
    const safeDef = this.#safeDefaultModel(this.lastUserDefaults);
    const model = sanitizedAnnModel
      || sanitizeClaudeCodeModel(live?.model, usage?.activeModel || safeDef)
      || "opus";
    const effort = ann.effort || live?.effort || "";
    const approvalMode = this.#resolveEffectiveApprovalMode(live || { convId });
    const isArchived = archivedOverride !== null
      ? Boolean(archivedOverride)
      : (ann.archived !== undefined ? Boolean(ann.archived) : Boolean(info.archived));

    const hasPendingPerm = live ? live.pendingPermissions.size > 0 : false;
    const hasPendingQuestion = live
      ? Array.from(live.pendingPermissions.values()).some((p) => p.kind === "question")
      : false;
    const ext = !live?.query ? this.externalStateByRawId.get(rawId) : null;
    const diskMs = Number(info.lastModified || 0);
    const extWindowMs = ext?.openToolCount > 0 ? 900_000 : 25_000;
    const extFresh = Boolean(ext?.working && !live?.stoppedMidTurn && (Date.now() - Math.max(ext.checkedAt || 0, diskMs)) < extWindowMs);
    const isRunning = live?.query ? Boolean(live.running) : (Boolean(live?.running) || extFresh);
    const activeSinceMs = isRunning
      ? Number((live?.activeStartedMs || 0) || (extFresh ? ext.startedMs : 0) || diskMs || 0)
      : 0;
    const focusText = live?.currentFocus || (extFresh ? ext.focus : "") || (isRunning ? "Working in Claude…" : "");
    const extStopped = Boolean(!live?.query && !isRunning && ext?.endedMidTurn);
    const effectiveStopped = !hasPendingQuestion && !hasPendingPerm && !isRunning
      && Boolean(live?.stoppedMidTurn || extStopped);
    const effectiveStopReason = live?.stopReason || (extStopped ? (ext?.stopReason || "") : "");

    let derivedState = "idle";
    let statusLabel = "Ready";
    let statusDetail = "";
    if (hasPendingQuestion) {
      derivedState = "waiting_question";
      statusLabel = "Input requested";
    } else if (hasPendingPerm) {
      derivedState = "waiting_permission";
      statusLabel = "Approval needed";
    } else if (isRunning) {
      derivedState = "running";
      statusLabel = "Working";
      statusDetail = focusText;
    } else if (effectiveStopped) {
      derivedState = "stopped";
      statusLabel = "Stopped";
      statusDetail = effectiveStopReason;
    }

    const contextUsedTokens = Number(usage?.contextUsedTokens || 0);
    const contextLimitTokens = inferClaudeContextLimit(model);
    const contextPct = contextLimitTokens > 0 && contextUsedTokens > 0
      ? Math.min(100, Math.round((contextUsedTokens / contextLimitTokens) * 1000) / 10)
      : 0;
    const totalTokens = Number(usage?.cumulativeInputTokens || 0) + Number(usage?.cumulativeOutputTokens || 0);

    const createTime = toIsoFromMs(info.createdAt) || toIsoFromMs(info.lastModified) || live?.updateTime || new Date().toISOString();
    const diskUpdate = toIsoFromMs(info.lastModified) || createTime;
    const updateTime = live?.updateTime && live.updateTime > diskUpdate ? live.updateTime : diskUpdate;

    return {
      id: convId,
      rawId,
      provider: "claude",
      providerLabel: "Claude",
      source: "claude_agent_sdk",
      cwd,
      metadata: {
        projectId: cwd ? path.basename(cwd) : "claude",
        cwd,
        branch: info.gitBranch || "",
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
        summary: safeMarkdown(info.firstPrompt || info.summary || "", 120) || (isArchived ? "Archived Claude session" : "Claude Code session"),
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
        currentFocus: focusText,
        lastTool: live?.lastTool || "",
        stepCount: live?.liveAssistant?.steps?.length || live?.lastStepCount || ext?.openToolCount || 0,
        activeSteps: [],
        artifactCount: 0,
        mediaCount: 0,
        lastReplySnippet: live?.lastReplySnippet || ((cwd ? path.basename(cwd) : "") + (info.gitBranch ? ` · ${info.gitBranch}` : "")),
        totalTokens,
        contextUsedTokens,
        contextLimitTokens,
        contextPct,
        activeModel: model,
        reasoningEffort: effort,
        approvalMode,
        statusLabel,
        statusDetail,
        derivedState,
        isWorking: isRunning,
        activeSinceMs,
        pendingPermissionCount: live ? live.pendingPermissions.size : 0,
        stoppedMidTurn: effectiveStopped,
        stopReason: effectiveStopReason,
        hasCompletedTurn: Boolean(info.firstPrompt || info.summary),
        lastDurationSec: 0,
      },
    };
  }

  async listSessions({ limit = 50, offset = 0, archived = false } = {}) {
    const cacheKey = `${Math.max(1, Math.min(Number(limit) || 50, 120))}:${Math.max(0, Number(offset) || 0)}:${Boolean(archived)}`;
    const now = Date.now();
    const listHit = this.listCache.get(cacheKey);
    const hasRunningLive = Array.from(this.liveByRawId.values()).some((s) => s.running);
    if (listHit && !hasRunningLive && (now - listHit.at) < 4000) {
      return { rows: listHit.rows.map((r) => ({ ...r })), nextCursor: listHit.nextCursor || "" };
    }
    const sdk = await this.loadSdk();
    this.lastUserDefaults = await readUserClaudeDefaults().catch(() => this.lastUserDefaults);
    const list = await sdk.listSessions({
      limit: Math.max(1, Math.min(Number(limit) || 50, 120)),
      offset: Math.max(0, Number(offset) || 0),
    });
    const rows = [];
    const recentToCheck = [];
    for (const info of Array.isArray(list) ? list : []) {
      if (!info?.sessionId) continue;
      this.registerSessionMeta(info);
      const convId = claudeConvId(info.sessionId);
      const ann = this.annotations?.get(convId) || {};
      const isArch = ann.archived !== undefined ? Boolean(ann.archived) : Boolean(info.archived);
      if (Boolean(archived) !== isArch) continue;
      const live = this.liveByRawId.get(info.sessionId);
      const mtime = Number(info.lastModified || 0);
      if (!live?.query && !live?.stoppedMidTurn && mtime) {
        const isRecentWindow = (now - mtime) < 900_000;
        const cachedExt = this.externalStateByRawId.get(info.sessionId);
        const needCheck = isRecentWindow
          ? (!cachedExt || cachedExt.diskMtime !== mtime || (cachedExt.working && now - (cachedExt.checkedAt || 0) > 6000))
          : (rows.length < 15 && (!cachedExt || cachedExt.diskMtime !== mtime));
        if (needCheck) {
          recentToCheck.push(info);
        }
      }
      rows.push({ info, isArch });
    }
    if (recentToCheck.length) {
      await Promise.allSettled(recentToCheck.slice(0, 20).map(async (info) => {
        try {
          const mtime = Number(info.lastModified || 0);
          const tail = await this.#loadTailEntriesForActivity(info.sessionId, info.cwd || "");
          const msgs = tail ? tail.entries : await this.#loadSessionMessages(info.sessionId, info.cwd || "", sdk);
          const ext = detectClaudeExternalActivity(Array.isArray(msgs) ? msgs.slice(-120) : [], mtime, now);
          this.externalStateByRawId.set(info.sessionId, { ...ext, diskMtime: mtime, checkedAt: now });
        } catch {}
      }));
    }
    const serialized = rows.map((r) => this.serializeConversation(r.info, r.isArch));
    this.listCache.set(cacheKey, { at: Date.now(), rows: serialized, nextCursor: "" });
    return { rows: serialized, nextCursor: "" };
  }

  async getTranscriptPayload(convId, { limit = 80, cursor = "" } = {}) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Claude conversation not found"), { statusCode: 404 });

    const pageLimit = Math.max(4, Math.min(Number(limit) || 80, 200));
    const tCacheKey = `${rawId}:${pageLimit}:${cursor}`;
    const liveExisting = this.liveByRawId.get(rawId);
    const ann = this.annotations?.get(convId) || {};
    const annSig = `${ann.title || ""}|${ann.model || ""}|${ann.effort || ""}|${ann.approvalMode || ""}|${ann.archived ? 1 : 0}`;
    const jsonlPath = this.#getJsonlPath(rawId);
    let statSig = "";
    if (jsonlPath) {
      try {
        const st = fs.statSync(jsonlPath);
        statSig = `${Math.round(st.mtimeMs)}:${st.size}`;
      } catch {}
    }
    if (!liveExisting?.running && !(liveExisting?.pendingPermissions?.size > 0) && statSig) {
      const hit = this.transcriptCache.get(tCacheKey);
      if (hit && !hit.isWorking && hit.statSig === statSig && hit.annSig === annSig && (Date.now() - hit.at) < 30_000) {
        this.transcriptCache.delete(tCacheKey);
        this.transcriptCache.set(tCacheKey, hit);
        return { ...hit.payload };
      }
    }

    const sdk = await this.loadSdk();
    const [info, allMessages, subagentIds] = await Promise.all([
      sdk.getSessionInfo(rawId).catch(() => this.metaByRawId.get(rawId) || { sessionId: rawId }),
      sdk.getSessionMessages(rawId, { includeSystemMessages: false }),
      typeof sdk.listSubagents === "function" ? sdk.listSubagents(rawId).catch(() => []) : Promise.resolve([]),
    ]);

    const sessInfo = info || { sessionId: rawId };
    this.registerSessionMeta(sessInfo);
    const live = this.liveByRawId.get(rawId);

    const msgs = this.#resolveCompleteMessages(rawId, allMessages);
    const nowMs = Date.now();
    const diskMtime = Number(sessInfo.lastModified || 0);
    const ext = !live?.query ? detectClaudeExternalActivity(msgs.slice(-120), diskMtime, nowMs) : null;
    if (ext && !live?.query) {
      if (ext.working || ext.endedMidTurn) {
        this.externalStateByRawId.set(rawId, { ...ext, diskMtime, checkedAt: nowMs });
      } else {
        this.externalStateByRawId.delete(rawId);
      }
    }
    const transcriptRunning = Boolean(live?.running || (ext?.working && !live?.stoppedMidTurn));

    const fullRich = claudeRichItems(msgs, convId, this.#imagePool, {
      isRunning: transcriptRunning,
      cwd: sessInfo.cwd || live?.cwd || "",
    });
    const allRichItems = Array.isArray(fullRich.items) ? fullRich.items : [];
    const endIdx = cursor && /^\d+$/.test(cursor) ? Math.min(allRichItems.length, Number(cursor)) : allRichItems.length;
    const startIdx = Math.max(0, endIdx - pageLimit);
    const nextCursor = startIdx > 0 ? String(startIdx) : "";
    const rich = {
      ...fullRich,
      items: allRichItems.slice(startIdx, endIdx).map((it, i) => ({ ...it, stepIndex: startIdx + i })),
    };
    if (rich.usageSummary?.contextUsedTokens > 0 || rich.usageSummary?.activeModel !== "claude") {
      this.usageByRawId.set(rawId, rich.usageSummary);
    }

    const items = [...rich.items];

    if (!live?.query && ext && !cursor && ext.working && !live?.stoppedMidTurn) {
      const lastItem = items.at(-1);
      if (lastItem?.kind === "assistant") {
        lastItem.isLive = true;
      } else if (lastItem?.kind === "user") {
        items.push({
          kind: "assistant",
          timestamp: new Date(ext.startedMs || nowMs).toISOString(),
          model: rich.usageSummary.activeModel || "claude",
          text: "",
          isLive: true,
          wasStopped: false,
          activity: {
            durationSec: Math.max(1, Math.round((nowMs - (ext.startedMs || nowMs)) / 1000)),
            exploredCount: 0,
            thoughts: [],
            steps: [],
          },
          filesChanged: [],
          artifacts: [],
          media: [],
        });
      }
    }

    // If a live SDK turn is currently streaming and not yet written/flushed in this page, overlay it
    if (!cursor && live?.running) {
      if (live.liveUserPrompt) {
        const lastUser = [...items].reverse().find((x) => x.kind === "user");
        if (!lastUser || lastUser.text.trim() !== live.liveUserPrompt.trim()) {
          items.push({
            kind: "user",
            timestamp: live.updateTime,
            model: "",
            text: live.liveUserPrompt,
            isLive: false,
            wasStopped: false,
            activity: null,
            filesChanged: [],
            artifacts: [],
            media: [],
          });
        }
      }
      if (live.liveAssistant) {
        const la = live.liveAssistant;
        const cleanLiveSteps = la.steps.map(({ id: _id, ...rest }) => ({ ...rest }));
        const lastItem = items.at(-1);
        if (lastItem?.kind === "assistant") {
          lastItem.isLive = true;
          lastItem.wasStopped = false;
          if (!lastItem.activity) {
            lastItem.activity = { durationSec: 1, exploredCount: 0, thoughts: [], steps: [] };
          }
          const diskSteps = Array.isArray(lastItem.activity.steps) ? lastItem.activity.steps : [];
          const diskStepIds = new Set(diskSteps.map((s) => s.name).filter(Boolean));
          for (const ls of cleanLiveSteps) {
            if (ls.name && diskStepIds.has(ls.name)) continue;
            if (!ls.name && cleanLiveSteps.length <= diskSteps.length) continue;
            diskSteps.push(ls);
            if (ls.name) diskStepIds.add(ls.name);
          }
          lastItem.activity.steps = diskSteps;
          lastItem.activity.exploredCount = diskSteps.filter((s) => s.isReadOnly).length;
          lastItem.activity.durationSec = Math.max(
            Number(lastItem.activity.durationSec || 0),
            Math.max(1, Math.round((Date.now() - la.startedMs) / 1000)),
          );
          if ((!lastItem.activity.thoughts || !lastItem.activity.thoughts.length) && la.thinking) {
            lastItem.activity.thoughts = [la.thinking];
          }
          if ((!lastItem.text || la.text.length > lastItem.text.length + 12) && la.text) {
            lastItem.text = la.text;
          }
        } else {
          items.push({
            kind: "assistant",
            timestamp: live.updateTime,
            model: live.model || rich.usageSummary.activeModel || "claude",
            text: la.text,
            isLive: true,
            wasStopped: false,
            activity: {
              durationSec: Math.max(1, Math.round((Date.now() - la.startedMs) / 1000)),
              exploredCount: cleanLiveSteps.filter((s) => s.isReadOnly).length,
              thoughts: la.thinking ? [la.thinking] : [],
              steps: cleanLiveSteps,
            },
            filesChanged: [],
            artifacts: [],
            media: [],
          });
        }
      }
    }

    items.forEach((it, idx) => { it.stepIndex = startIdx + idx; });

    const subagents = Array.isArray(subagentIds)
      ? subagentIds.slice(0, 30).map((agentId) => ({
          id: `${convId}:agent:${agentId}`,
          rawAgentId: agentId,
          role: `Agent ${agentId.slice(0, 8)}`,
          status: "Completed",
          derivedState: "idle",
          focus: "",
          stepCount: 0,
          updateTime: toIsoFromMs(sessInfo.lastModified),
        }))
      : [];

    const conv = this.serializeConversation(sessInfo);
    const activeModel = conv.telemetry.activeModel;
    const contextLimitTokens = inferClaudeContextLimit(activeModel);
    const contextUsedTokens = rich.usageSummary.contextUsedTokens || conv.telemetry.contextUsedTokens;
    const contextPct = contextLimitTokens > 0 && contextUsedTokens > 0
      ? Math.min(100, Math.round((contextUsedTokens / contextLimitTokens) * 1000) / 10)
      : conv.telemetry.contextPct;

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

    const rawBgTasks = Array.isArray(fullRich.backgroundTasks) ? fullRich.backgroundTasks : [];
    const taskLogMap = new Map();
    for (const bt of rawBgTasks) {
      if (bt?.taskId) {
        taskLogMap.set(String(bt.taskId), {
          outputFile: String(bt.outputFile || ""),
          output: String(bt.output || ""),
          status: String(bt.status || "DONE"),
        });
      }
    }
    if (taskLogMap.size > 0) this.taskLogFilesByConvId.set(convId, taskLogMap);
    const backgroundTasks = rawBgTasks.map(({ outputFile: _of, ...rest }) => rest);

    const outPayload = {
      conversation: conv,
      items,
      latestFocus: live?.currentFocus || conv.telemetry.currentFocus,
      activeSteps: rich.activeSteps,
      artifacts: rich.artifacts,
      media: rich.media,
      links: [],
      filesChanged: rich.filesChanged,
      backgroundTasks,
      subagents,
      pendingPermissions,
      referencedPaths: rich.referencedPaths,
      context: {
        activeModel,
        contextUsedTokens,
        contextLimitTokens,
        contextPct,
        inputTokens: rich.usageSummary.inputTokens,
        cacheReadTokens: rich.usageSummary.cacheReadTokens,
        outputTokens: rich.usageSummary.outputTokens,
        cumulativeInputTokens: rich.usageSummary.cumulativeInputTokens,
        cumulativeOutputTokens: rich.usageSummary.cumulativeOutputTokens,
        cumulativeCacheTokens: rich.usageSummary.cumulativeCacheTokens,
        userPromptTokens: 0,
        toolPayloadTokens: 0,
        turnCount: items.filter((x) => x.kind === "assistant").length,
        totalDurationSec: items.reduce((acc, it) => acc + Number(it?.activity?.durationSec || 0), 0),
      },
      statusLabel: conv.telemetry.statusLabel,
      statusDetail: conv.telemetry.statusDetail,
      derivedState: conv.telemetry.derivedState,
      isWorking: Boolean(conv.telemetry.isWorking),
      activeSinceMs: Number(conv.telemetry.activeSinceMs || 0),
      stoppedMidTurn: conv.telemetry.stoppedMidTurn,
      stopReason: conv.telemetry.stopReason,
      hasCompletedTurn: items.some((x) => x.kind === "assistant" && !x.isLive),
      lastDurationSec: items.length ? (items[items.length - 1]?.activity?.durationSec || 0) : 0,
      totalSteps: items.length,
      nextCursor,
      hasMoreOlder: Boolean(nextCursor),
    };
    if (!outPayload.isWorking && !(live?.pendingPermissions?.size > 0) && statSig) {
      if (this.transcriptCache.size >= 24) {
        const oldest = this.transcriptCache.keys().next().value;
        this.transcriptCache.delete(oldest);
      }
      this.transcriptCache.set(tCacheKey, { at: Date.now(), statSig, annSig, isWorking: false, payload: outPayload });
    }
    return outPayload;
  }

  async createSession({ cwd, title, prompt, model, reasoningEffort, approvalMode, images } = {}) {
    if (!this.isConfigured()) throw new Error("Claude Code executable is not configured");
    const sdk = await this.loadSdk();
    const resolvedCwd = cwd && fs.existsSync(cwd) ? cwd : os.homedir();
    const rawId = randomUUID();
    const convId = claudeConvId(rawId);
    const defaults = await readUserClaudeDefaults();
    this.lastUserDefaults = defaults;
    const safeReqModel = sanitizeClaudeCodeModel(model);
    const chosenModel = sanitizeClaudeCodeModel(model, this.#safeDefaultModel(defaults)) || "opus";
    const chosenEffort = reasoningEffort || defaults.effort || "";

    const info = {
      sessionId: rawId,
      summary: String(title || prompt || "New Claude session").slice(0, 100),
      customTitle: title ? String(title).trim() : "",
      firstPrompt: prompt ? String(prompt).slice(0, 120) : "",
      cwd: resolvedCwd,
      createdAt: Date.now(),
      lastModified: Date.now(),
    };
    this.registerSessionMeta(info);
    const live = this.ensureLiveSession(rawId);
    live.cwd = resolvedCwd;
    live.model = chosenModel;
    live.effort = chosenEffort;
    live.approvalMode = approvalMode || "ask";

    if (this.annotations) {
      this.annotations.update(convId, {
        ...(safeReqModel ? { model: safeReqModel } : {}),
        ...(chosenEffort ? { effort: chosenEffort } : {}),
        ...(approvalMode ? { approvalMode } : {}),
        ...(title ? { title: String(title).trim() } : {}),
      });
    }

    if ((prompt && String(prompt).trim()) || (Array.isArray(images) && images.length)) {
      await this.sendMessage(convId, {
        text: String(prompt || ""),
        model: chosenModel,
        reasoningEffort: chosenEffort,
        approvalMode: approvalMode || "ask",
        images,
        isNewSession: true,
      });
      if (title && String(title).trim()) {
        sdk.renameSession(rawId, String(title).trim()).catch(() => {});
      }
    }

    return {
      conversationId: convId,
      conversation: this.serializeConversation(info),
    };
  }

  async #ensureLiveQuery(live, { model, reasoningEffort, approvalMode, isNewSession = false }) {
    const safeRequestedModel = sanitizeClaudeCodeModel(model);
    const effectiveApproval = this.#resolveEffectiveApprovalMode(live, approvalMode);
    if (live.query) {
      if (safeRequestedModel && safeRequestedModel !== live.model) {
        live.model = safeRequestedModel;
        await live.query.setModel(safeRequestedModel).catch(() => {});
      }
      if (reasoningEffort && reasoningEffort !== live.effort) {
        live.effort = reasoningEffort;
        await live.query.applyFlagSettings({ effortLevel: reasoningEffort }).catch(() => {});
      }
      if (effectiveApproval && effectiveApproval !== live.approvalMode) {
        live.approvalMode = effectiveApproval;
        await live.query.setPermissionMode(approvalToClaude(effectiveApproval)).catch(() => {});
      }
      return;
    }

    const sdk = await this.loadSdk();
    const defaults = await readUserClaudeDefaults();
    this.lastUserDefaults = defaults;
    const chosenModel = sanitizeClaudeCodeModel(
      model,
      sanitizeClaudeCodeModel(live.model, this.#safeDefaultModel(defaults))
    ) || "opus";
    const chosenEffort = reasoningEffort || live.effort || defaults.effort || "";
    const mode = approvalToClaude(effectiveApproval);

    live.model = chosenModel;
    live.effort = chosenEffort;
    live.approvalMode = effectiveApproval;

    const queue = createPromptQueue();
    const abortController = new AbortController();
    live.promptQueue = queue;
    live.abortController = abortController;

    const options = {
      cwd: live.cwd && fs.existsSync(live.cwd) ? live.cwd : os.homedir(),
      pathToClaudeCodeExecutable: this.executable,
      model: chosenModel,
      ...(chosenEffort ? { effort: chosenEffort } : {}),
      permissionMode: mode,
      allowDangerouslySkipPermissions: true,
      settingSources: ["user", "project", "local"],
      tools: { type: "preset", preset: "claude_code" },
      systemPrompt: {
        type: "preset",
        preset: "claude_code",
        append: CYBRREMOTE_MEDIA_INSTRUCTIONS,
      },
      includePartialMessages: true,
      enableFileCheckpointing: true,
      abortController,
      ...(isNewSession ? { sessionId: live.rawId } : { resume: live.rawId }),
      canUseTool: (toolName, input, opts) => this.#handleCanUseTool(live, toolName, input, opts),
    };

    const q = sdk.query({ prompt: queue, options });
    live.query = q;
    if (typeof q.supportedCommands === "function") {
      q.supportedCommands()
        .then((cmds) => {
          if (Array.isArray(cmds) && cmds.length) {
            live.supportedCommands = cmds;
            this.cachedSupportedCommands = cmds;
            this.onEvent?.({ type: "commands_changed", convId: live.convId });
          }
        })
        .catch(() => {});
    }
    this.#consumeQueryStream(live, q);
  }

  #handleCanUseTool(live, toolName, input, opts) {
    const reqId = opts?.toolUseID || randomUUID();
    const signal = opts?.signal;
    const isQuestion = toolName === "AskUserQuestion";
    const qs = isQuestion && Array.isArray(input?.questions) ? input.questions : [];
    if (!isQuestion && this.#resolveEffectiveApprovalMode(live) === "yolo") {
      return Promise.resolve({ behavior: "allow", updatedInput: input || {}, toolUseID: opts?.toolUseID });
    }

    return new Promise((resolve) => {
      const cleanupAbort = () => {
        if (live.pendingPermissions.delete(reqId)) {
          resolve({ behavior: "deny", message: "Cancelled", interrupt: true, toolUseID: opts?.toolUseID });
        }
      };
      if (signal) {
        if (signal.aborted) {
          resolve({ behavior: "deny", message: "Aborted", interrupt: true, toolUseID: opts?.toolUseID });
          return;
        }
        signal.addEventListener("abort", cleanupAbort, { once: true });
      }

      if (isQuestion) {
        live.pendingPermissions.set(reqId, {
          requestId: reqId,
          kind: "question",
          toolName,
          input,
          suggestions: opts?.suggestions,
          toolUseID: opts?.toolUseID,
          title: qs[0]?.header || "Question from Claude",
          description: qs[0]?.question || "Claude is waiting for your answer",
          questions: qs.map((q) => ({
            id: String(q.question || ""),
            header: String(q.header || ""),
            question: String(q.question || ""),
            isMultiSelect: Boolean(q.multiSelect),
            multiSelect: Boolean(q.multiSelect),
            isOther: true,
            options: Array.isArray(q.options)
              ? q.options.map((o) => ({ label: String(o.label || ""), description: String(o.description || "") }))
              : [],
          })),
          options: [],
          resolve: (decision) => {
            signal?.removeEventListener("abort", cleanupAbort);
            resolve(decision);
          },
        });
        live.currentFocus = `Question: ${clip(qs[0]?.question || "Waiting for input", 70)}`;
      } else {
        const title = toolName === "ExitPlanMode"
          ? "Approve plan & begin implementation"
          : `Approve ${toolName}`;
        const descParts = [];
        if (input?.command) descParts.push(String(input.command));
        if (input?.file_path) descParts.push(`File: ${input.file_path}`);
        if (opts?.blockedPath) descParts.push(`Path: ${opts.blockedPath}`);
        if (opts?.decisionReason) descParts.push(String(opts.decisionReason));
        if (!descParts.length && input) descParts.push(clip(JSON.stringify(input), 500));

        const options = [
          { optionId: "allow", name: "Allow once", kind: "allow_once" },
          ...(Array.isArray(opts?.suggestions) && opts.suggestions.length
            ? [{ optionId: "allow_session", name: "Always allow for session", kind: "allow_always" }]
            : []),
          { optionId: "deny", name: "Deny", kind: "reject_once" },
        ];
        live.pendingPermissions.set(reqId, {
          requestId: reqId,
          kind: "approval",
          toolName,
          input,
          suggestions: opts?.suggestions,
          toolUseID: opts?.toolUseID,
          title,
          description: descParts.join("\n"),
          questions: [],
          options,
          resolve: (decision) => {
            signal?.removeEventListener("abort", cleanupAbort);
            resolve(decision);
          },
        });
        live.currentFocus = `Approval needed: ${title}`;
      }
      live.updateTime = new Date().toISOString();
      this.onEvent?.({
        type: "permission_request",
        convId: live.convId,
        kind: isQuestion ? "question" : "approval",
        title: isQuestion ? (qs[0]?.header || "Question from Claude") : `Approve ${toolName}`,
      });
      this.#emitProgressEvents(live, true);
    });
  }

  async #consumeQueryStream(live, q) {
    try {
      for await (const msg of q) {
        if (!msg || typeof msg !== "object") continue;
        live.updateTime = new Date().toISOString();

        if (msg.type === "rate_limit_event" && msg.rate_limit_info) {
          this.#recordRateLimit(msg.rate_limit_info);
          continue;
        }

        if (msg.type === "system" && msg.subtype === "commands_changed" && Array.isArray(msg.commands)) {
          live.supportedCommands = msg.commands;
          this.cachedSupportedCommands = msg.commands;
          this.onEvent?.({ type: "commands_changed", convId: live.convId });
          continue;
        }

        if (msg.type === "system" && msg.subtype === "session_state_changed") {
          if (msg.state === "running" || msg.state === "requires_action") {
            live.running = true;
            if (!live.activeStartedMs) live.activeStartedMs = Date.now();
          } else if (msg.state === "idle") {
            const wasWorking = live.running;
            live.lastStepCount = live.liveAssistant?.steps?.length || live.lastStepCount || 0;
            live.running = false;
            live.activeStartedMs = 0;
            live.liveAssistant = null;
            live.liveUserPrompt = "";
            live.currentFocus = "";
            if (wasWorking) {
              this.#emitTurnCompleted(live, live.stoppedMidTurn ? "stopped" : "completed");
            }
          }
          this.#emitProgressEvents(live, true);
          continue;
        }

        if (msg.type === "stream_event" && msg.event) {
          const ev = msg.event;
          if (!live.liveAssistant) {
            live.liveAssistant = this.#newLiveAssistantState();
          }
          if (!live.liveAssistant.stepsById) live.liveAssistant.stepsById = new Map();
          let isStepStart = false;
          if (ev.type === "content_block_start" && ev.content_block?.type === "text") {
            if (live.liveAssistant.text.length > 0 && !/\s$/.test(live.liveAssistant.text)) {
              live.liveAssistant.text += "\n\n";
            }
          } else if (ev.type === "content_block_delta" && ev.delta) {
            if (ev.delta.type === "text_delta" && ev.delta.text) {
              live.liveAssistant.text += ev.delta.text;
              live.lastReplySnippet = clip(live.liveAssistant.text.replace(/\s+/g, " "), 140);
              live.currentFocus = "Writing response…";
            } else if (ev.delta.type === "thinking_delta" && ev.delta.thinking) {
              live.liveAssistant.thinking += ev.delta.thinking;
              live.currentFocus = "Thinking…";
            }
          } else if (ev.type === "content_block_start" && ev.content_block?.type === "tool_use") {
            const blockId = String(ev.content_block.id || "");
            const name = String(ev.content_block.name || "tool");
            live.lastTool = name;
            live.currentFocus = `Running ${name}…`;
            const step = mapClaudeToolUse({
              id: blockId,
              name,
              input: ev.content_block.input || {},
            });
            step.id = blockId;
            step.status = "RUNNING";
            step.startedMs = Date.now();
            if (!step.summary || step.summary === "Tool call" || step.summary === "Shell command") {
              step.summary = `Running ${name}…`;
            }
            live.liveAssistant.steps.push(step);
            if (blockId) live.liveAssistant.stepsById.set(blockId, step);
            isStepStart = true;
          }
          this.#emitProgressEvents(live, isStepStart);
          continue;
        }

        if (msg.type === "assistant" && Array.isArray(msg.message?.content)) {
          if (!live.liveAssistant) {
            live.liveAssistant = this.#newLiveAssistantState();
          }
          if (!live.liveAssistant.stepsById) live.liveAssistant.stepsById = new Map();
          let changed = false;
          for (const b of msg.message.content) {
            if (b?.type !== "tool_use") continue;
            const blockId = String(b.id || "");
            const mapped = mapClaudeToolUse(b);
            const existing = blockId ? live.liveAssistant.stepsById.get(blockId) : null;
            if (existing) {
              Object.assign(existing, {
                kind: mapped.kind,
                label: mapped.label,
                summary: mapped.summary,
                filePath: mapped.filePath,
                fileName: mapped.fileName,
                isReadOnly: mapped.isReadOnly,
                addedLines: mapped.addedLines,
                removedLines: mapped.removedLines,
                diffSnippet: mapped.diffSnippet,
                args: mapped.args,
                questions: mapped.questions,
              });
              changed = true;
            } else {
              mapped.id = blockId;
              mapped.status = "RUNNING";
              mapped.startedMs = Date.now();
              live.liveAssistant.steps.push(mapped);
              if (blockId) live.liveAssistant.stepsById.set(blockId, mapped);
              changed = true;
            }
          }
          if (changed) this.#emitProgressEvents(live, false);
          continue;
        }

        if (msg.type === "user" && Array.isArray(msg.message?.content)) {
          if (live.liveAssistant?.stepsById) {
            let resolvedStep = false;
            for (const b of msg.message.content) {
              if (b?.type !== "tool_result" || !b.tool_use_id) continue;
              const target = live.liveAssistant.stepsById.get(String(b.tool_use_id));
              if (target) {
                target.status = b.is_error ? "ERROR" : "DONE";
                target.durationSec = Math.max(1, Math.round((Date.now() - (target.startedMs || Date.now())) / 1000));
                resolvedStep = true;
              }
            }
            if (resolvedStep) this.#emitProgressEvents(live, true);
          }
          continue;
        }

        if (msg.type === "result") {
          live.lastStepCount = live.liveAssistant?.steps?.length || live.lastStepCount || 0;
          const editCount = Array.isArray(live.liveAssistant?.steps)
            ? live.liveAssistant.steps.filter((s) => s.kind === "edit").length : 0;
          live.lastTurnOutcome = { filesCount: editCount };
          live.running = false;
          live.activeStartedMs = 0;
          live.liveAssistant = null;
          live.liveUserPrompt = "";
          live.currentFocus = "";
          live.pendingPermissions.clear();
          const isErr = Boolean(msg.is_error || msg.subtype?.startsWith("error"));
          if (isErr) {
            live.stoppedMidTurn = true;
            live.stopReason = Array.isArray(msg.errors) && msg.errors[0] ? String(msg.errors[0]) : "Interrupted / error";
          }
          this.#emitTurnCompleted(live, isErr ? "stopped" : "completed");
        }
      }
    } catch (e) {
      live.stoppedMidTurn = true;
      live.stopReason = e?.message || "Claude stream ended";
    } finally {
      if (live.query === q) {
        const wasRunning = Boolean(live.running);
        live.query = null;
        live.promptQueue = null;
        live.running = false;
        live.activeStartedMs = 0;
        live.liveAssistant = null;
        live.currentFocus = "";
        live.pendingPermissions.clear();
        if (wasRunning) {
          this.#emitTurnCompleted(live, "stopped");
        }
      }
    }
  }

  #emitTurnCompleted(live, status = "completed") {
    if (!live || live._turnCompletedEmitted) return;
    live._turnCompletedEmitted = true;
    const meta = this.metaByRawId.get(live.rawId) || {};
    const outcome = live.lastTurnOutcome || {};
    const summary = status === "stopped"
      ? (live.stopReason || live.lastReplySnippet || "Stopped before finishing")
      : (live.lastReplySnippet || "");
    this.onEvent?.(buildTurnOutcomeEvent({
      convId: live.convId,
      status,
      title: meta.customTitle || meta.summary || meta.firstPrompt || "Claude Code",
      filesCount: outcome.filesCount || 0,
      summary,
    }));
    this.onEvent?.({ type: "transcript_dirty", convId: live.convId });
    this.onEvent?.({ type: "conversations_dirty", convId: live.convId });
    if (this.onTurnCompleted) {
      try {
        this.onTurnCompleted(live.convId, { status });
      } catch {}
    }
  }

  #recordRateLimit(info) {
    if (!info || typeof info !== "object") return;
    if (info.unifiedWindows && typeof info.unifiedWindows === "object") {
      for (const [winKey, winInfo] of Object.entries(info.unifiedWindows)) {
        if (winInfo && typeof winInfo === "object") {
          this.sdkRateLimits.set(winKey, { ...winInfo, rateLimitType: winKey });
        }
      }
    }
    const key = info.rateLimitType || "five_hour";
    if (!info.unifiedWindows || !info.unifiedWindows[key]) {
      this.sdkRateLimits.set(key, info);
    }
    this.lastRateObservedAt = Date.now();
    const list = Array.from(this.sdkRateLimits.values());
    writeUsageCapture("claude-code", { sdk_rate_limits: list }, this.usageDir || undefined).catch(() => {});
    if (this.onRateLimits) {
      try { this.onRateLimits(list, this.lastRateObservedAt); } catch {}
    }
  }

  getUsageSnapshot() {
    if (!this.sdkRateLimits.size || !this.lastRateObservedAt) return null;
    return claudeUsage({ sdk_rate_limits: Array.from(this.sdkRateLimits.values()) }, this.lastRateObservedAt);
  }

  async probeRateLimits({ force = false } = {}) {
    if (!this.isConfigured()) return null;
    if (!force && this.sdkRateLimits.size && (Date.now() - this.lastRateObservedAt) < 45_000) {
      return this.getUsageSnapshot();
    }
    if (this.#probePromise) return this.#probePromise;
    this.#probePromise = (async () => {
      const sdk = await this.loadSdk();
      const ac = new AbortController();
      const timer = setTimeout(() => ac.abort(), 12_000);
      let q = null;
      try {
        q = sdk.query({
          prompt: "ok",
          options: {
            cwd: os.homedir(),
            pathToClaudeCodeExecutable: this.executable,
            model: "haiku",
            maxTurns: 1,
            permissionMode: "dontAsk",
            persistSession: false,
            settingSources: [],
            tools: [],
            mcpServers: {},
            strictMcpConfig: true,
            abortController: ac,
          },
        });
        for await (const msg of q) {
          if (msg?.type === "rate_limit_event" && msg.rate_limit_info) {
            this.#recordRateLimit(msg.rate_limit_info);
            break;
          }
        }
        return this.getUsageSnapshot();
      } finally {
        clearTimeout(timer);
        ac.abort();
        try { q?.close(); } catch {}
        this.#probePromise = null;
      }
    })();
    return this.#probePromise;
  }

  async sendMessage(convId, { text = "", model = "", reasoningEffort = "", approvalMode = "", images = [], isNewSession = false } = {}) {
    if (!this.isConfigured()) throw new Error("Claude Code executable is not configured");
    const rawId = this.rawByConvId.get(convId) || (await this.resolveRawId(convId));
    if (!rawId) throw Object.assign(new Error("Claude conversation not found"), { statusCode: 404 });

    const live = this.ensureLiveSession(rawId);
    const safeModel = sanitizeClaudeCodeModel(model);
    await this.#ensureLiveQuery(live, { model: safeModel, reasoningEffort, approvalMode, isNewSession });

    if (this.annotations && (safeModel || reasoningEffort || approvalMode)) {
      this.annotations.update(convId, {
        ...(safeModel ? { model: safeModel } : {}),
        ...(reasoningEffort ? { effort: reasoningEffort } : {}),
        ...(approvalMode ? { approvalMode } : {}),
      });
    }

    const blocks = [];
    for (const imgPath of Array.isArray(images) ? images : []) {
      const mime = guessMime(imgPath);
      if (!mime || !fs.existsSync(imgPath)) continue;
      try {
        const st = fs.statSync(imgPath);
        if (st.size > 0 && st.size <= 4 * 1024 * 1024) {
          const data = fs.readFileSync(imgPath).toString("base64");
          blocks.push({ type: "image", source: { type: "base64", media_type: mime, data } });
        }
      } catch {}
    }
    if (String(text).trim()) {
      blocks.push({ type: "text", text: String(text) });
    }
    if (!blocks.length) throw new Error("Empty Claude message");

    const content = blocks.length === 1 && blocks[0].type === "text" ? blocks[0].text : blocks;
    live.running = true;
    live.activeStartedMs = Date.now();
    live.lastStepCount = 0;
    live.lastTool = "";
    live._turnCompletedEmitted = false;
    live.stoppedMidTurn = false;
    live.stopReason = "";
    live.liveUserPrompt = String(text || "");
    live.liveAssistant = this.#newLiveAssistantState();
    live.currentFocus = "Thinking…";
    live.updateTime = new Date().toISOString();
    this.externalStateByRawId.delete(rawId);

    live.promptQueue.push({
      type: "user",
      message: { role: "user", content },
      parent_tool_use_id: null,
      session_id: rawId,
    });
    this.#emitProgressEvents(live, true);
    return { ok: true };
  }

  async compactSession(convId) {
    await this.sendMessage(convId, { text: "/compact" });
    return { ok: true, command: "compact", dispatched: true };
  }

  async stopTurn(convId) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Claude conversation not found"), { statusCode: 404 });
    const live = this.ensureLiveSession(rawId);
    if (live.query) {
      await live.query.interrupt().catch(() => {});
    }
    for (const [, perm] of live.pendingPermissions.entries()) {
      perm.resolve({ behavior: "deny", message: "Interrupted by user", interrupt: true, toolUseID: perm.toolUseID });
    }
    live.pendingPermissions.clear();
    live.running = false;
    live.activeStartedMs = 0;
    live._turnCompletedEmitted = true;
    live.stoppedMidTurn = true;
    live.stopReason = "Stopped by user";
    live.currentFocus = "";
    live.liveAssistant = null;
    this.externalStateByRawId.delete(rawId);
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
    if (!rawId) throw Object.assign(new Error("Claude conversation not found"), { statusCode: 404 });
    const live = this.liveByRawId.get(rawId);
    if (!live) throw Object.assign(new Error("Claude session is not active"), { statusCode: 409 });
    const rec = live.pendingPermissions.get(String(requestId));
    if (!rec) throw Object.assign(new Error("Permission/question already resolved or expired"), { statusCode: 409 });
    live.pendingPermissions.delete(String(requestId));

    if (rec.kind === "question") {
      if (cancelled) {
        rec.resolve({ behavior: "deny", message: "User dismissed question", interrupt: false, toolUseID: rec.toolUseID });
      } else {
        const formatted = {};
        if (answers && typeof answers === "object") {
          for (const [k, v] of Object.entries(answers)) {
            const val = Array.isArray(v) ? v.map((x) => String(x ?? "").trim()).filter(Boolean).join(", ") : String(v ?? "").trim();
            if (val) formatted[k] = val;
          }
        }
        rec.resolve({
          behavior: "allow",
          updatedInput: { ...(rec.input || {}), answers: formatted },
          toolUseID: rec.toolUseID,
        });
      }
      live.currentFocus = cancelled ? "Question dismissed" : "Resuming with answer…";
      live.updateTime = new Date().toISOString();
      this.#emitProgressEvents(live, true);
      return { ok: true, resolvedPopup: true };
    }

    if (cancelled || optionId === "deny" || optionId === "reject_once") {
      rec.resolve({ behavior: "deny", message: "Denied by user", interrupt: false, toolUseID: rec.toolUseID });
      live.currentFocus = "Permission denied";
    } else {
      rec.resolve({
        behavior: "allow",
        ...(optionId === "allow_session" && Array.isArray(rec.suggestions) ? { updatedPermissions: rec.suggestions } : {}),
        toolUseID: rec.toolUseID,
      });
      live.currentFocus = "Resuming after approval…";
    }
    live.updateTime = new Date().toISOString();
    this.#emitProgressEvents(live, true);
    return { ok: true, resolvedPopup: true };
  }

  async renameSession(convId, title) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Claude conversation not found"), { statusCode: 404 });
    const clean = String(title || "").trim();
    const sdk = await this.loadSdk();
    if (clean) {
      await sdk.renameSession(rawId, clean);
      const meta = this.metaByRawId.get(rawId);
      if (meta) meta.customTitle = clean;
    }
    this.annotations?.update(convId, { title: clean });
    this.invalidateTranscript(rawId);
    this.listCache.clear();
    return { ok: true };
  }

  async setSessionConfig(convId, { model, effort, approvalMode } = {}) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Claude conversation not found"), { statusCode: 404 });
    const live = this.liveByRawId.get(rawId);
    const patch = {};
    if (typeof model === "string" && model.trim()) {
      const safe = sanitizeClaudeCodeModel(model);
      if (!safe) {
        throw Object.assign(new Error(`Model "${model.trim()}" is not a Claude Code model.`), { statusCode: 400 });
      }
      patch.model = safe;
      if (live) {
        live.model = patch.model;
        if (live.query) await live.query.setModel(patch.model).catch(() => {});
      }
    }
    if (typeof effort === "string") {
      patch.effort = effort.trim();
      if (live) {
        live.effort = patch.effort;
        if (live.query && patch.effort) await live.query.applyFlagSettings({ effortLevel: patch.effort }).catch(() => {});
      }
    }
    if (typeof approvalMode === "string" && approvalMode.trim()) {
      const norm = normalizeApprovalMode(approvalMode, approvalMode.trim());
      patch.approvalMode = norm;
      if (live) {
        live.approvalMode = norm;
        if (live.query) await live.query.setPermissionMode(approvalToClaude(norm)).catch(() => {});
        if (norm === "yolo") this.#autoApprovePendingApprovals(live);
      }
    }
    const saved = this.annotations?.update(convId, patch) || patch;
    this.invalidateTranscript(rawId);
    this.listCache.clear();
    return { ok: true, annotations: saved };
  }

  async setArchived(convId, archived) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Claude conversation not found"), { statusCode: 404 });
    const sdk = await this.loadSdk();
    if (archived && typeof sdk.archiveSession === "function") {
      await sdk.archiveSession(rawId).catch(() => {});
    } else if (!archived && typeof sdk.unarchiveSession === "function") {
      await sdk.unarchiveSession(rawId).catch(() => {});
    }
    this.annotations?.update(convId, { archived: Boolean(archived) });
    this.invalidateTranscript(rawId);
    this.listCache.clear();
    return { ok: true };
  }

  async deleteSession(convId) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Claude conversation not found"), { statusCode: 404 });
    const live = this.liveByRawId.get(rawId);
    if (live) {
      try { live.promptQueue?.close(); } catch {}
      try { live.abortController?.abort(); } catch {}
      try { live.query?.close(); } catch {}
      this.liveByRawId.delete(rawId);
    }
    const sdk = await this.loadSdk();
    await sdk.deleteSession(rawId);
    this.invalidateTranscript(rawId);
    this.listCache.clear();
    this.rawByConvId.delete(convId);
    this.metaByRawId.delete(rawId);
    this.usageByRawId.delete(rawId);
    this.annotations?.remove(convId);
    return { ok: true };
  }

  async forkSession(convId, { title = "" } = {}) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Claude conversation not found"), { statusCode: 404 });
    const sdk = await this.loadSdk();
    const res = await sdk.forkSession(rawId, ...(title ? [{ title: String(title).trim() }] : []));
    const forkedRawId = res?.sessionId;
    if (!forkedRawId) throw new Error("Claude forkSession did not return sessionId");
    const info = await sdk.getSessionInfo(forkedRawId).catch(() => ({ sessionId: forkedRawId, customTitle: title || "Forked session", lastModified: Date.now() }));
    const newConvId = this.registerSessionMeta(info || { sessionId: forkedRawId });
    return {
      conversationId: newConvId,
      conversation: this.serializeConversation(info || { sessionId: forkedRawId }),
    };
  }

  /**
   * Read tail/increment from a background task output file belonging to this Claude conversation.
   */
  async getTaskLog(convId, taskId, { offset = -1, maxBytes = 65536 } = {}) {
    const cleanId = String(taskId || "").trim();
    if (!cleanId) return readLogFileTail("", { taskId: cleanId, offset, maxBytes });
    let taskMap = this.taskLogFilesByConvId.get(convId);
    if (!taskMap || !taskMap.has(cleanId)) {
      await this.getTranscriptPayload(convId, { limit: 10 }).catch(() => null);
      taskMap = this.taskLogFilesByConvId.get(convId);
    }
    const rec = taskMap?.get(cleanId) || null;
    const rawId = this.rawByConvId.get(convId) || "";
    const live = rawId ? this.liveByRawId.get(rawId) : null;
    const ext = rawId ? this.externalStateByRawId.get(rawId) : null;
    const isConvRunning = Boolean(live?.running || ext?.working);
    const tail = rec?.outputFile
      ? readLogFileTail(rec.outputFile, { taskId: cleanId, offset, maxBytes, isRunning: isConvRunning && rec.status === "RUNNING" })
      : null;
    if (tail?.exists) return tail;
    const fallbackText = String(rec?.output || "");
    const fallbackBytes = Buffer.byteLength(fallbackText, "utf8");
    const content = offset >= 0 && offset <= fallbackBytes
      ? Buffer.from(fallbackText, "utf8").subarray(offset).toString("utf8")
      : fallbackText;
    return {
      ok: true,
      taskId: cleanId,
      exists: Boolean(fallbackText),
      sizeBytes: fallbackBytes,
      nextOffset: fallbackBytes,
      mtimeMs: 0,
      running: Boolean(isConvRunning && rec?.status === "RUNNING"),
      content,
    };
  }

  async getSubagents(convId) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) return [];
    const sdk = await this.loadSdk();
    if (typeof sdk.listSubagents !== "function") return [];
    const ids = await sdk.listSubagents(rawId).catch(() => []);
    return Array.isArray(ids)
      ? ids.map((id) => ({
          id: `${convId}:agent:${id}`,
          rawAgentId: id,
          role: `Agent ${id.slice(0, 8)}`,
          status: "Completed",
          derivedState: "idle",
          focus: "",
          stepCount: 0,
          updateTime: "",
        }))
      : [];
  }

  async getSubagentTranscript(convId, subagentId) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) throw Object.assign(new Error("Claude conversation not found"), { statusCode: 404 });
    const cleanAgentId = String(subagentId || "").includes(":agent:")
      ? String(subagentId).split(":agent:").pop()
      : String(subagentId || "");
    if (!cleanAgentId) throw Object.assign(new Error("Missing subagent id"), { statusCode: 400 });
    const sdk = await this.loadSdk();
    if (typeof sdk.getSubagentMessages !== "function") {
      throw Object.assign(new Error("Subagent transcript unavailable in this Claude SDK version"), { statusCode: 400 });
    }
    const msgs = await sdk.getSubagentMessages(rawId, cleanAgentId, { limit: 150 }).catch(() => []);
    const rich = claudeRichItems(Array.isArray(msgs) ? msgs : [], convId, this.#imagePool, { includeSidechain: true });
    rich.items.forEach((it, idx) => { it.stepIndex = idx; });
    return {
      id: `${convId}:agent:${cleanAgentId}`,
      rawAgentId: cleanAgentId,
      role: `Agent ${cleanAgentId.slice(0, 8)}`,
      status: "Completed",
      derivedState: "idle",
      items: rich.items,
      filesChanged: rich.filesChanged,
      artifacts: rich.artifacts,
    };
  }

  async getSupportedCommands(convId) {
    const rawId = convId ? await this.resolveRawId(convId).catch(() => "") : "";
    const live = rawId ? this.liveByRawId.get(rawId) : null;
    if (live?.query && typeof live.query.supportedCommands === "function") {
      try {
        const cmds = await Promise.race([
          live.query.supportedCommands(),
          new Promise((_, rej) => setTimeout(() => rej(new Error("timeout")), 1500)),
        ]);
        if (Array.isArray(cmds) && cmds.length) {
          live.supportedCommands = cmds;
          this.cachedSupportedCommands = cmds;
          return cmds;
        }
      } catch {}
    }
    if (Array.isArray(live?.supportedCommands) && live.supportedCommands.length) {
      return live.supportedCommands;
    }
    return Array.isArray(this.cachedSupportedCommands) ? this.cachedSupportedCommands : [];
  }

  async getWorkspaceRoot(convId) {
    const rawId = await this.resolveRawId(convId);
    if (!rawId) return "";
    const live = this.liveByRawId.get(rawId);
    if (live?.cwd) return live.cwd;
    const meta = this.metaByRawId.get(rawId);
    if (meta?.cwd) return meta.cwd;
    try {
      const sdk = await this.loadSdk();
      const info = await sdk.getSessionInfo(rawId);
      if (info) this.registerSessionMeta(info);
      return info?.cwd || "";
    } catch {
      return "";
    }
  }

  listKnownWorkspaces() {
    const counts = new Map();
    for (const meta of this.metaByRawId.values()) {
      const cwd = meta?.cwd;
      if (!cwd) continue;
      const cur = counts.get(cwd) || { path: cwd, name: path.basename(cwd), provider: "claude", sessionCount: 0, branch: "" };
      cur.sessionCount++;
      if (!cur.branch && meta.gitBranch) cur.branch = meta.gitBranch;
      counts.set(cwd, cur);
    }
    return Array.from(counts.values());
  }

  async search(query, limit = 20) {
    const q = String(query || "").trim().toLowerCase();
    if (!q) return [];
    const { rows } = await this.listSessions({ limit: 80 });
    const hits = [];
    for (const row of rows) {
      const hay = `${row.annotations.title} ${row.state.summary} ${row.cwd}`.toLowerCase();
      if (!hay.includes(q)) continue;
      hits.push({
        ...row,
        matchSource: row.annotations.title.toLowerCase().includes(q) ? "title" : "prompt",
        matchSnippet: row.telemetry.lastReplySnippet || row.state.summary || row.cwd,
      });
      if (hits.length >= limit) break;
    }
    return hits;
  }
}
