import test from "node:test";
import assert from "node:assert/strict";
import { AcpManager } from "../acp-manager.mjs";
import { CodexManager, codexConvId } from "../codex-manager.mjs";
import { ClaudeManager, claudeConvId } from "../claude-manager.mjs";

test("AcpManager handles permission/question requests, emits SSE events, and resolves cleanly", async () => {
  const events = [];
  const acp = new AcpManager({ onEvent: (ev) => events.push(ev) });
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
