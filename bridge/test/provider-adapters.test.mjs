import test from "node:test";
import assert from "node:assert/strict";
import os from "node:os";

import { createProviderRegistry } from "../provider-adapters.mjs";
import { buildTurnOutcomeEvent } from "../shared-utils.mjs";

function makeStubDeps(overrides = {}) {
  const calls = [];
  const invalidated = [];
  const quickCache = new Map([["gem-1", { ok: true }]]);
  const transcriptCache = new Map([["gem-1", { ok: true }]]);
  const desktopConvCache = new Map([["gem-1", { id: "gem-1" }]]);
  const desktopFeedPreviews = new Map([["gem-1", { preview: "old" }]]);
  const logParseCache = new Map([["gem-1", {}]]);

  const codexManager = {
    isConfigured: () => true,
    rawByConvId: new Map([["provider:native:codex:thread-1", "thread-1"]]),
    liveByRawId: new Map(),
    async getTranscriptPayload(id, opts) {
      calls.push(["codex.getTranscriptPayload", id, opts]);
      return { isWorking: false, pendingPermissions: [], derivedState: "idle", conversation: { annotations: { title: "Codex T" }, telemetry: { lastReplySnippet: "done" }, metadata: { model: "gpt-5.4" } }, subagents: [{ id: "sub-1" }] };
    },
    async sendMessage(id, opts) { calls.push(["codex.sendMessage", id, opts]); return { ok: true, id }; },
    async stopTurn(id) { calls.push(["codex.stopTurn", id]); return { ok: true }; },
    async resolvePermission(id, reqId, body) { calls.push(["codex.resolvePermission", id, reqId, body]); return { ok: true }; },
    async getRevertPoints(id) { calls.push(["codex.getRevertPoints", id]); return [{ turnId: "t1" }]; },
    async compactThread(id) { calls.push(["codex.compactThread", id]); return { ok: true }; },
    async revertThread(id, opts) { calls.push(["codex.revertThread", id, opts]); return { ok: true }; },
    async reviewThread(id, opts) { calls.push(["codex.reviewThread", id, opts]); return { ok: true }; },
    async renameThread(id, t) { calls.push(["codex.renameThread", id, t]); },
    async setArchived(id, a) { calls.push(["codex.setArchived", id, a]); },
    async setSessionConfig(id, ann) { calls.push(["codex.setSessionConfig", id, ann]); return { annotations: ann }; },
    async deleteThread(id) { calls.push(["codex.deleteThread", id]); return { ok: true }; },
    async forkThread(id, opts) { calls.push(["codex.forkThread", id, opts]); return { conversationId: "provider:native:codex:fork-1" }; },
    async getWorkspaceRoot() { return os.tmpdir(); },
  };

  const claudeManager = {
    isConfigured: () => true,
    rawByConvId: new Map([["provider:native:claude:sess-1", "sess-1"]]),
    liveByRawId: new Map(),
    async getTranscriptPayload(id, opts) {
      calls.push(["claude.getTranscriptPayload", id, opts]);
      return { isWorking: false, pendingPermissions: [], derivedState: "idle", conversation: { annotations: { title: "Claude S" }, telemetry: { lastReplySnippet: "fixed" }, metadata: { model: "claude-opus-4-6" } } };
    },
    async sendMessage(id, opts) { calls.push(["claude.sendMessage", id, opts]); return { ok: true, id }; },
    async stopTurn(id) { calls.push(["claude.stopTurn", id]); return { ok: true }; },
    async resolvePermission(id, reqId, body) { calls.push(["claude.resolvePermission", id, reqId, body]); return { ok: true }; },
    async getSupportedCommands() { return [{ name: "status", description: "Session status" }]; },
    async compactSession(id) { calls.push(["claude.compactSession", id]); return { ok: true }; },
    async getSubagents(id) { calls.push(["claude.getSubagents", id]); return [{ id: "cs-1" }]; },
    async getSubagentTranscript(id, sub) { calls.push(["claude.getSubagentTranscript", id, sub]); return { id: sub }; },
    async renameSession(id, t) { calls.push(["claude.renameSession", id, t]); },
    async setArchived(id, a) { calls.push(["claude.setArchived", id, a]); },
    async setSessionConfig(id, ann) { calls.push(["claude.setSessionConfig", id, ann]); return { annotations: ann }; },
    async deleteSession(id) { calls.push(["claude.deleteSession", id]); return { ok: true }; },
    async forkSession(id, opts) { calls.push(["claude.forkSession", id, opts]); return { conversationId: "provider:native:claude:fork-1" }; },
    async getWorkspaceRoot() { return os.tmpdir(); },
  };

  const acpManager = {
    sessions: new Map([["acp:1", { runState: "RUN_STATE_IDLE", pendingPermissions: new Map(), cwd: os.tmpdir() }]]),
    async sendPrompt(id, p, opts) { calls.push(["acp.sendPrompt", id, p, opts]); return { ok: true }; },
    async cancelSession(id) { calls.push(["acp.cancelSession", id]); return { ok: true }; },
    async resolvePermission(id, reqId, body) { calls.push(["acp.resolvePermission", id, reqId, body]); return { ok: true }; },
    getTranscriptPayload(id) { return { conversation: { id, annotations: { title: "ACP 1" }, telemetry: { lastReplySnippet: "acp" } } }; },
    updateAnnotations(id, ann) { calls.push(["acp.updateAnnotations", id, ann]); return { ok: true, annotations: ann }; },
    deleteSession(id) { calls.push(["acp.deleteSession", id]); return { ok: true }; },
    async createSession(opts) { calls.push(["acp.createSession", opts]); return { conversationId: "acp-2" }; },
  };

  const providerAnnotations = {
    store: new Map(),
    get: (id) => providerAnnotations.store.get(id) || {},
    update(id, ann) {
      const next = { ...(providerAnnotations.store.get(id) || {}), ...ann };
      providerAnnotations.store.set(id, next);
      calls.push(["providerAnnotations.update", id, ann]);
      return next;
    },
  };

  const readChatFeed = { invalidate: (prefix = "") => invalidated.push(prefix) };
  const sseHub = { emit: (ev, data) => calls.push(["sse.emit", ev, data]) };
  const workspaceTools = {
    async getConvWorkspaceInfo(id) {
      return id === "gem-1" ? { roots: ["D:\\Work\\ProjectA"] } : { roots: [] };
    },
  };

  const registry = createProviderRegistry({
    codexManager,
    claudeManager,
    acpManager,
    nativeProviderHistory: { read: async () => null },
    providerAnnotations,
    messageQueue: { getQueue: () => ({ items: [], paused: false }), getVersion: () => 0 },
    ensureConfiguredManager: () => {},
    workspaceTools,
    desktopConvCache,
    desktopFeedPreviews,
    localGeminiHistory: { find: () => null },
    idleGemHttpCache: new Map(),
    quickCache,
    transcriptCache,
    logParseCache,
    readChatFeed,
    feedCoordinator: { recentlyTouchedIds: new Set() },
    sseHub,
    brainRoot: os.tmpdir(),
    scratchRoot: os.tmpdir(),
    homeDir: "C:\\Users\\TestHome",
    callConversationService: async (method, req) => {
      calls.push(["ls", method, req]);
      if (method === "GetConversation") return { conversation: { id: req.conversationId, state: { runState: "RUN_STATE_IDLE" }, annotations: { title: "Gem 1" } } };
      return { ok: true };
    },
    runAgentApi: async (args) => { calls.push(["agentapi", args]); return { stdout: "ok" }; },
    resolveGeminiPermission: async (id, body) => { calls.push(["resolveGeminiPermission", id, body]); return { ok: true }; },
    parseTranscriptQuick: () => ({ isWorking: false, derivedState: "idle", lastReplySnippet: "gem reply" }),
    parseTranscriptFull: () => ({ items: [], totalSteps: 0 }),
    normalizeDesktopConversation: (c) => c,
    createNormalizedGeminiConversation: async (payload) => ({ data: { ok: true }, newConvId: "gem-2", normConv: { id: "gem-2", title: payload.title } }),
    invalidateIdleGemCache: (id) => calls.push(["invalidateIdleGemCache", id]),
    sendTranscriptResp: (_res, _req, _id, payload) => payload,
    sendNotModified: () => "304",
    sendEncodedJson: (_res, _code, body) => body,
    sendJson: (_res, _code, body) => body,
    lruSet: (m, k, v) => m.set(k, v),
    safeStatSig: () => "sig",
    ...overrides,
  });

  return { registry, calls, invalidated, codexManager, claudeManager, acpManager, quickCache, transcriptCache, desktopFeedPreviews, providerAnnotations };
}

test("buildTurnOutcomeEvent truncates title/summary and normalizes numbers", () => {
  const ev = buildTurnOutcomeEvent({
    convId: "abc",
    status: "completed",
    title: "T".repeat(100),
    filesCount: "3",
    addedLines: null,
    removedLines: 12,
    summary: "S".repeat(300),
  });
  assert.equal(ev.type, "turn_completed");
  assert.equal(ev.title.length, 72);
  assert.equal(ev.summary.length, 220);
  assert.equal(ev.filesCount, 3);
  assert.equal(ev.addedLines, 0);
  assert.equal(ev.removedLines, 12);
});

test("createProviderRegistry routes conversation IDs to matching adapter", async () => {
  const { registry, calls } = makeStubDeps();
  assert.equal(registry.forConversation("provider:native:codex:t1").kind, "codex");
  assert.equal(registry.forConversation("provider:native:claude:s1").kind, "claude");
  const acp = registry.forConversation("acp:1");
  assert.equal(acp.kind, "acp");
  assert.equal(registry.forConversation("0d4026b4-8208-4f5a-b73e-e11e742ff8a9").kind, "gemini");
  assert.equal(await acp.isReadyForQueue("acp:1"), true);
  await acp.stopTurn("acp:1");
  assert.ok(calls.some((c) => c[0] === "acp.cancelSession" && c[1] === "acp:1"));
});

test("codexAdapter and claudeAdapter handle queue readiness, commands, and annotations consistently", async () => {
  const ctx = makeStubDeps();
  const codex = ctx.registry.forConversation("provider:native:codex:thread-1");
  const claude = ctx.registry.forConversation("provider:native:claude:sess-1");

  assert.equal(await codex.isReadyForQueue("provider:native:codex:thread-1"), true);
  ctx.codexManager.liveByRawId.set("thread-1", { running: true });
  assert.equal(await codex.isReadyForQueue("provider:native:codex:thread-1"), false);
  ctx.codexManager.liveByRawId.clear();

  await codex.runCommand("provider:native:codex:thread-1", "compact", {});
  await codex.runCommand("provider:native:codex:thread-1", "revert", { turnId: "t1" });
  assert.ok(ctx.calls.some((c) => c[0] === "codex.compactThread"));
  assert.ok(ctx.calls.some((c) => c[0] === "codex.revertThread" && c[2].beforeTurnId === "t1"));

  await claude.runCommand("provider:native:claude:sess-1", "status", { args: "--verbose" });
  assert.ok(ctx.calls.some((c) => c[0] === "claude.sendMessage" && c[2].text === "/status --verbose"));
  await assert.rejects(() => claude.runCommand("provider:native:claude:sess-1", "revert", {}), /Codex threads/);

  await claude.updateAnnotations("provider:native:claude:sess-1", { title: "New C", model: "claude-sonnet-4-6" }, { title: "New C", archived: true });
  assert.ok(ctx.calls.some((c) => c[0] === "claude.renameSession" && c[2] === "New C"));
  assert.ok(ctx.calls.some((c) => c[0] === "claude.setArchived" && c[2] === true));
  assert.equal(ctx.providerAnnotations.get("provider:native:claude:sess-1").model, "claude-sonnet-4-6");
});

test("desktopAdapter sendMessage invalidates preview caches and resolveHandoffCwd prioritizes explicit > workspace > home", async () => {
  const ctx = makeStubDeps();
  const gem = ctx.registry.forConversation("gem-1");
  assert.equal(await gem.isReadyForQueue("gem-1"), true);

  await gem.sendMessage("gem-1", { prompt: "hello" });
  assert.equal(ctx.desktopFeedPreviews.has("gem-1"), false);
  assert.equal(ctx.transcriptCache.has("gem-1"), false);
  assert.equal(ctx.quickCache.has("gem-1"), false);

  await gem.updateAnnotations("gem-1", { title: "Renamed", model: "gemini-4-neon-high" }, {});
  assert.ok(ctx.calls.some((c) => c[0] === "ls" && c[1] === "UpdateConversation" && c[2].annotations.title === "Renamed"));
  assert.equal(ctx.providerAnnotations.get("gem-1").model, "gemini-4-neon-high");

  assert.equal(await ctx.registry.resolveHandoffCwd("gem-1", "D:\\Explicit"), "D:\\Explicit");
  assert.equal(await ctx.registry.resolveHandoffCwd("gem-1", ""), "D:\\Work\\ProjectA");
  assert.equal(await ctx.registry.resolveHandoffCwd("other-id", ""), "C:\\Users\\TestHome");
});

test("resolvePermission falls back to sendMessage on 409/404 when fallbackToMessage is true", async () => {
  const ctx = makeStubDeps();
  ctx.claudeManager.resolvePermission = async () => {
    throw Object.assign(new Error("Permission/question already resolved or expired"), { statusCode: 409 });
  };
  ctx.codexManager.resolvePermission = async () => {
    throw Object.assign(new Error("Approval/input request already resolved or expired"), { statusCode: 409 });
  };

  const claude = ctx.registry.forConversation("provider:native:claude:sess-1");
  const claudeOut = await claude.resolvePermission("provider:native:claude:sess-1", {
    requestId: "askq:1",
    cancelled: false,
    fallbackToMessage: true,
    formattedAnswer: "Documents\\Codex old dated dirs",
  });
  assert.equal(claudeOut.ok, true);
  assert.equal(claudeOut.resolvedPopup, false);
  assert.equal(claudeOut.queuedMessage, true);
  assert.ok(ctx.calls.some((c) => c[0] === "claude.sendMessage" && c[2].text.includes("Codex old dated dirs")));

  const codex = ctx.registry.forConversation("provider:native:codex:thread-1");
  const codexOut = await codex.resolvePermission("provider:native:codex:thread-1", {
    requestId: "askq:2",
    cancelled: false,
    fallbackToMessage: true,
    answers: { q1: ["Option B"] },
  });
  assert.equal(codexOut.queuedMessage, true);
  assert.ok(ctx.calls.some((c) => c[0] === "codex.sendMessage" && c[2].text === "Option B"));

  // Without fallbackToMessage, 409 must still propagate cleanly
  await assert.rejects(() => claude.resolvePermission("provider:native:claude:sess-1", { requestId: "req-x" }), /expired/);
});
