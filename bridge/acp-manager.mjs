import { spawn, execFile } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import { normalizeApprovalMode } from "./provider-settings.mjs";
import { buildTurnOutcomeEvent, stringifyCompact as sharedStringifyCompact } from "./shared-utils.mjs";

function approvalToAcpMode(mode) {
  const m = normalizeApprovalMode(mode, "ask");
  if (m === "yolo" || m === "auto") return "auto";
  if (m === "plan") return "plan";
  return "default";
}

function normalizeAcpEffort(raw) {
  const e = String(raw || "").trim().toLowerCase();
  if (e === "max") return "xhigh";
  if (e === "low" || e === "medium" || e === "high" || e === "xhigh") return e;
  return "";
}

const HOME = os.homedir();
const DEFAULT_ACP_STORE_FILE = path.join(HOME, ".cybr-remote", "acp-sessions.json");

function resolveAgyBinary() {
  const candidates = [
    process.env.AGY_BIN || "",
    path.join(process.env.LOCALAPPDATA || path.join(HOME, "AppData", "Local"), "agy", "bin", "agy.exe"),
    path.join(HOME, ".local", "bin", "agy"),
  ].filter(Boolean);
  for (const c of candidates) {
    try {
      if (fs.existsSync(c)) return c;
    } catch {}
  }
  return process.platform === "win32" ? "agy.exe" : "agy";
}

function mapAcpKind(rawKind, title = "") {
  const k = String(rawKind || "").toLowerCase();
  const t = String(title || "").toLowerCase();
  if (t.includes("browser") || k === "fetch") return "browser";
  if (k === "read") return "read";
  if (k === "edit" || k === "delete" || k === "move") return "edit";
  if (k === "search") return "search";
  if (k === "execute") return "command";
  if (k === "think") return "tool";
  return "tool";
}

function mapAcpStepStatus(rawStatus) {
  const s = String(rawStatus || "").toLowerCase();
  if (s === "completed") return "DONE";
  if (s === "failed" || s === "cancelled" || s === "canceled") return "STOPPED";
  if (s === "waiting" || s === "pending") return "WAITING";
  return "RUNNING";
}

function formatAcpStepLabel(kind, status, title) {
  if (kind === "browser") return status === "DONE" ? "Used browser" : "Using browser";
  if (kind === "read") return "Read";
  if (kind === "edit") return "Edited";
  if (kind === "search") return "Searched";
  if (kind === "command") return status === "RUNNING" ? "Running command" : "Ran";
  return title ? String(title).slice(0, 32) : "Step";
}

const stringifyCompact = (obj, maxLen = 3500) => sharedStringifyCompact(obj, maxLen, "\n…(truncated)");

export class AcpManager {
  #saveTimer = null;

  constructor({ onEvent = null, agyPath = "", storePath = DEFAULT_ACP_STORE_FILE } = {}) {
    this.onEvent = onEvent;
    this.agyPath = agyPath || resolveAgyBinary();
    this.storePath = storePath ? String(storePath) : "";
    this.child = null;
    this.buffer = "";
    this.nextRpcId = 1;
    this.pendingRpc = new Map();
    this.initialized = false;
    this.initPromise = null;
    this.lastError = "";
    this.sessions = new Map(); // convId ("acp:<sid>") -> SessionRecord
    this.byRawSid = new Map(); // rawSid -> convId
    this.lastListEmitMs = 0;
    this.cliUsageEvents = [];
    this.availableModels = [];
    this.modelsFetchedAt = 0;
    this.#loadStore();
  }

  #sanitizePersistedItems(items) {
    if (!Array.isArray(items)) return [];
    return items.slice(-120).map((it, idx) => ({
      stepIndex: typeof it.stepIndex === "number" ? it.stepIndex : idx,
      kind: it.kind === "user" ? "user" : "assistant",
      timestamp: it.timestamp || new Date().toISOString(),
      model: String(it.model || ""),
      text: String(it.text || ""),
      isLive: false,
      wasStopped: Boolean(it.wasStopped),
      activity: it.activity ? {
        durationSec: Number(it.activity.durationSec || 0),
        exploredCount: Number(it.activity.exploredCount || 0),
        thoughts: Array.isArray(it.activity.thoughts) ? [...it.activity.thoughts] : [],
        steps: Array.isArray(it.activity.steps) ? it.activity.steps.map((s) => ({
          ...s,
          status: s.status === "RUNNING" || s.status === "WAITING" ? "STOPPED" : s.status,
        })) : [],
      } : null,
      filesChanged: Array.isArray(it.filesChanged) ? [...it.filesChanged] : [],
      artifacts: Array.isArray(it.artifacts) ? [...it.artifacts] : [],
      media: Array.isArray(it.media) ? [...it.media] : [],
    }));
  }

  #loadStore() {
    if (!this.storePath) return;
    try {
      if (!fs.existsSync(this.storePath)) return;
      const parsed = JSON.parse(fs.readFileSync(this.storePath, "utf8"));
      const list = Array.isArray(parsed?.sessions) ? parsed.sessions : [];
      for (const raw of list) {
        if (!raw || !raw.rawSid) continue;
        const rawSid = String(raw.rawSid);
        const id = String(raw.id || `acp:${rawSid}`);
        const wasRunning = raw.runState === "RUN_STATE_RUNNING" || raw.runState === "RUN_STATE_CANCELLING";
        const items = this.#sanitizePersistedItems(raw.items);
        const sess = {
          id,
          rawSid,
          source: "acp",
          cwd: String(raw.cwd || path.join(HOME, ".gemini", "antigravity", "scratch")),
          projectId: String(raw.projectId || "outside-of-project"),
          title: String(raw.title || "ACP Session"),
          summary: String(raw.summary || ""),
          createTime: String(raw.createTime || new Date().toISOString()),
          updateTime: String(raw.updateTime || raw.createTime || new Date().toISOString()),
          pinned: Boolean(raw.pinned),
          starred: Boolean(raw.starred),
          archived: Boolean(raw.archived),
          runState: "RUN_STATE_IDLE",
          activeModel: String(raw.activeModel || "agy-acp"),
          effort: normalizeAcpEffort(raw.effort),
          approvalMode: normalizeApprovalMode(raw.approvalMode, "ask"),
          currentFocus: "",
          lastReplySnippet: String(raw.lastReplySnippet || ""),
          stoppedMidTurn: Boolean(raw.stoppedMidTurn || wasRunning),
          stopReason: wasRunning ? "Bridge restarted mid-turn" : String(raw.stopReason || ""),
          hasCompletedTurn: Boolean(raw.hasCompletedTurn || items.some((i) => i.kind === "assistant" && !i.wasStopped)),
          activeSteps: [],
          pendingPermissions: new Map(),
          referencedPaths: Array.isArray(raw.referencedPaths) ? raw.referencedPaths.filter((p) => typeof p === "string").slice(0, 120) : [],
          filesChanged: Array.isArray(raw.filesChanged) ? raw.filesChanged.filter((f) => f && f.path).slice(0, 120) : [],
          items,
          loadedInChild: false,
          _suppressReplayUpdates: false,
          context: {
            activeModel: String(raw.context?.activeModel || raw.activeModel || "agy-acp"),
            contextUsedTokens: Number(raw.context?.contextUsedTokens || 0),
            contextLimitTokens: Number(raw.context?.contextLimitTokens || 1048576),
            contextPct: Number(raw.context?.contextPct || 0),
            inputTokens: Number(raw.context?.inputTokens || 0),
            cacheReadTokens: Number(raw.context?.cacheReadTokens || 0),
            outputTokens: Number(raw.context?.outputTokens || 0),
            cumulativeInputTokens: Number(raw.context?.cumulativeInputTokens || 0),
            cumulativeOutputTokens: Number(raw.context?.cumulativeOutputTokens || 0),
            cumulativeCacheTokens: Number(raw.context?.cumulativeCacheTokens || 0),
            userPromptTokens: Number(raw.context?.userPromptTokens || 0),
            toolPayloadTokens: Number(raw.context?.toolPayloadTokens || 0),
            turnCount: Number(raw.context?.turnCount || 0),
            totalDurationSec: Number(raw.context?.totalDurationSec || 0),
          },
        };
        this.sessions.set(id, sess);
        this.byRawSid.set(rawSid, id);
      }
      if (Array.isArray(parsed?.availableModels) && parsed.availableModels.length > 0) {
        this.availableModels = parsed.availableModels;
      }
    } catch {}
  }

  saveNow() {
    if (!this.storePath) return;
    if (this.#saveTimer) {
      clearTimeout(this.#saveTimer);
      this.#saveTimer = null;
    }
    try {
      const dir = path.dirname(this.storePath);
      fs.mkdirSync(dir, { recursive: true });
      const sessions = Array.from(this.sessions.values())
        .sort((a, b) => String(b.updateTime || "").localeCompare(String(a.updateTime || "")))
        .slice(0, 80)
        .map((s) => ({
          id: s.id,
          rawSid: s.rawSid,
          cwd: s.cwd,
          projectId: s.projectId,
          title: s.title,
          summary: s.summary,
          createTime: s.createTime,
          updateTime: s.updateTime,
          pinned: Boolean(s.pinned),
          starred: Boolean(s.starred),
          archived: Boolean(s.archived),
          runState: s.runState,
          activeModel: s.activeModel,
          effort: s.effort || "",
          approvalMode: s.approvalMode || "ask",
          lastReplySnippet: s.lastReplySnippet,
          stoppedMidTurn: Boolean(s.stoppedMidTurn),
          stopReason: s.stopReason,
          hasCompletedTurn: Boolean(s.hasCompletedTurn),
          referencedPaths: Array.isArray(s.referencedPaths) ? s.referencedPaths.slice(0, 120) : [],
          filesChanged: Array.isArray(s.filesChanged) ? s.filesChanged.slice(0, 120) : [],
          items: this.#sanitizePersistedItems(s.items),
          context: { ...s.context },
        }));
      const tmp = `${this.storePath}.${process.pid}.${Date.now()}.tmp`;
      fs.writeFileSync(tmp, JSON.stringify({ version: 1, availableModels: this.availableModels, sessions }, null, 2), "utf8");
      fs.renameSync(tmp, this.storePath);
    } catch {}
  }

  #scheduleSave(delayMs = 150) {
    if (!this.storePath) return;
    if (this.#saveTimer) return;
    this.#saveTimer = setTimeout(() => {
      this.#saveTimer = null;
      this.saveNow();
    }, delayMs);
    if (typeof this.#saveTimer.unref === "function") this.#saveTimer.unref();
  }

  async ensureSessionLoaded(sess) {
    if (!sess) return;
    await this.ensureInitialized();
    if (sess.loadedInChild) return;
    const hadItems = Array.isArray(sess.items) && sess.items.length > 0;
    sess._suppressReplayUpdates = hadItems;
    try {
      const loadRes = await this.sendRequest("session/load", {
        sessionId: sess.rawSid,
        cwd: sess.cwd && fs.existsSync(sess.cwd) ? sess.cwd : path.join(HOME, ".gemini", "antigravity", "scratch"),
        mcpServers: [],
      }, 15000);
      sess.loadedInChild = true;
      const avail = loadRes?.models && Array.isArray(loadRes.models.availableModels) ? loadRes.models.availableModels : [];
      if (avail.length > 0) {
        this.availableModels = avail;
        this.modelsFetchedAt = Date.now();
      }
      const wantModel = String(sess.activeModel || "").trim();
      const loadedModel = String(loadRes?.models?.currentModelId || "").trim();
      if (wantModel && wantModel !== "agy-acp" && wantModel.toLowerCase() !== loadedModel.toLowerCase()) {
        await this.sendRequest("session/set_model", { sessionId: sess.rawSid, modelId: wantModel }, 8000).catch(() => {});
      }
      await this.#applySessionRuntimeConfig(sess, {
        effort: sess.effort || "",
        approvalMode: sess.approvalMode && sess.approvalMode !== "ask" ? sess.approvalMode : "",
      });
    } finally {
      sess._suppressReplayUpdates = false;
    }
  }

  async #applySessionRuntimeConfig(sess, { effort = "", approvalMode = "" } = {}) {
    if (!sess || !sess.loadedInChild) return;
    const normAppr = normalizeApprovalMode(approvalMode);
    if (normAppr) {
      await this.sendRequest("session/set_mode", {
        sessionId: sess.rawSid,
        modeId: approvalToAcpMode(normAppr),
      }, 8000).catch(() => {});
    }
    const normEff = normalizeAcpEffort(effort);
    if (normEff) {
      await this.sendRequest("session/set_config_option", {
        sessionId: sess.rawSid,
        configId: "thought_level",
        value: normEff,
      }, 8000).catch(() => {});
    }
  }

  #trackReferencedPath(sess, rawPath) {
    const p = String(rawPath || "").trim();
    if (!p) return "";
    if (!Array.isArray(sess.referencedPaths)) sess.referencedPaths = [];
    if (!sess.referencedPaths.includes(p)) {
      if (sess.referencedPaths.length >= 120) sess.referencedPaths.shift();
      sess.referencedPaths.push(p);
    }
    return p;
  }

  #recordStepFilesAndDiffs(sess, turn, st, upd) {
    const candPaths = [];
    if (Array.isArray(upd.locations)) {
      for (const loc of upd.locations) {
        if (loc?.path) candPaths.push(String(loc.path));
      }
    }
    if (upd.rawInput && typeof upd.rawInput === "object") {
      for (const k of ["path", "file_path", "target_file", "TargetFile", "AbsolutePath", "TargetDir", "SearchPath"]) {
        if (typeof upd.rawInput[k] === "string" && upd.rawInput[k].trim()) {
          candPaths.push(upd.rawInput[k].trim());
        }
      }
    }
    for (const cp of candPaths) {
      this.#trackReferencedPath(sess, cp);
      if (!st.filePath) {
        st.filePath = cp;
        st.fileName = path.basename(cp);
      }
    }

    if (Array.isArray(upd.content)) {
      const textParts = [];
      for (const c of upd.content) {
        if (c && c.type === "content" && c.content && typeof c.content.text === "string") {
          textParts.push(c.content.text);
        } else if (c && c.type === "diff" && c.path) {
          const dp = this.#trackReferencedPath(sess, String(c.path));
          st.filePath = dp;
          st.fileName = path.basename(dp);
          st.kind = "edit";
          const oldLines = typeof c.oldText === "string" && c.oldText.length ? c.oldText.split(/\r?\n/) : [];
          const newLines = typeof c.newText === "string" && c.newText.length ? c.newText.split(/\r?\n/) : [];
          const added = newLines.length;
          const removed = oldLines.length;
          st.addedLines = added;
          st.removedLines = removed;
          if (typeof c.newText === "string" || typeof c.oldText === "string") {
            const snippetLines = [];
            for (const l of oldLines.slice(0, 6)) snippetLines.push(`- ${l}`);
            for (const l of newLines.slice(0, 12)) snippetLines.push(`+ ${l}`);
            st.diffSnippet = snippetLines.join("\n").slice(0, 1600);
          }
          if (!Array.isArray(sess.filesChanged)) sess.filesChanged = [];
          const existing = sess.filesChanged.find((f) => f.path === dp);
          if (existing) {
            existing.addedLines = Math.max(Number(existing.addedLines || 0), added);
            existing.removedLines = Math.max(Number(existing.removedLines || 0), removed);
          } else {
            sess.filesChanged.push({ path: dp, name: path.basename(dp), addedLines: added, removedLines: removed });
          }
          if (!Array.isArray(turn.filesChanged)) turn.filesChanged = [];
          if (!turn.filesChanged.some((f) => f.path === dp)) {
            turn.filesChanged.push({ path: dp, name: path.basename(dp), addedLines: added, removedLines: removed });
          }
        }
      }
      if (textParts.length) {
        st.output = textParts.join("\n").slice(0, 3500);
      }
    }
  }

  #buildTurnOutcome(sess, status) {
    const files = Array.isArray(sess.filesChanged) ? sess.filesChanged : [];
    let addedLines = 0, removedLines = 0;
    for (const f of files) {
      addedLines += Number(f.addedLines || 0);
      removedLines += Number(f.removedLines || 0);
    }
    const summary = status === "stopped"
      ? (sess.stopReason || sess.lastReplySnippet || "Stopped before finishing")
      : (sess.lastReplySnippet || "");
    return buildTurnOutcomeEvent({
      convId: sess.id,
      status,
      title: sess.title || "ACP Session",
      filesCount: files.length,
      addedLines,
      removedLines,
      summary,
    });
  }

  #emitProgress(sess, immediateList = false, throttleMs = 850) {
    if (!sess) return;
    this.onEvent?.({ type: "transcript_dirty", convId: sess.id });
    const now = Date.now();
    if (immediateList || now - (this.lastListEmitMs || 0) >= throttleMs) {
      this.lastListEmitMs = now;
      this.onEvent?.({ type: "conversations_dirty", convId: sess.id });
    }
  }

  async discoverAvailableModels({ forceRefresh = false } = {}) {
    if (!this.isInstalled()) return [];
    if (!forceRefresh && this.availableModels.length > 0 && (Date.now() - this.modelsFetchedAt) < 300_000) {
      return this.availableModels;
    }
    try {
      await this.ensureInitialized();
      const scratchDir = path.join(HOME, ".gemini", "antigravity", "scratch");
      const cwd = fs.existsSync(scratchDir) ? scratchDir : HOME;
      const res = await this.sendRequest("session/new", { cwd, mcpServers: [] }, 10000);
      const list = Array.isArray(res?.models?.availableModels) ? res.models.availableModels : [];
      if (list.length > 0) {
        this.availableModels = list;
        this.modelsFetchedAt = Date.now();
      }
    } catch {}
    return this.availableModels;
  }

  isInstalled() {
    if (path.isAbsolute(this.agyPath)) return fs.existsSync(this.agyPath);
    return true;
  }

  getStatusSummary() {
    return {
      agyInstalled: this.isInstalled(),
      agyReady: this.isInstalled() && !this.lastError,
      agyPath: this.agyPath,
      acpActiveCount: Array.from(this.sessions.values()).filter((s) => s.runState === "RUN_STATE_RUNNING").length,
      acpSessionCount: this.sessions.size,
      lastError: this.lastError,
    };
  }

  async ensureInitialized() {
    if (!this.isInstalled()) {
      throw new Error("Official agy CLI not installed");
    }
    if (this.initialized && this.child && !this.child.killed) {
      return;
    }
    if (this.initPromise) {
      return this.initPromise;
    }
    this.initPromise = (async () => {
      try {
        await this.spawnChild();
        await this.sendRequest("initialize", {
          protocolVersion: 1,
          clientInfo: { name: "antigravity-remote-android", version: "3.2.0" },
          clientCapabilities: {},
        }, 20000);
        this.initialized = true;
        this.lastError = "";
      } catch (err) {
        this.lastError = err && err.message ? err.message : String(err);
        throw err;
      } finally {
        this.initPromise = null;
      }
    })();
    return this.initPromise;
  }

  spawnChild() {
    if (this.child && !this.child.killed) return Promise.resolve();
    return new Promise((resolve, reject) => {
      this.buffer = "";
      const p = spawn(this.agyPath, ["acp", "--stdio"], {
        stdio: ["pipe", "pipe", "pipe"],
        windowsHide: true,
      });
      this.child = p;

      p.stdout.on("data", (chunk) => {
        this.buffer += chunk.toString("utf8");
        let nl;
        while ((nl = this.buffer.indexOf("\n")) !== -1) {
          const line = this.buffer.slice(0, nl).trim();
          this.buffer = this.buffer.slice(nl + 1);
          if (!line) continue;
          try {
            const msg = JSON.parse(line);
            this.handleIncomingMessage(msg);
          } catch {}
        }
      });

      p.stderr.on("data", (chunk) => {
        const t = chunk.toString("utf8").trim();
        if (t && /sign\s*in|login|auth|unauthorized/i.test(t)) {
          this.lastError = "Run 'agy' once on PC to sign in.";
        }
      });

      p.on("error", (err) => {
        this.initialized = false;
        this.child = null;
        this.lastError = err.message || String(err);
        for (const [, pnd] of this.pendingRpc) {
          clearTimeout(pnd.timer);
          pnd.reject(err);
        }
        this.pendingRpc.clear();
        reject(err);
      });

      p.on("exit", (code) => {
        this.initialized = false;
        this.child = null;
        const exitErr = new Error(`agy acp exited with code ${code}`);
        for (const [, pnd] of this.pendingRpc) {
          clearTimeout(pnd.timer);
          pnd.reject(exitErr);
        }
        this.pendingRpc.clear();
        let anyStopped = false;
        for (const sess of this.sessions.values()) {
          sess.loadedInChild = false;
          if (sess.runState === "RUN_STATE_RUNNING" || sess.runState === "RUN_STATE_CANCELLING") {
            sess.runState = "RUN_STATE_IDLE";
            sess.stoppedMidTurn = true;
            sess.stopReason = `ACP process exited (${code})`;
            anyStopped = true;
            const last = sess.items[sess.items.length - 1];
            if (last && last.kind === "assistant" && last.isLive) {
              last.isLive = false;
              last.wasStopped = true;
            }
          }
        }
        if (anyStopped) this.#scheduleSave(50);
      });

      resolve();
    });
  }

  sendRaw(obj) {
    if (!this.child || !this.child.stdin || this.child.stdin.destroyed) {
      throw new Error("ACP process is not running");
    }
    this.child.stdin.write(JSON.stringify(obj) + "\n");
  }

  sendRequest(method, params, timeoutMs = 120000) {
    const id = this.nextRpcId++;
    return new Promise((resolve, reject) => {
      const timer = timeoutMs > 0
        ? setTimeout(() => {
            this.pendingRpc.delete(id);
            reject(new Error(`ACP ${method} timed out`));
          }, timeoutMs)
        : null;
      this.pendingRpc.set(id, { resolve, reject, timer });
      try {
        this.sendRaw({ jsonrpc: "2.0", id, method, params });
      } catch (err) {
        if (timer) clearTimeout(timer);
        this.pendingRpc.delete(id);
        reject(err);
      }
    });
  }

  handleIncomingMessage(msg) {
    if (!msg || typeof msg !== "object") return;

    // Response to our outbound request
    if (msg.id !== undefined && msg.method === undefined) {
      const pnd = this.pendingRpc.get(msg.id);
      if (pnd) {
        if (pnd.timer) clearTimeout(pnd.timer);
        this.pendingRpc.delete(msg.id);
        if (msg.error) {
          pnd.reject(new Error(msg.error.message || JSON.stringify(msg.error)));
        } else {
          pnd.resolve(msg.result || {});
        }
      }
      return;
    }

    // Incoming notification from agy acp
    if (msg.method === "session/update" && msg.params) {
      this.handleSessionUpdate(msg.params);
      return;
    }

    // Incoming bidirectional request from agy acp (e.g., session/request_permission)
    if (msg.id !== undefined && msg.method) {
      this.handleServerRequest(msg);
    }
  }

  handleServerRequest(msg) {
    const method = String(msg.method || "");
    const params = msg.params || {};
    const sid = params.sessionId || "";
    const convId = this.byRawSid.get(sid);
    const sess = convId ? this.sessions.get(convId) : null;

    if ((method === "session/request_permission" || method.includes("permission") || method.includes("request_user_input")) && sess) {
      const tc = params.toolCall || {};
      const requestId = String(msg.id);
      const rawQuestions = Array.isArray(params.questions) ? params.questions : [];
      const questions = rawQuestions.map((q) => ({
        id: String(q?.id || q?.question || ""),
        header: String(q?.header || ""),
        question: String(q?.question || ""),
        isMultiSelect: Boolean(q?.isMultiSelect ?? q?.multiSelect),
        isOther: q?.isOther !== undefined ? Boolean(q.isOther) : true,
        isSecret: Boolean(q?.isSecret),
        options: Array.isArray(q?.options)
          ? q.options.map((o) => (typeof o === "string"
              ? { label: o, description: "" }
              : { label: String(o?.label || o?.text || o?.name || ""), description: String(o?.description || "") })).filter((o) => o.label)
          : [],
      })).filter((q) => q.question);
      const rawOptions = Array.isArray(params.options) ? params.options : [];
      const options = rawOptions.map((o) => ({
        optionId: String(o.optionId || o.id || ""),
        name: String(o.name || o.label || o.optionId || "Allow"),
        kind: String(o.kind || ""),
      })).filter((o) => o.optionId);
      if (!questions.length && !options.length) {
        options.push(
          { optionId: "allow_once", name: "Allow once", kind: "allow_once" },
          { optionId: "reject_once", name: "Deny", kind: "reject_once" }
        );
      }
      const isQuestion = questions.length > 0;
      const title = String(tc.title || params.title || (isQuestion ? (questions[0]?.header || "Input requested") : "Tool Permission Requested"));
      const toolName = String(tc.kind || params.toolName || (isQuestion ? "ask_question" : "tool"));
      const description = String(
        params.description
        || (isQuestion ? questions[0]?.question : "")
        || (tc.rawInput ? stringifyCompact(tc.rawInput, 500) : "")
        || ""
      );
      if (!isQuestion && normalizeApprovalMode(sess.approvalMode) === "yolo") {
        const allowOpt = options.find((o) => o.kind === "allow_always" || o.optionId === "allow_always")
          || options.find((o) => o.kind === "allow_once" || o.optionId === "allow_once")
          || options.find((o) => !String(o.kind || "").startsWith("reject"))
          || options[0];
        if (allowOpt) {
          try {
            this.sendRaw({
              jsonrpc: "2.0",
              id: msg.id,
              result: { outcome: { outcome: "selected", optionId: allowOpt.optionId } },
            });
            sess.currentFocus = `YOLO auto-approved: ${title}`;
            sess.updateTime = new Date().toISOString();
            this.#emitProgress(sess, false);
            return;
          } catch {}
        }
      }
      sess.pendingPermissions.set(requestId, {
        requestId,
        rawId: msg.id,
        kind: isQuestion ? "question" : "approval",
        title,
        toolName,
        description,
        questions,
        options,
      });
      sess.currentFocus = `${isQuestion ? "Question" : "Approval needed"}: ${title}`;
      sess.updateTime = new Date().toISOString();
      this.onEvent?.({ type: "permission_request", convId: sess.id, kind: isQuestion ? "question" : "approval", title });
      this.#emitProgress(sess, true);
      return;
    }

    // Unknown server request: return JSON-RPC method not found cleanly so server doesn't hang
    try {
      this.sendRaw({
        jsonrpc: "2.0",
        id: msg.id,
        error: { code: -32601, message: `Unsupported client method: ${method}` },
      });
    } catch {}
  }

  resolvePermission(convId, requestId, { optionId, cancelled, answers = null } = {}) {
    const sess = this.sessions.get(convId);
    if (!sess) throw Object.assign(new Error("ACP session not found"), { statusCode: 404 });
    const rec = sess.pendingPermissions.get(String(requestId));
    if (!rec) throw Object.assign(new Error("Permission request already resolved or expired"), { statusCode: 409 });
    sess.pendingPermissions.delete(String(requestId));

    let result;
    if (rec.kind === "question") {
      const formatted = {};
      if (!cancelled && answers && typeof answers === "object") {
        for (const [k, v] of Object.entries(answers)) {
          formatted[k] = Array.isArray(v) ? v.map((x) => String(x ?? "").trim()).filter(Boolean) : [String(v ?? "").trim()].filter(Boolean);
        }
      }
      result = cancelled
        ? { outcome: "cancelled", answers: {} }
        : { outcome: "selected", ...(optionId ? { optionId: String(optionId) } : {}), answers: formatted };
    } else {
      const outcome = cancelled || !optionId
        ? { outcome: "cancelled" }
        : { outcome: "selected", optionId: String(optionId) };
      result = { outcome };
    }

    this.sendRaw({
      jsonrpc: "2.0",
      id: rec.rawId,
      result,
    });
    sess.currentFocus = cancelled ? "Request cancelled" : "Resuming after response…";
    sess.updateTime = new Date().toISOString();
    this.#emitProgress(sess, true);
    return { ok: true, resolvedPopup: true };
  }

  ensureLiveAssistantTurn(sess) {
    const last = sess.items[sess.items.length - 1];
    if (last && last.kind === "assistant" && last.isLive) return last;
    const item = {
      stepIndex: sess.items.length,
      kind: "assistant",
      timestamp: new Date().toISOString(),
      model: sess.activeModel || "acp",
      text: "",
      isLive: true,
      wasStopped: false,
      activity: {
        durationSec: 0,
        exploredCount: 0,
        thoughts: [],
        steps: [],
      },
      _startMs: Date.now(),
      _stepsById: new Map(),
      filesChanged: [],
      artifacts: [],
      media: [],
    };
    sess.items.push(item);
    return item;
  }

  handleSessionUpdate(params) {
    const sid = params.sessionId;
    const convId = this.byRawSid.get(sid);
    const sess = convId ? this.sessions.get(convId) : null;
    const upd = params.update;
    if (!sess || !upd || sess._suppressReplayUpdates) return;

    const kind = upd.sessionUpdate;
    sess.updateTime = new Date().toISOString();

    if (kind === "session_info_update" && upd.title) {
      sess.title = String(upd.title);
      this.#emitProgress(sess, true);
      this.#scheduleSave();
      return;
    }
    if (kind === "usage_update") {
      if (typeof upd.used === "number") sess.context.contextUsedTokens = upd.used;
      if (typeof upd.size === "number" && upd.size > 0) sess.context.contextLimitTokens = upd.size;
      if (sess.context.contextLimitTokens > 0) {
        sess.context.contextPct = Math.min(
          100,
          Math.round((sess.context.contextUsedTokens / sess.context.contextLimitTokens) * 1000) / 10
        );
      }
      this.#emitProgress(sess, false);
      return;
    }
    if (kind === "plan" && Array.isArray(upd.entries)) {
      sess.activeSteps = upd.entries.map((e) => ({
        title: String(e.content || e.title || ""),
        status: String(e.status || "pending"),
      }));
      this.#emitProgress(sess, false);
      return;
    }

    const turn = this.ensureLiveAssistantTurn(sess);
    turn.activity.durationSec = Math.max(1, Math.round((Date.now() - turn._startMs) / 1000));

    if (kind === "agent_message_chunk") {
      const text = upd.content && typeof upd.content.text === "string"
        ? upd.content.text
        : (typeof upd.text === "string" ? upd.text : "");
      if (text) {
        turn.text += text;
        sess.lastReplySnippet = turn.text.replace(/\s+/g, " ").trim().slice(0, 180);
        this.#emitProgress(sess, false);
        this.#scheduleSave(600);
      }
      return;
    }

    if (kind === "agent_thought_chunk") {
      const text = upd.content && typeof upd.content.text === "string"
        ? upd.content.text
        : (typeof upd.text === "string" ? upd.text : "");
      if (text) {
        if (!turn.activity.thoughts.length) turn.activity.thoughts.push("");
        turn.activity.thoughts[0] += text;
        this.#emitProgress(sess, false);
      }
      return;
    }

    if (kind === "tool_call" || kind === "tool_call_update") {
      const tcId = String(upd.toolCallId || `tc_${turn.activity.steps.length}`);
      let st = turn._stepsById.get(tcId);
      const mappedKind = upd.kind ? mapAcpKind(upd.kind, upd.title) : (st ? st.kind : "tool");
      const mappedStatus = upd.status ? mapAcpStepStatus(upd.status) : (st ? st.status : "RUNNING");
      const title = upd.title ? String(upd.title) : (st ? st.summary : "Step");
      const label = formatAcpStepLabel(mappedKind, mappedStatus, title);

      if (!st) {
        st = {
          name: tcId,
          kind: mappedKind,
          label,
          summary: title,
          filePath: "",
          fileName: "",
          isReadOnly: mappedKind === "read" || mappedKind === "search",
          isDaemon: false,
          addedLines: 0,
          removedLines: 0,
          diffSnippet: "",
          args: stringifyCompact(upd.rawInput),
          output: stringifyCompact(upd.rawOutput),
          status: mappedStatus,
          subagentConvId: "",
          questions: [],
          media: [],
        };
        turn._stepsById.set(tcId, st);
        turn.activity.steps.push(st);
        if (st.isReadOnly) turn.activity.exploredCount++;
      } else {
        if (upd.kind) st.kind = mappedKind;
        if (upd.status) st.status = mappedStatus;
        if (upd.title) st.summary = title;
        st.label = formatAcpStepLabel(st.kind, st.status, st.summary);
        if (upd.rawInput !== undefined) st.args = stringifyCompact(upd.rawInput);
        if (upd.rawOutput !== undefined) st.output = stringifyCompact(upd.rawOutput);
      }

      this.#recordStepFilesAndDiffs(sess, turn, st, upd);
      sess.currentFocus = `${st.label}${st.summary && st.summary !== st.label ? " · " + st.summary : ""}`;
    }
    this.#emitProgress(sess, kind === "session_info_update");
  }

  async createSession({ cwd, title, prompt, model, effort = "", approvalMode = "" }) {
    await this.ensureInitialized();
    const resolvedCwd = cwd && fs.existsSync(cwd) ? cwd : path.join(HOME, ".gemini", "antigravity", "scratch");
    const created = await this.sendRequest("session/new", {
      cwd: resolvedCwd,
      mcpServers: [],
    }, 30000);

    const rawSid = created.sessionId;
    if (!rawSid) throw new Error("ACP session/new did not return sessionId");

    const available = created.models && Array.isArray(created.models.availableModels)
      ? created.models.availableModels
      : [];
    if (available.length > 0) {
      this.availableModels = available;
      this.modelsFetchedAt = Date.now();
    }
    const chosenModel = this.pickModelId(model, available);
    if (chosenModel) {
      try {
        await this.sendRequest("session/set_model", { sessionId: rawSid, modelId: chosenModel }, 8000);
      } catch {}
    }
    const normAppr = normalizeApprovalMode(approvalMode, "ask");
    const normEff = normalizeAcpEffort(effort);

    const now = new Date().toISOString();
    const convId = `acp:${rawSid}`;
    const sess = {
      id: convId,
      rawSid,
      source: "acp",
      cwd: resolvedCwd,
      projectId: path.basename(resolvedCwd) || "outside-of-project",
      title: (title && String(title).trim()) || String(prompt || "ACP Session").replace(/\s+/g, " ").slice(0, 56),
      summary: String(prompt || "").slice(0, 140),
      createTime: now,
      updateTime: now,
      pinned: false,
      starred: false,
      archived: false,
      runState: "RUN_STATE_IDLE",
      activeModel: chosenModel || (available[0] && available[0].modelId) || "agy-acp",
      effort: normEff,
      approvalMode: normAppr,
      currentFocus: "",
      lastReplySnippet: "",
      stoppedMidTurn: false,
      stopReason: "",
      hasCompletedTurn: false,
      activeSteps: [],
      pendingPermissions: new Map(),
      referencedPaths: [],
      filesChanged: [],
      items: [],
      loadedInChild: true,
      _suppressReplayUpdates: false,
      context: {
        activeModel: chosenModel || (available[0] && available[0].modelId) || "agy-acp",
        contextUsedTokens: 0,
        contextLimitTokens: 1048576,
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
    };
    this.sessions.set(convId, sess);
    this.byRawSid.set(rawSid, convId);
    await this.#applySessionRuntimeConfig(sess, {
      effort: normEff,
      approvalMode: normAppr !== "ask" ? normAppr : "",
    });
    this.saveNow();

    if (prompt && String(prompt).trim()) {
      this.startPromptTurn(sess, String(prompt).trim());
    }

    return {
      conversation: this.serializeConversationItem(sess),
      conversationId: convId,
    };
  }

  pickModelId(reqModel, available) {
    const m = String(reqModel || "").trim().toLowerCase();
    if (!available.length) return "";
    const exact = available.find((x) => String(x.modelId || "").toLowerCase() === m);
    if (exact) return exact.modelId;
    if (!m || m === "orchestrator" || m === "default") {
      const orch = available.find((x) => String(x.modelId || "").toLowerCase().includes("orchestrator"));
      return orch ? orch.modelId : available[0].modelId;
    }
    if (m.includes("argon")) {
      const hit = available.find((x) => String(x.modelId || "").toLowerCase().includes("argon"));
      if (hit) return hit.modelId;
    }
    if (m.includes("pro") || m.includes("neon")) {
      const hit = available.find((x) => String(x.modelId || "").toLowerCase() === "gemini-4-neon-high")
        || available.find((x) => String(x.modelId || "").toLowerCase().includes("neon"));
      if (hit) return hit.modelId;
    }
    if (m.includes("carbon")) {
      const hit = available.find((x) => String(x.modelId || "").toLowerCase().includes("carbon"));
      if (hit) return hit.modelId;
    }
    if (m.includes("claude")) {
      const hit = available.find((x) => String(x.modelId || "").toLowerCase().includes("claude"));
      if (hit) return hit.modelId;
    }
    if (m.includes("flash") || m.includes("hydrogen") || m.includes("low")) {
      const hit = available.find((x) => String(x.modelId || "").toLowerCase().includes("hydrogen"))
        || available.find((x) => String(x.modelId || "").toLowerCase().includes("low"));
      if (hit) return hit.modelId;
    }
    return available[0].modelId;
  }

  startPromptTurn(sess, promptText) {
    const userItem = {
      stepIndex: sess.items.length,
      kind: "user",
      timestamp: new Date().toISOString(),
      model: "",
      text: promptText,
      isLive: false,
      wasStopped: false,
      activity: null,
      filesChanged: [],
      artifacts: [],
      media: [],
    };
    sess.items.push(userItem);
    sess.runState = "RUN_STATE_RUNNING";
    sess.stoppedMidTurn = false;
    sess.stopReason = "";
    sess.currentFocus = "Thinking…";
    sess.updateTime = new Date().toISOString();
    sess.context.turnCount++;

    const assistantTurn = this.ensureLiveAssistantTurn(sess);

    this.sendRequest("session/prompt", {
      sessionId: sess.rawSid,
      prompt: [{ type: "text", text: promptText }],
    }, 0)
      .then((res) => {
        const stopReason = String((res && res.stopReason) || "end_turn");
        assistantTurn.isLive = false;
        assistantTurn.activity.durationSec = Math.max(1, Math.round((Date.now() - assistantTurn._startMs) / 1000));
        sess.context.totalDurationSec += assistantTurn.activity.durationSec;

        if (res && res.usage) {
          const inTok = Number(res.usage.inputTokens || 0);
          const outTok = Number(res.usage.outputTokens || 0);
          const cacheTok = Number(res.usage.cachedReadTokens || 0);
          const totTok = Number(res.usage.totalTokens || (inTok + outTok));
          sess.context.inputTokens = inTok;
          sess.context.outputTokens = outTok;
          sess.context.cacheReadTokens = cacheTok;
          sess.context.cumulativeInputTokens += inTok;
          sess.context.cumulativeOutputTokens += outTok;
          sess.context.cumulativeCacheTokens += cacheTok;
          if (totTok > 0) sess.context.contextUsedTokens = totTok;
          if (sess.context.contextLimitTokens > 0) {
            sess.context.contextPct = Math.min(
              100,
              Math.round((sess.context.contextUsedTokens / sess.context.contextLimitTokens) * 1000) / 10
            );
          }
          this.cliUsageEvents.push({
            ts: Date.now(),
            model: sess.activeModel || "agy-acp",
            inputTokens: inTok,
            outputTokens: outTok,
            cacheReadTokens: cacheTok,
            totalTokens: totTok,
          });
        }

        sess.pendingPermissions.clear();
        sess.runState = "RUN_STATE_IDLE";
        sess.updateTime = new Date().toISOString();
        sess.currentFocus = "";
        if (stopReason === "cancelled") {
          assistantTurn.wasStopped = true;
          sess.stoppedMidTurn = true;
          sess.stopReason = "Stopped by user";
        } else {
          sess.hasCompletedTurn = true;
        }
        this.onEvent?.(this.#buildTurnOutcome(sess, stopReason === "cancelled" ? "stopped" : "completed"));
        this.#emitProgress(sess, true);
        this.saveNow();
      })
      .catch((err) => {
        assistantTurn.isLive = false;
        assistantTurn.wasStopped = true;
        sess.pendingPermissions.clear();
        sess.runState = "RUN_STATE_IDLE";
        sess.stoppedMidTurn = true;
        sess.stopReason = err && err.message ? err.message : "ACP turn failed";
        sess.updateTime = new Date().toISOString();
        this.onEvent?.(this.#buildTurnOutcome(sess, "stopped"));
        this.#emitProgress(sess, true);
        this.saveNow();
      });
  }

  async sendPrompt(convId, promptText, { model = "", effort = "", reasoningEffort = "", approvalMode = "" } = {}) {
    const sess = this.sessions.get(convId);
    if (!sess) throw new Error("ACP session not found");
    await this.ensureSessionLoaded(sess);
    const wantModel = String(model || "").trim();
    if (wantModel && wantModel.toLowerCase() !== String(sess.activeModel || "").toLowerCase()) {
      const chosen = this.availableModels.length ? this.pickModelId(wantModel, this.availableModels) : wantModel;
      if (chosen) {
        try {
          await this.sendRequest("session/set_model", { sessionId: sess.rawSid, modelId: chosen }, 8000);
          sess.activeModel = chosen;
          if (sess.context) sess.context.activeModel = chosen;
        } catch {}
      }
    }
    const wantEff = normalizeAcpEffort(effort || reasoningEffort);
    const wantAppr = normalizeApprovalMode(approvalMode);
    if (wantEff) sess.effort = wantEff;
    if (wantAppr) sess.approvalMode = wantAppr;
    if (wantEff || wantAppr) {
      await this.#applySessionRuntimeConfig(sess, { effort: wantEff, approvalMode: wantAppr });
      this.saveNow();
    }
    this.startPromptTurn(sess, promptText);
    return { ok: true, conversationId: convId };
  }

  async cancelSession(convId) {
    const sess = this.sessions.get(convId);
    if (!sess) throw new Error("ACP session not found");
    sess.runState = "RUN_STATE_CANCELLING";
    sess.updateTime = new Date().toISOString();
    try {
      if (sess.loadedInChild) {
        await this.sendRequest("session/cancel", { sessionId: sess.rawSid }, 5000);
      }
    } catch {
      // session/cancel can return no result or close quickly; resolve cleanly
    }
    return { ok: true, conversationId: convId, mode: "acp_cancel" };
  }

  async updateAnnotations(convId, annotations) {
    const sess = this.sessions.get(convId);
    if (!sess) throw new Error("ACP session not found");
    if (typeof annotations.title === "string") sess.title = annotations.title;
    if (typeof annotations.pinned === "boolean") sess.pinned = annotations.pinned;
    if (typeof annotations.starred === "boolean") sess.starred = annotations.starred;
    if (typeof annotations.archived === "boolean") sess.archived = annotations.archived;
    const nextEff = typeof annotations.effort === "string" ? normalizeAcpEffort(annotations.effort) : "";
    const nextAppr = typeof annotations.approvalMode === "string" ? normalizeApprovalMode(annotations.approvalMode) : "";
    if (typeof annotations.effort === "string") sess.effort = nextEff;
    if (nextAppr) sess.approvalMode = nextAppr;
    const hasModelChange = typeof annotations.model === "string" && annotations.model.trim();
    if (hasModelChange) {
      const chosen = this.availableModels.length
        ? this.pickModelId(annotations.model.trim(), this.availableModels)
        : annotations.model.trim();
      if (chosen) {
        sess.activeModel = chosen;
        if (sess.context) sess.context.activeModel = chosen;
      }
    }
    if (hasModelChange || nextEff || nextAppr) {
      sess.updateTime = new Date().toISOString();
      this.#emitProgress(sess, true);
      this.saveNow();
      await this.ensureSessionLoaded(sess).catch(() => {});
      if (hasModelChange && sess.activeModel) {
        await this.sendRequest("session/set_model", { sessionId: sess.rawSid, modelId: sess.activeModel }, 8000).catch(() => {});
      }
      await this.#applySessionRuntimeConfig(sess, { effort: nextEff, approvalMode: nextAppr });
    } else {
      this.saveNow();
    }
    return { conversation: this.serializeConversationItem(sess) };
  }

  deleteSession(convId) {
    const sess = this.sessions.get(convId);
    if (!sess) return { ok: true };
    if (sess.runState === "RUN_STATE_RUNNING" && sess.loadedInChild) {
      this.sendRequest("session/cancel", { sessionId: sess.rawSid }, 2000).catch(() => {});
    }
    this.byRawSid.delete(sess.rawSid);
    this.sessions.delete(convId);
    this.saveNow();
    return { ok: true };
  }

  deriveSessionStatus(sess) {
    if (sess.pendingPermissions.size > 0) {
      const first = sess.pendingPermissions.values().next().value;
      return {
        derivedState: "waiting_input",
        statusLabel: "Approval Needed",
        statusDetail: first ? first.title : "Approve action to continue",
      };
    }
    if (sess.runState === "RUN_STATE_CANCELLING") {
      return {
        derivedState: "stopping",
        statusLabel: "Stopping",
        statusDetail: "Cancelling current turn…",
      };
    }
    if (sess.runState === "RUN_STATE_RUNNING") {
      return {
        derivedState: "running",
        statusLabel: "Running",
        statusDetail: sess.currentFocus || "ACP agent active",
      };
    }
    if (sess.stoppedMidTurn) {
      return {
        derivedState: "stopped",
        statusLabel: "Stopped",
        statusDetail: sess.stopReason || "Stopped before completing",
      };
    }
    if (sess.hasCompletedTurn) {
      return {
        derivedState: "completed",
        statusLabel: "Completed",
        statusDetail: sess.context.totalDurationSec ? `Completed in ${sess.context.totalDurationSec}s` : "Turn completed",
      };
    }
    return { derivedState: "idle", statusLabel: "Idle", statusDetail: "" };
  }

  serializeConversationItem(sess) {
    const st = this.deriveSessionStatus(sess);
    return {
      id: sess.id,
      source: "acp",
      metadata: {
        createTime: sess.createTime,
        projectId: sess.projectId,
        rootConversationId: sess.id,
      },
      annotations: {
        title: sess.title,
        pinned: Boolean(sess.pinned),
        starred: Boolean(sess.starred),
        archived: Boolean(sess.archived),
        ...(sess.effort ? { effort: sess.effort } : {}),
        approvalMode: sess.approvalMode || "ask",
      },
      state: {
        summary: sess.summary,
        runState: sess.runState,
        updateTime: sess.updateTime,
      },
      telemetry: {
        currentFocus: sess.currentFocus,
        lastTool: "",
        stepCount: sess.items.length,
        activeSteps: sess.activeSteps,
        artifactCount: 0,
        mediaCount: 0,
        lastReplySnippet: sess.lastReplySnippet,
        totalTokens: sess.context.cumulativeInputTokens + sess.context.cumulativeOutputTokens,
        contextUsedTokens: sess.context.contextUsedTokens,
        contextLimitTokens: sess.context.contextLimitTokens,
        contextPct: sess.context.contextPct,
        activeModel: sess.activeModel,
        ...st,
      },
    };
  }

  listConversationsAsBridgeItems(includeArchived = false) {
    const out = [];
    for (const sess of this.sessions.values()) {
      if (!includeArchived && sess.archived) continue;
      out.push(this.serializeConversationItem(sess));
    }
    return out;
  }

  search(query = "", limit = 20) {
    const term = String(query || "").toLowerCase().trim();
    if (!term) return [];
    const hits = [];
    const sorted = Array.from(this.sessions.values())
      .sort((a, b) => String(b.updateTime || "").localeCompare(String(a.updateTime || "")));
    for (const sess of sorted) {
      const textHit = [
        sess.title,
        sess.summary,
        sess.lastReplySnippet,
        sess.activeModel,
        ...(Array.isArray(sess.items) ? sess.items.map((it) => it.text || "") : []),
      ].some((s) => String(s || "").toLowerCase().includes(term));
      if (!textHit) continue;
      hits.push({
        ...this.serializeConversationItem(sess),
        provider: "gemini",
        providerLabel: "Gemini (ACP)",
      });
      if (hits.length >= limit) break;
    }
    return hits;
  }

  getTranscriptPayload(convId) {
    const sess = this.sessions.get(convId);
    if (!sess) throw new Error("ACP session not found");
    const st = this.deriveSessionStatus(sess);
    const cleanItems = sess.items.map((it) => ({
      stepIndex: it.stepIndex,
      kind: it.kind,
      timestamp: it.timestamp,
      model: it.model,
      text: it.text,
      isLive: it.isLive,
      wasStopped: it.wasStopped,
      activity: it.activity ? {
        durationSec: it.activity.durationSec,
        exploredCount: it.activity.exploredCount,
        thoughts: [...it.activity.thoughts],
        steps: it.activity.steps.map((s) => ({ ...s })),
      } : null,
      filesChanged: it.filesChanged,
      artifacts: it.artifacts,
      media: it.media,
    }));
    const pendingPermissions = Array.from(sess.pendingPermissions.values()).map((p) => ({
      requestId: p.requestId,
      kind: p.kind || "approval",
      title: p.title,
      toolName: p.toolName,
      description: p.description,
      questions: Array.isArray(p.questions) ? p.questions : [],
      options: p.options,
    }));
    return {
      conversation: this.serializeConversationItem(sess),
      items: cleanItems,
      latestFocus: sess.currentFocus,
      activeSteps: sess.activeSteps,
      artifacts: [],
      media: [],
      links: [],
      filesChanged: Array.isArray(sess.filesChanged) ? sess.filesChanged.map((f) => ({ ...f })) : [],
      referencedPaths: Array.isArray(sess.referencedPaths) ? [...sess.referencedPaths] : [],
      backgroundTasks: [],
      subagents: [],
      pendingPermissions,
      context: { ...sess.context },
      ...st,
      totalSteps: cleanItems.length,
    };
  }

  async runHeadlessBtw({ question, contextSummary = "", cwd = "" }) {
    if (!this.isInstalled()) {
      return {
        ok: false,
        needsAgyLogin: true,
        error: "Official Antigravity CLI (agy) is not installed on the host PC.",
      };
    }
    const q = String(question || "").trim();
    if (!q) {
      return { ok: false, error: "Side question is empty." };
    }
    const promptLines = [
      "Answer this isolated /btw side question directly and concisely. Do NOT modify files or run destructive commands.",
    ];
    if (contextSummary) {
      promptLines.push("", "Context of the active conversation (read-only background):", contextSummary);
    }
    promptLines.push("", `Side question: ${q}`);

    const workDir = cwd && fs.existsSync(cwd) ? cwd : path.join(HOME, ".gemini", "antigravity", "scratch");
    return new Promise((resolve) => {
      execFile(
        this.agyPath,
        ["-p", promptLines.join("\n"), "--output-format", "json", "--disable-slash-commands"],
        { cwd: workDir, timeout: 90000, windowsHide: true, maxBuffer: 2 * 1024 * 1024 },
        (err, stdout, stderr) => {
          const out = String(stdout || "").trim();
          const errStr = String(stderr || "").trim();
          if (out) {
            try {
              const parsed = JSON.parse(out);
              const u = parsed.usage || {};
              const inTok = Number(u.input_tokens || 0);
              const outTok = Number(u.output_tokens || 0);
              const cacheTok = Number(u.cache_read_tokens || 0);
              const totTok = Number(u.total_tokens || (inTok + outTok));
              if (totTok > 0) {
                this.cliUsageEvents.push({
                  ts: Date.now(),
                  model: "agy-cli-btw",
                  inputTokens: inTok,
                  outputTokens: outTok,
                  cacheReadTokens: cacheTok,
                  totalTokens: totTok,
                });
              }
              return resolve({
                ok: true,
                response: String(parsed.response || "").trim(),
                durationSeconds: Number(parsed.duration_seconds || 0),
                totalTokens: totTok,
                usage: u,
              });
            } catch {}
          }
          const combined = (errStr || (err && err.message) || out || "Failed to run agy -p").slice(0, 400);
          const needsLogin = /login|sign\s*in|auth|oauth|credentials/i.test(combined);
          resolve({ ok: false, needsAgyLogin: needsLogin, error: combined });
        }
      );
    });
  }

  getCliUsageEvents() {
    return this.cliUsageEvents;
  }
}
