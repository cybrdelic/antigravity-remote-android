import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { AcpManager } from "../acp-manager.mjs";
import { CodexManager, codexConvId } from "../codex-manager.mjs";
import { ClaudeManager, claudeConvId } from "../claude-manager.mjs";
import { MessageQueueManager } from "../message-queue.mjs";
import { buildHandoffPrompt } from "../conversation-tools.mjs";

test("AcpManager handles permission/question requests, emits SSE events, and resolves cleanly", async () => {
  const events = [];
  const acp = new AcpManager({ onEvent: (ev) => events.push(ev), storePath: "" });
  const sent = [];
  acp.sendRaw = (obj) => sent.push(obj);

  const convId = "acp:raw_1";
  const sess = {
    id: convId,
    rawSid: "raw_1",
    source: "acp",
    cwd: process.cwd(),
    projectId: "proj",
    title: "ACP Test",
    summary: "Testing ACP",
    createTime: new Date().toISOString(),
    updateTime: new Date().toISOString(),
    runState: "RUN_STATE_RUNNING",
    activeModel: "gemini-4-neon-high",
    currentFocus: "",
    lastReplySnippet: "",
    stoppedMidTurn: false,
    stopReason: "",
    hasCompletedTurn: false,
    activeSteps: [],
    pendingPermissions: new Map(),
    items: [],
    context: {
      activeModel: "gemini-4-neon-high",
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
  acp.sessions.set(convId, sess);
  acp.byRawSid.set("raw_1", convId);

  acp.handleIncomingMessage({
    id: 501,
    method: "session/request_permission",
    params: {
      sessionId: "raw_1",
      title: "Select target",
      questions: [{
        id: "arch",
        header: "Target",
        question: "Which target?",
        isMultiSelect: true,
        options: [{ label: "Android", description: "APK build" }, { label: "Bridge", description: "Node daemon" }],
      }],
    },
  });

  acp.handleIncomingMessage({
    id: 502,
    method: "session/request_permission",
    params: {
      sessionId: "raw_1",
      toolCall: { title: "Run build.ps1", kind: "execute" },
      options: [{ optionId: "allow_once", name: "Allow", kind: "allow_once" }],
    },
  });

  assert.equal(sess.pendingPermissions.size, 2);
  const tr1 = acp.getTranscriptPayload(convId);
  assert.equal(tr1.pendingPermissions.length, 2);
  assert.equal(tr1.pendingPermissions[0].kind, "question");
  assert.equal(tr1.pendingPermissions[0].questions[0].isMultiSelect, true);
  assert.equal(tr1.pendingPermissions[1].kind, "approval");
  assert.ok(events.some((e) => e.type === "permission_request" && e.convId === convId && e.kind === "question"));
  assert.ok(events.some((e) => e.type === "transcript_dirty" && e.convId === convId));

  const out1 = acp.resolvePermission(convId, "501", { answers: { arch: ["Android", "Bridge"] } });
  assert.equal(out1.ok, true);
  assert.equal(out1.resolvedPopup, true);
  assert.deepEqual(sent[0].result, { outcome: "selected", answers: { arch: ["Android", "Bridge"] } });
  assert.equal(acp.getTranscriptPayload(convId).pendingPermissions.length, 1);

  const out2 = acp.resolvePermission(convId, "502", { optionId: "allow_once" });
  assert.equal(out2.ok, true);
  assert.deepEqual(sent[1].result, { outcome: { outcome: "selected", optionId: "allow_once" } });
  assert.equal(acp.getTranscriptPayload(convId).pendingPermissions.length, 0);
  assert.throws(() => acp.resolvePermission(convId, "502", {}), (err) => err.statusCode === 409);
  assert.throws(() => acp.resolvePermission("acp:missing", "502", {}), (err) => err.statusCode === 404);
});

test("Multi-permission queues advance cleanly in both CodexManager and ClaudeManager", async () => {
  const codexSent = [];
  const codex = new CodexManager({ exe: process.execPath });
  codex.sendRaw = (m) => codexSent.push(m);
  const rawC = "thr_multi";
  const convC = codexConvId(rawC);
  const liveC = codex.ensureLiveSession(rawC);
  liveC.running = true;
  codex.handleServerRequest({
    id: 11,
    method: "item/commandExecution/requestApproval",
    params: { threadId: rawC, turnId: "t1", itemId: "cmd1", command: "dir" },
  });
  codex.handleServerRequest({
    id: 12,
    method: "item/tool/requestUserInput",
    params: { threadId: rawC, turnId: "t1", itemId: "q1", questions: [{ id: "choice", header: "Pick", question: "Pick one", options: [{ label: "A", description: "Desc A" }] }] },
  });
  assert.equal(liveC.pendingPermissions.size, 2);
  codex.resolvePermission(convC, "11", { optionId: "accept" });
  assert.equal(liveC.pendingPermissions.size, 1);
  assert.equal(codex.serializeConversation({ id: rawC, status: { type: "active", activeFlags: [] } }).telemetry.derivedState, "waiting_question");
  codex.resolvePermission(convC, "12", { answers: { choice: "A" } });
  assert.equal(liveC.pendingPermissions.size, 0);
  assert.deepEqual(codexSent[0].result, { decision: "accept" });
  assert.deepEqual(codexSent[1].result, { answers: { choice: { answers: ["A"] } } });

  const claude = new ClaudeManager({ executable: process.execPath });
  const rawCl = "cl_multi";
  const convCl = claudeConvId(rawCl);
  const liveCl = claude.ensureLiveSession(rawCl);
  const p1 = new Promise((resolve) => {
    liveCl.pendingPermissions.set("u1", { requestId: "u1", kind: "approval", toolName: "Bash", toolUseID: "u1", resolve });
  });
  const p2 = new Promise((resolve) => {
    liveCl.pendingPermissions.set("u2", { requestId: "u2", kind: "question", toolName: "AskUserQuestion", input: { questions: [{ question: "Confirm?", options: [] }] }, toolUseID: "u2", resolve });
  });
  assert.equal(liveCl.pendingPermissions.size, 2);
  claude.resolvePermission(convCl, "u1", { optionId: "allow" });
  assert.equal(liveCl.pendingPermissions.size, 1);
  claude.resolvePermission(convCl, "u2", { answers: { "Confirm?": "Yes" } });
  assert.equal(liveCl.pendingPermissions.size, 0);
  assert.equal((await p1).behavior, "allow");
  assert.equal((await p2).updatedInput.answers["Confirm?"], "Yes");
});

test("ClaudeManager.readModelCatalog annotates models, computes revision hash, and succeeds offline/live", async () => {
  const cm = new ClaudeManager({ executable: process.execPath });
  const live = cm.ensureLiveSession("cl_cat");
  live.query = {
    supportedModels: async () => ([
      { value: "default", displayName: "Default (recommended)", description: "Opus", supportsEffort: true, supportedEffortLevels: ["low", "medium", "high"] },
      { value: "opus", displayName: "Opus 5.5", description: "Primary", supportsEffort: true, supportedEffortLevels: ["low", "medium", "high", "xhigh"] },
      { value: "fable", displayName: "Fable 5.2", description: "Heavy", supportsEffort: true, supportedEffortLevels: ["high", "max"] },
    ]),
  };
  const cat = await cm.readModelCatalog(process.cwd());
  assert.equal(cat.id, "claude-code");
  assert.equal(cat.status, "ok");
  assert.equal(cat.launchEnabled, true);
  assert.equal(cat.selectionMode, "live_launch");
  assert.match(cat.revision, /^[0-9a-f]{24}$/);
  assert.equal(cat.models.length, 3);
  const fable = cat.models.find((m) => m.id === "fable");
  assert.match(fable.description, /Requires extra Claude usage credits/i);
});

test("AcpManager persists sessions across restarts and lazily runs session/load on continue", async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "cybr-acp-store-"));
  const storePath = path.join(dir, "acp-sessions.json");
  try {
    const acp1 = new AcpManager({ storePath });
    acp1.sessions.set("acp:raw_persist", {
      id: "acp:raw_persist",
      rawSid: "raw_persist",
      source: "acp",
      cwd: process.cwd(),
      projectId: "proj",
      title: "Persisted Chat",
      summary: "Summary",
      createTime: "2026-12-08T10:00:00.000Z",
      updateTime: "2026-12-08T10:05:00.000Z",
      pinned: true,
      starred: false,
      archived: false,
      runState: "RUN_STATE_RUNNING",
      activeModel: "gemini-4-neon-high",
      currentFocus: "",
      lastReplySnippet: "Done",
      stoppedMidTurn: false,
      stopReason: "",
      hasCompletedTurn: true,
      activeSteps: [],
      pendingPermissions: new Map(),
      items: [{ stepIndex: 0, kind: "assistant", text: "Hello from disk", isLive: true, wasStopped: false, activity: null, filesChanged: [], artifacts: [], media: [] }],
      loadedInChild: true,
      context: { activeModel: "gemini-4-neon-high", contextPct: 5 },
    });
    acp1.saveNow();

    const acp2 = new AcpManager({ storePath });
    const restored = acp2.sessions.get("acp:raw_persist");
    assert.ok(restored);
    assert.equal(restored.loadedInChild, false);
    assert.equal(restored.runState, "RUN_STATE_IDLE");
    assert.equal(restored.stoppedMidTurn, true);
    assert.equal(restored.activeModel, "gemini-4-neon-high");
    assert.equal(restored.pinned, true);
    assert.equal(restored.items.length, 1);
    assert.equal(restored.items[0].isLive, false);

    // Mock ensureInitialized + sendRequest to verify session/load & suppressReplayUpdates
    const calls = [];
    acp2.ensureInitialized = async () => {};
    acp2.sendRequest = async (method, params) => {
      calls.push({ method, params });
      if (method === "session/load") {
        // Simulate agy acp replaying chunks during load
        acp2.handleSessionUpdate({ sessionId: "raw_persist", update: { sessionUpdate: "agent_message_chunk", text: "DUPLICATE" } });
        return { sessionId: "raw_persist", models: { availableModels: [], currentModelId: "gemini-4-hydrogen-high" } };
      }
      return {};
    };
    await acp2.ensureSessionLoaded(restored);
    assert.equal(restored.loadedInChild, true);
    assert.equal(calls[0].method, "session/load");
    assert.equal(calls[1].method, "session/set_model");
    assert.equal(calls[1].params.modelId, "gemini-4-neon-high");
    assert.equal(restored.items.length, 1);
    assert.equal(restored.items[0].text, "Hello from disk");

    // Verify ACP search + diff tracking + referencedPaths
    acp2.handleSessionUpdate({
      sessionId: "raw_persist",
      update: {
        sessionUpdate: "tool_call",
        toolCallId: "tc_diff_1",
        kind: "edit",
        title: "Edit MainActivity.java",
        locations: [{ path: "src/MainActivity.java" }],
        content: [{ type: "diff", path: "src/MainActivity.java", oldText: "oldA\noldB", newText: "newA\nnewB\nnewC" }],
      },
    });
    const trAcp = acp2.getTranscriptPayload("acp:raw_persist");
    assert.equal(trAcp.filesChanged.length, 1);
    assert.equal(trAcp.filesChanged[0].addedLines, 3);
    assert.equal(trAcp.filesChanged[0].removedLines, 2);
    assert.ok(trAcp.referencedPaths.includes("src/MainActivity.java"));
    const searchHits = acp2.search("Hello from disk");
    assert.equal(searchHits.length, 1);
    assert.equal(searchHits[0].providerLabel, "Gemini (ACP)");
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("MessageQueueManager supports transient retry backoff and buildHandoffPrompt reads .items", () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "cybr-q-retry-"));
  try {
    const mq = new MessageQueueManager(path.join(dir, "queues.json"));
    const enq = mq.enqueue("conv_1", { prompt: "Run tests" });
    const popped1 = mq.popItem("conv_1");
    const r1 = mq.recordRetryOrPause("conv_1", popped1, { error: "ETIMEDOUT", maxAttempts: 3, baseDelayMs: 4000 });
    assert.equal(r1.paused, false);
    assert.equal(r1.attempts, 1);
    assert.equal(mq.canAttempt("conv_1"), false); // Waiting for backoff window

    const popped2 = mq.popItem("conv_1", popped1.id);
    const r2 = mq.recordRetryOrPause("conv_1", { ...popped2, attempts: 2 }, { error: "Still failing", maxAttempts: 3, baseDelayMs: 4000 });
    assert.equal(r2.paused, true);
    assert.equal(r2.attempts, 3);

    const handoff = buildHandoffPrompt({
      sourceTitle: "Hydrogen Thread",
      sourceProvider: "Antigravity Gemini",
      transcript: { items: [{ kind: "user", text: "[MOBILE_USER] Check auth" }, { kind: "assistant", text: "Verified token flow." }] },
    });
    assert.match(handoff, /- User: Check auth/);
    assert.match(handoff, /- Assistant: Verified token flow\./);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
