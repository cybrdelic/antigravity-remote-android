import fs from "node:fs";
import path from "node:path";
import { cleanTitle, listProviderCommands } from "./conversation-tools.mjs";
import { formatAttachmentsPrompt, getProviderKind, isNativeCodexId, safeConvDirName, splitAttachmentInputs } from "./workspace-files.mjs";
import { formatQuestionReplyText, warnOnError } from "./shared-utils.mjs";

async function resolvePermissionWithFallback(adapter, id, body, resolveLive) {
  try {
    return await resolveLive();
  } catch (err) {
    const status = err?.statusCode || 0;
    const canFallback = !body?.cancelled && Boolean(body?.fallbackToMessage);
    const replyText = canFallback ? formatQuestionReplyText(body?.answers, body?.formattedAnswer) : "";
    if ((status === 404 || status === 409) && replyText) {
      await adapter.sendMessage(id, { prompt: replyText });
      return {
        ok: true,
        resolvedPopup: false,
        queuedMessage: true,
        notice: "Sent answer in conversation.",
      };
    }
    throw err;
  }
}

/**
 * Unified provider adapter registry removing scattered codex/claude/acp/desktop switches
 * from HTTP route handlers and background queue orchestration.
 */
export function createProviderRegistry({
  codexManager,
  claudeManager,
  acpManager,
  nativeProviderHistory,
  providerAnnotations,
  providerSettings = null,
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
  brainRoot,
  scratchRoot,
  homeDir,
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
}) {
  function ensureNative(kind) {
    ensureConfiguredManager(kind);
    return kind === "codex" ? codexManager : claudeManager;
  }

  const codexAdapter = {
    kind: "codex",
    label: "Codex",
    async isReadyForQueue(id) {
      if (!codexManager.isConfigured()) return false;
      const rawId = codexManager.rawByConvId.get(id);
      const live = rawId ? codexManager.liveByRawId.get(rawId) : null;
      if (live?.running || (live?.pendingPermissions?.size || 0) > 0) return false;
      const tr = await codexManager.getTranscriptPayload(id, { limit: 6 }).catch((e) => { warnOnError("codex:queue", e); return null; });
      if (!tr) return false;
      return !tr.isWorking && !(tr.pendingPermissions?.length)
        && !["running", "waiting_permission", "waiting_question"].includes(tr.derivedState);
    },
    sendMessage(id, { prompt, attachments, model, effort, reasoningEffort, approvalMode, mode }) {
      ensureNative("codex");
      const split = splitAttachmentInputs(attachments);
      return codexManager.sendMessage(id, {
        text: prompt + formatAttachmentsPrompt(split.codexPromptFiles),
        model,
        reasoningEffort: effort || reasoningEffort || "",
        approvalMode,
        images: split.codexImages,
        mode: mode || "send",
      });
    },
    async stopTurn(id) {
      ensureNative("codex");
      return codexManager.stopTurn(id);
    },
    resolvePermission(id, body) {
      ensureNative("codex");
      return resolvePermissionWithFallback(this, id, body, () => codexManager.resolvePermission(id, body.requestId, body));
    },
    async sendTranscript(req, res, id, { cursor, limit, compact }) {
      if (codexManager.isConfigured()) {
        const payload = await codexManager.getTranscriptPayload(id, { cursor, limit });
        delete payload.referencedPaths;
        payload.queue = messageQueue.getQueue(id);
        return sendTranscriptResp(res, req, id, payload, {
          allowEtag: !cursor,
          cacheKey: `codex:${limit || 10}:${compact ? 1 : 0}`,
          compact,
        });
      }
      res.setHeader("Cache-Control", "no-store");
      const ro = await nativeProviderHistory.read(id, { cursor });
      return ro
        ? sendJson(res, 200, { ...ro, queue: messageQueue.getQueue(id) })
        : sendJson(res, 404, { error: "Codex transcript unavailable." });
    },
    async getCommands(id) {
      const revertPoints = codexManager.isConfigured() ? await codexManager.getRevertPoints(id).catch(() => []) : [];
      return listProviderCommands({ provider: "codex", revertPoints });
    },
    async runCommand(id, cmd, body) {
      ensureNative("codex");
      if (cmd === "compact") return codexManager.compactThread(id);
      if (cmd === "revert") return codexManager.revertThread(id, { beforeTurnId: body.beforeTurnId || body.turnId || "" });
      if (cmd === "review") {
        return codexManager.reviewThread(id, {
          delivery: body.delivery || "inline",
          scope: body.scope || "uncommitted",
          branch: body.branch || "",
          commitSha: body.commitSha || "",
          instructions: body.instructions || body.args || "",
        });
      }
      throw Object.assign(new Error(`Unknown command: /${cmd}`), { statusCode: 400 });
    },
    async getSubagents(id) {
      if (!codexManager.isConfigured()) return [];
      const tr = await codexManager.getTranscriptPayload(id, { limit: 25 }).catch(() => ({ subagents: [] }));
      return tr.subagents || [];
    },
    async getSubagentTranscript(id, subId) {
      const payload = await codexManager.getTranscriptPayload(isNativeCodexId(subId) ? subId : `provider:native:codex:${subId}`, { limit: 60 });
      delete payload.referencedPaths;
      return payload;
    },
    async updateAnnotations(id, annotations, rawBody) {
      ensureNative("codex");
      if (typeof rawBody.title === "string") await codexManager.renameThread(id, rawBody.title);
      if (typeof rawBody.archived === "boolean") await codexManager.setArchived(id, rawBody.archived);
      const cfg = await codexManager.setSessionConfig(id, annotations);
      const saved = providerAnnotations.update(id, annotations);
      readChatFeed.invalidate();
      return { ok: true, annotations: { ...(cfg?.annotations || {}), ...saved } };
    },
    async deleteConversation(id) {
      ensureNative("codex");
      const out = await codexManager.deleteThread(id);
      readChatFeed.invalidate();
      return out;
    },
    async forkFollowup(id, body) {
      ensureNative("codex");
      const promptText = String(body.prompt || "").trim();
      const split = splitAttachmentInputs(body.attachments);
      const forked = await codexManager.forkThread(id, { model: body.model || "" });
      if (promptText || split.allPaths.length) {
        await codexManager.sendMessage(forked.conversationId, {
          text: promptText + formatAttachmentsPrompt(split.codexPromptFiles),
          model: body.model || "",
          reasoningEffort: body.effort || body.reasoningEffort || providerSettings?.resolveEffort?.("codex") || "",
          approvalMode: body.approvalMode || providerSettings?.resolveApprovalMode?.("codex") || "",
          images: split.codexImages,
        });
      }
      readChatFeed.invalidate();
      sseHub.emit("conversations_dirty", { convId: forked.conversationId });
      return forked;
    },
    async buildBtwContext(id) {
      if (!codexManager.isConfigured()) return { contextSummary: "", cwd: scratchRoot };
      const ws = await codexManager.getWorkspaceRoot(id).catch(() => "");
      const cwd = ws && fs.existsSync(ws) ? ws : scratchRoot;
      const tr = await codexManager.getTranscriptPayload(id, { limit: 8 }).catch(() => null);
      const contextSummary = tr?.conversation
        ? `Title: ${tr.conversation.annotations.title}${tr.conversation.telemetry.lastReplySnippet ? "\nLatest reply: " + tr.conversation.telemetry.lastReplySnippet : ""}`
        : "";
      return { contextSummary, cwd };
    },
    async getHandoffSource(id) {
      if (!codexManager.isConfigured()) return null;
      const tr = await codexManager.getTranscriptPayload(id);
      return {
        title: tr?.conversation?.annotations?.title || id,
        model: tr?.conversation?.metadata?.model || "",
        projectId: "",
        transcript: tr,
      };
    },
  };

  const claudeAdapter = {
    kind: "claude",
    label: "Claude Code",
    async isReadyForQueue(id) {
      if (!claudeManager.isConfigured()) return false;
      const rawId = claudeManager.rawByConvId.get(id);
      const live = rawId ? claudeManager.liveByRawId.get(rawId) : null;
      if (live?.running || (live?.pendingPermissions?.size || 0) > 0) return false;
      const tr = await claudeManager.getTranscriptPayload(id, { limit: 12 }).catch((e) => { warnOnError("claude:queue", e); return null; });
      if (!tr) return false;
      return !tr.isWorking && !(tr.pendingPermissions?.length)
        && !["running", "waiting_permission", "waiting_question"].includes(tr.derivedState);
    },
    sendMessage(id, { prompt, attachments, model, effort, reasoningEffort, approvalMode }) {
      ensureNative("claude");
      const split = splitAttachmentInputs(attachments);
      return claudeManager.sendMessage(id, {
        text: prompt + formatAttachmentsPrompt(split.claudePromptFiles),
        model,
        reasoningEffort: effort || reasoningEffort || "",
        approvalMode,
        images: split.claudeImages,
      });
    },
    async stopTurn(id) {
      ensureNative("claude");
      return claudeManager.stopTurn(id);
    },
    resolvePermission(id, body) {
      ensureNative("claude");
      return resolvePermissionWithFallback(this, id, body, () => claudeManager.resolvePermission(id, body.requestId, body));
    },
    async sendTranscript(req, res, id, { cursor, limit, compact }) {
      if (claudeManager.isConfigured()) {
        const payload = await claudeManager.getTranscriptPayload(id, { cursor, limit });
        delete payload.referencedPaths;
        payload.queue = messageQueue.getQueue(id);
        return sendTranscriptResp(res, req, id, payload, {
          allowEtag: !cursor,
          cacheKey: `claude:${limit || 80}:${compact ? 1 : 0}`,
          compact,
        });
      }
      res.setHeader("Cache-Control", "no-store");
      const ro = await nativeProviderHistory.read(id, { cursor });
      return ro
        ? sendJson(res, 200, { ...ro, queue: messageQueue.getQueue(id) })
        : sendJson(res, 404, { error: "Claude transcript unavailable." });
    },
    async getCommands(id) {
      const claudeCommands = claudeManager.isConfigured() ? await claudeManager.getSupportedCommands(id).catch(() => []) : [];
      return listProviderCommands({ provider: "claude", claudeCommands });
    },
    async runCommand(id, cmd, body) {
      ensureNative("claude");
      if (cmd === "compact") return claudeManager.compactSession(id);
      if (cmd === "revert") throw Object.assign(new Error("/revert is supported on Codex threads."), { statusCode: 400 });
      if (cmd === "review") {
        const prompt = body.args
          ? `Review these changes carefully and summarize bugs, edge cases, and fixes:\n${body.args}`
          : "Review all uncommitted git changes in this repository and summarize issues, bugs, and suggested fixes.";
        return { ok: true, command: "review", dispatched: await this.sendMessage(id, { prompt }) };
      }
      const dispatched = await this.sendMessage(id, {
        prompt: `/${cmd}${String(body.args || "").trim() ? ` ${String(body.args).trim()}` : ""}`,
      });
      return { ok: true, command: cmd, dispatched };
    },
    async getSubagents(id) {
      return claudeManager.isConfigured() ? claudeManager.getSubagents(id) : [];
    },
    async getSubagentTranscript(id, subId) {
      return claudeManager.getSubagentTranscript(id, subId);
    },
    async updateAnnotations(id, annotations, rawBody) {
      ensureNative("claude");
      if (typeof rawBody.title === "string") await claudeManager.renameSession(id, rawBody.title);
      if (typeof rawBody.archived === "boolean") await claudeManager.setArchived(id, rawBody.archived);
      const cfg = await claudeManager.setSessionConfig(id, annotations);
      const saved = providerAnnotations.update(id, annotations);
      readChatFeed.invalidate();
      return { ok: true, annotations: { ...(cfg?.annotations || {}), ...saved } };
    },
    async deleteConversation(id) {
      ensureNative("claude");
      const out = await claudeManager.deleteSession(id);
      readChatFeed.invalidate();
      return out;
    },
    async forkFollowup(id, body) {
      ensureNative("claude");
      const promptText = String(body.prompt || "").trim();
      const split = splitAttachmentInputs(body.attachments);
      const forked = await claudeManager.forkSession(id, { title: body.title || "" });
      if (promptText || split.allPaths.length) {
        await claudeManager.sendMessage(forked.conversationId, {
          text: promptText + formatAttachmentsPrompt(split.claudePromptFiles),
          model: body.model || "",
          reasoningEffort: body.effort || body.reasoningEffort || providerSettings?.resolveEffort?.("claude") || "",
          approvalMode: body.approvalMode || providerSettings?.resolveApprovalMode?.("claude") || "",
          images: split.claudeImages,
        });
      }
      readChatFeed.invalidate();
      sseHub.emit("conversations_dirty", { convId: forked.conversationId });
      return forked;
    },
    async buildBtwContext(id) {
      if (!claudeManager.isConfigured()) return { contextSummary: "", cwd: scratchRoot };
      const ws = await claudeManager.getWorkspaceRoot(id).catch(() => "");
      const cwd = ws && fs.existsSync(ws) ? ws : scratchRoot;
      const tr = await claudeManager.getTranscriptPayload(id, { limit: 16 }).catch(() => null);
      const contextSummary = tr?.conversation
        ? `Title: ${tr.conversation.annotations.title}${tr.conversation.telemetry.lastReplySnippet ? "\nLatest reply: " + tr.conversation.telemetry.lastReplySnippet : ""}`
        : "";
      return { contextSummary, cwd };
    },
    async getHandoffSource(id) {
      if (!claudeManager.isConfigured()) return null;
      const tr = await claudeManager.getTranscriptPayload(id);
      return {
        title: tr?.conversation?.annotations?.title || id,
        model: tr?.conversation?.metadata?.model || "",
        projectId: "",
        transcript: tr,
      };
    },
  };

  const acpAdapter = {
    kind: "acp",
    label: "Antigravity ACP",
    async isReadyForQueue(id) {
      const s = acpManager.sessions.get(id);
      return Boolean(
        s
        && s.runState !== "RUN_STATE_RUNNING"
        && s.runState !== "RUN_STATE_CANCELLING"
        && (s.pendingPermissions?.size || 0) === 0
      );
    },
    sendMessage(id, { prompt, attachments, model, effort, reasoningEffort, approvalMode }) {
      return acpManager.sendPrompt(id, prompt + formatAttachmentsPrompt(attachments), { model, effort, reasoningEffort, approvalMode });
    },
    async stopTurn(id) {
      return acpManager.cancelSession(id);
    },
    resolvePermission(id, body) {
      return resolvePermissionWithFallback(this, id, body, () => acpManager.resolvePermission(id, body.requestId, body));
    },
    async sendTranscript(req, res, id, { compact }) {
      const payload = acpManager.getTranscriptPayload(id);
      delete payload.referencedPaths;
      return sendTranscriptResp(res, req, id, { ...payload, queue: messageQueue.getQueue(id) }, { compact });
    },
    async getCommands() {
      return listProviderCommands({ provider: "gemini" });
    },
    async runCommand(id, cmd, body) {
      if (cmd === "compact") throw Object.assign(new Error("/compact is supported on Codex and Claude Code sessions."), { statusCode: 400 });
      if (cmd === "revert") throw Object.assign(new Error("/revert is supported on Codex threads."), { statusCode: 400 });
      if (cmd === "review") {
        const prompt = body.args
          ? `Review these changes carefully and summarize bugs, edge cases, and fixes:\n${body.args}`
          : "Review all uncommitted git changes in this repository and summarize issues, bugs, and suggested fixes.";
        return { ok: true, command: "review", dispatched: await this.sendMessage(id, { prompt }) };
      }
      throw Object.assign(new Error(`Unknown command: /${cmd}`), { statusCode: 400 });
    },
    async getSubagents() { return []; },
    async getSubagentTranscript(_id, subId) {
      const subParsed = parseTranscriptFull(subId, -1, "RUN_STATE_IDLE");
      delete subParsed.referencedPaths;
      return { id: subId, ...subParsed };
    },
    async updateAnnotations(id, annotations) {
      readChatFeed.invalidate();
      return acpManager.updateAnnotations(id, annotations);
    },
    async deleteConversation(id) {
      const out = acpManager.deleteSession(id);
      readChatFeed.invalidate();
      return out;
    },
    async forkFollowup(id, body) {
      const promptText = String(body.prompt || "").trim();
      if (!promptText) throw Object.assign(new Error("prompt is required"), { statusCode: 400 });
      const srcTr = acpManager.getTranscriptPayload(id);
      const srcConv = srcTr?.conversation || {};
      const title = srcConv.annotations?.title || srcConv.state?.summary || id;
      const snippet = srcConv.telemetry?.lastReplySnippet || "";
      const handoff = [
        `Continuing from ACP conversation "${title}" (${id}).`,
        snippet ? `Previous context: ${snippet}` : "",
        "",
        `User follow-up: ${promptText}${formatAttachmentsPrompt(body.attachments)}`,
      ].filter(Boolean).join("\n");
      const cwd = body.cwd || acpManager.sessions.get(id)?.cwd || scratchRoot;
      const acpRes = await acpManager.createSession({
        cwd,
        title: `${cleanTitle(title, "ACP")} · Follow-up`.slice(0, 72),
        prompt: handoff,
        model: body.model || srcConv.telemetry?.activeModel || "orchestrator",
        effort: body.effort || body.reasoningEffort || srcConv.annotations?.effort || providerSettings?.resolveEffort?.("gemini") || "",
        approvalMode: body.approvalMode || srcConv.annotations?.approvalMode || providerSettings?.resolveApprovalMode?.("gemini") || "ask",
      });
      readChatFeed.invalidate();
      sseHub.emit("conversations_dirty", { convId: acpRes?.conversationId || "" });
      return acpRes;
    },
    async buildBtwContext(id) {
      try {
        const sess = acpManager.sessions.get(id);
        const c = acpManager.getTranscriptPayload(id).conversation;
        return {
          cwd: sess?.cwd && fs.existsSync(sess.cwd) ? sess.cwd : scratchRoot,
          contextSummary: `Title: ${c?.annotations?.title || id}${c?.telemetry?.lastReplySnippet ? "\nLatest reply: " + c.telemetry.lastReplySnippet : ""}`,
        };
      } catch (e) {
        warnOnError("acp:btw", e);
        return { contextSummary: "", cwd: scratchRoot };
      }
    },
    async getHandoffSource(id) {
      const tr = acpManager.getTranscriptPayload(id);
      return {
        title: tr?.conversation?.annotations?.title || id,
        model: tr?.conversation?.metadata?.model || "",
        projectId: "",
        transcript: tr,
      };
    },
  };

  const desktopAdapter = {
    kind: "gemini",
    label: "Antigravity Gemini",
    async isReadyForQueue(id) {
      const convData = await callConversationService("GetConversation", { conversationId: id }).catch(() => null);
      const runState = (convData?.conversation || convData)?.state?.runState || "";
      if (runState !== "RUN_STATE_IDLE") return false;
      const quick = parseTranscriptQuick(id, runState);
      return !quick.isWorking && !["running", "stopping", "waiting_input"].includes(quick.derivedState);
    },
    async sendMessage(id, { prompt, attachments }) {
      const fullPrompt = "[MOBILE_USER] " + prompt + formatAttachmentsPrompt(attachments);
      const result = await runAgentApi(["send-message", id, fullPrompt]);
      invalidateIdleGemCache(id);
      transcriptCache.delete(id);
      quickCache.delete(id);
      desktopFeedPreviews?.delete(id);
      return { ok: true, conversationId: id, result };
    },
    async stopTurn(id) {
      const result = await runAgentApi([
        "send-message", "--title=Stop request", id,
        "[MOBILE_STOP] STOP IMMEDIATELY: Cancel your current task, cancel any active goal, and yield back to the user now without taking further actions.",
      ]);
      quickCache.delete(id);
      return { ok: true, conversationId: id, mode: "stop_signal_sent", result };
    },
    resolvePermission(id, body) {
      return resolveGeminiPermission(id, body);
    },
    async sendTranscript(req, res, id, { afterStep, cursor, limit, compact }) {
      const gemCacheKey = `${id}:${limit || "all"}:${compact ? 1 : 0}`;
      const qVer = messageQueue.getVersion(id);
      const desktopAnn = providerAnnotations.get(id) || {};
      const annSig = `${desktopAnn.title || ""}|${desktopAnn.model || ""}|${desktopAnn.archived ? 1 : 0}`;
      const logStatSig = afterStep === -1 && !cursor
        ? safeStatSig(path.join(brainRoot, safeConvDirName(id), ".system_generated", "logs", "transcript.jsonl"))
        : "";
      if (afterStep === -1 && !cursor) {
        const hit = idleGemHttpCache.get(gemCacheKey);
        if (hit && hit.runState !== "RUN_STATE_RUNNING" && !feedCoordinator.recentlyTouchedIds.has(id)
            && hit.qVer === qVer && hit.annSig === annSig && hit.statSig === logStatSig
            && (Date.now() - hit.at < 3000 || req.headers["if-none-match"] === hit.etag)) {
          if (req.headers["if-none-match"] === hit.etag) return sendNotModified(res, hit.etag);
          return sendEncodedJson(res, 200, hit.encoded, req, { ETag: hit.etag });
        }
      }

      let lsOk = false;
      const convData = await callConversationService("GetConversation", { conversationId: id }, AbortSignal.timeout(4500))
        .then((resp) => { lsOk = true; return resp; })
        .catch(() => ({}));
      const rawLsConv = convData.conversation || (convData.id ? convData : null);
      const cachedConv = desktopConvCache.get(id) || localGeminiHistory.find(id) || null;
      let conv = normalizeDesktopConversation(rawLsConv || cachedConv || {}, { id });
      if (lsOk && rawLsConv) lruSet(desktopConvCache, id, conv, 250);

      let runState = conv?.state?.runState || "RUN_STATE_IDLE";
      if (!lsOk && runState !== "RUN_STATE_RUNNING") {
        const quick = parseTranscriptQuick(id, cachedConv?.state?.runState || "RUN_STATE_IDLE");
        const freshMs = quick.logMtimeMs ? (Date.now() - quick.logMtimeMs) : Infinity;
        if (quick.isPendingTurnActivity && freshMs < 30_000) {
          runState = "RUN_STATE_RUNNING";
          conv = normalizeDesktopConversation(conv, { runState });
        }
      }
      const afterStepVal = Number.isFinite(afterStep) ? afterStep : -1;
      const parsed = parseTranscriptFull(id, afterStepVal, runState, { recentFullOnly: afterStepVal === -1 && Boolean(limit) && !cursor });

      if (parsed.subagents?.length) {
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
      if (desktopAnn.model && parsed.context && !parsed.context.activeModel) parsed.context.activeModel = desktopAnn.model;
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

      let pagedItems = parsed.items, nextCursor = "", hasMoreOlder = false;
      if (afterStep === -1 && (limit || cursor)) {
        const allItems = Array.isArray(parsed.items) ? parsed.items : [];
        const pageLimit = Math.max(8, Math.min(Number(limit) || 24, 150));
        const endIdx = cursor && /^\d+$/.test(cursor) ? Math.min(allItems.length, Number(cursor)) : allItems.length;
        const startIdx = Math.max(0, endIdx - pageLimit);
        pagedItems = allItems.slice(startIdx, endIdx);
        nextCursor = startIdx > 0 ? String(startIdx) : "";
        hasMoreOlder = startIdx > 0;
      }

      const payloadOut = {
        conversation: conv,
        pendingPermissions: [],
        queue: messageQueue.getQueue(id),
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
        onCache: (afterStep === -1 && !cursor && !payloadOut.isWorking && runState !== "RUN_STATE_RUNNING" && !parsed.subagents?.length)
          ? (etag, encoded) => {
              lruSet(idleGemHttpCache, gemCacheKey, {
                at: Date.now(), statSig: logStatSig, qVer, annSig, runState, etag, encoded,
              }, 32);
            }
          : null,
      });
    },
    async getCommands() {
      return listProviderCommands({ provider: "gemini" });
    },
    async runCommand(id, cmd, body) {
      if (cmd === "compact") throw Object.assign(new Error("/compact is supported on Codex and Claude Code sessions."), { statusCode: 400 });
      if (cmd === "revert") throw Object.assign(new Error("/revert is supported on Codex threads."), { statusCode: 400 });
      if (cmd === "review") {
        const prompt = body.args
          ? `Review these changes carefully and summarize bugs, edge cases, and fixes:\n${body.args}`
          : "Review all uncommitted git changes in this repository and summarize issues, bugs, and suggested fixes.";
        return { ok: true, command: "review", dispatched: await this.sendMessage(id, { prompt }) };
      }
      throw Object.assign(new Error(`Unknown command: /${cmd}`), { statusCode: 400 });
    },
    async getSubagents(id) {
      const subResp = await callConversationService("ListConversations", { parentConversationId: id, pageSize: 40, includeArchived: true });
      return (Array.isArray(subResp.conversations) ? subResp.conversations : []).map((c) => ({
        ...c, telemetry: parseTranscriptQuick(c.id, c.state?.runState),
      }));
    },
    async getSubagentTranscript(_id, subId) {
      const subParsed = parseTranscriptFull(subId, -1, "RUN_STATE_IDLE");
      delete subParsed.referencedPaths;
      return { id: subId, ...subParsed };
    },
    async updateAnnotations(id, annotations) {
      const desktopOnlyAnn = {};
      for (const k of ["title", "pinned", "starred", "archived", "tags"]) {
        if (annotations[k] !== undefined) desktopOnlyAnn[k] = annotations[k];
      }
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
      return updated;
    },
    async deleteConversation(id) {
      const deleted = await callConversationService("DeleteConversation", { conversationId: id });
      desktopConvCache.delete(id);
      invalidateIdleGemCache(id);
      quickCache.delete(id);
      transcriptCache.delete(id);
      logParseCache.delete(id);
      readChatFeed.invalidate("desktop:");
      sseHub.emit("conversations_dirty", { convId: id });
      return deleted;
    },
    async forkFollowup(id, body) {
      const promptText = String(body.prompt || "").trim();
      if (!promptText) throw Object.assign(new Error("prompt is required"), { statusCode: 400 });
      const convResp = await callConversationService("GetConversation", { conversationId: id });
      const conv = convResp.conversation || convResp;
      const quick = parseTranscriptQuick(id, conv.state?.runState);
      const title = conv.annotations?.title || conv.state?.summary || id;
      const projectId = conv.metadata?.projectId || "";
      const handoff = [
        `Continuing from conversation "${title}" (${id}).`,
        quick.lastReplySnippet ? `Previous context: ${quick.lastReplySnippet}` : "",
        `Transcript path: ${path.join(brainRoot, id, ".system_generated", "logs", "transcript.jsonl")}`,
        "",
        `User follow-up: ${promptText}${formatAttachmentsPrompt(body.attachments)}`,
      ].filter(Boolean).join("\n");

      const createPayload = {
        title: `${title} · Follow-up`.slice(0, 72),
        model: body.model || "gemini-4-neon-high",
        tags: ["mobile-followup"],
        prompt: [{ text: handoff }],
      };
      if (projectId && projectId !== "outside-of-project") createPayload.projectId = projectId;
      const { data, newConvId, normConv } = await createNormalizedGeminiConversation(createPayload, promptText);
      return { ...data, ...(newConvId ? { conversationId: newConvId, conversation: normConv } : {}) };
    },
    async buildBtwContext(id) {
      try {
        const convResp = await callConversationService("GetConversation", { conversationId: id });
        const conv = convResp.conversation || convResp;
        const quick = parseTranscriptQuick(id, conv?.state?.runState);
        const proj = conv?.metadata?.projectId || "";
        let cwd = scratchRoot;
        if (proj && proj !== "outside-of-project") {
          const cand = path.join(scratchRoot, proj);
          if (fs.existsSync(cand) && fs.statSync(cand).isDirectory()) cwd = cand;
        }
        return {
          cwd,
          contextSummary: `Title: ${conv?.annotations?.title || conv?.state?.summary || id}${quick.lastReplySnippet ? "\nLatest reply: " + quick.lastReplySnippet : ""}`,
        };
      } catch (e) {
        warnOnError("desktop:btw", e);
        return { contextSummary: "", cwd: scratchRoot };
      }
    },
    async getHandoffSource(id) {
      const convResp = await callConversationService("GetConversation", { conversationId: id }).catch(() => null);
      const conv = convResp?.conversation || convResp;
      const full = parseTranscriptFull(id, -1, conv?.state?.runState || "RUN_STATE_IDLE");
      return {
        title: conv?.annotations?.title || conv?.state?.summary || id,
        model: full?.context?.activeModel || full?.telemetry?.lastModel || "",
        projectId: conv?.metadata?.projectId || "",
        transcript: { items: full?.items || [], timeline: full?.timeline || full?.items || [], conversation: conv },
      };
    },
  };

  const adapters = { codex: codexAdapter, claude: claudeAdapter, acp: acpAdapter, gemini: desktopAdapter };
  return {
    adapters,
    forConversation(id) {
      return adapters[getProviderKind(id)] || desktopAdapter;
    },
    async resolveHandoffCwd(id, explicitCwd = "") {
      const clean = String(explicitCwd || "").trim();
      if (clean) return clean;
      const wsInfo = await workspaceTools.getConvWorkspaceInfo(id).catch(() => ({ roots: [] }));
      return wsInfo.roots?.[0] || homeDir;
    },
  };
}
