import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import fsp from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { EventEmitter } from "node:events";
import { PassThrough } from "node:stream";
import { createChatFeedCache } from "./chat-feed-cache.mjs";
import { createFeedCoordinator, detectRunningDesktopBackgroundTasks, enrichDesktopConversations, getActiveTaskLogMtimeMs } from "./feed-progress.mjs";
import {
  buildCascadeAskQuestionPayload,
  buildGeminiModelCandidates,
  buildModelPlaceholderMap,
  normalizeDesktopConversation,
  readDesktopLogIncremental,
  readLiveLsEnv,
  resolveAgentApiCommand,
} from "./gemini-helpers.mjs";
import { createDesktopTranscriptTools } from "./desktop-transcript.mjs";
import { CodexManager, codexConvId, detectCodexExternalActivityFromFile } from "./codex-manager.mjs";
import { ClaudeManager, claudeConvId } from "./claude-manager.mjs";

test("createFeedCoordinator invalidates feed scopes and forwards SSE events", () => {
  const invalidated = [];
  const emitted = [];
  const mockCache = { invalidate: (prefix = "") => invalidated.push(prefix) };
  const mockSse = { emit: (type, data) => emitted.push({ type, data }) };

  const coord = createFeedCoordinator({ readChatFeed: mockCache, sseHub: mockSse });
  coord.handleBridgeEvent({ type: "conversations_dirty", convId: "provider:native:codex:abc" });
  coord.handleBridgeEvent({ type: "turn_completed", convId: "provider:native:claude:def" });
  coord.handleBridgeEvent({ type: "transcript_dirty", convId: "abc12345" });

  assert.deepEqual(invalidated, ["codex:", "claude:"]);
  assert.equal(emitted.length, 3);
  assert.equal(emitted[1].type, "turn_completed");

  coord.notifyListChanged("conv-99", { extraEvents: ["transcript_dirty"] });
  assert.equal(invalidated[2], "");
  assert.equal(emitted[3].type, "transcript_dirty");
  assert.equal(emitted[4].type, "conversations_dirty");
});

test("createFeedCoordinator watchDirectory invalidates desktop preview cache on file writes", async () => {
  const dir = await fsp.mkdtemp(path.join(os.tmpdir(), "cybr-watch-"));
  const convId = "abc12345678";
  const logsDir = path.join(dir, convId, ".system_generated", "logs");
  await fsp.mkdir(logsDir, { recursive: true });

  const cache = createChatFeedCache({ freshMs: 10_000 });
  let fetches = 0;
  await cache("desktop:active", async () => {
    fetches += 1;
    return { count: fetches };
  });
  const cachedFirst = await cache("desktop:active", async () => {
    fetches += 1;
    return { count: fetches };
  });
  assert.equal(cachedFirst.data.count, 1);

  const previews = new Map([[convId, { preview: "stale snippet" }]]);
  const events = [];
  const coord = createFeedCoordinator({
    readChatFeed: cache,
    sseHub: { emit: (type, payload) => events.push({ type, payload }) },
    desktopFeedPreviews: previews,
  });

  const watcher = coord.watchDirectory({
    dir,
    scopePrefix: "desktop:",
    emitTranscriptDirty: true,
    delayMs: 40,
    extractConvId: (rel) => rel.split("/")[0] || "",
  });

  try {
    await fsp.writeFile(path.join(logsDir, "transcript.jsonl"), "{\"type\":\"PLANNER_RESPONSE\"}\n", "utf8");
    await new Promise((r) => setTimeout(r, 180));
    assert.equal(previews.has(convId), false);
    assert.ok(events.some((e) => e.type === "conversations_dirty" && e.payload.convId === convId));
    assert.ok(events.some((e) => e.type === "transcript_dirty" && e.payload.convId === convId));
    const afterWatch = await cache("desktop:active", async () => {
      fetches += 1;
      return { count: fetches };
    });
    assert.equal(afterWatch.data.count, 2);
  } finally {
    watcher?.close();
    await fsp.rm(dir, { recursive: true, force: true });
  }
});

test("enrichDesktopConversations preserves parsed focus, stepCount, and waiting states", () => {
  const quickCache = new Map();
  const desktopFeedPreviews = new Map([
    ["conv-tail", { preview: "Background preview text" }],
  ]);
  const calls = [];
  const parseQuick = (id, runState) => {
    calls.push({ id, runState });
    if (id === "conv-live") {
      return {
        derivedState: "running",
        statusLabel: "Working",
        isWorking: true,
        currentFocus: "Editing server.mjs",
        lastTool: "edit_file",
        stepCount: 7,
        lastReplySnippet: "",
      };
    }
    if (id === "conv-question") {
      return {
        derivedState: "waiting_question",
        statusLabel: "Input requested",
        statusDetail: "Which option?",
        isWorking: false,
        currentFocus: "Asking question",
        lastTool: "ask_question",
        stepCount: 4,
        lastReplySnippet: "Choose next step",
      };
    }
    return {
      derivedState: "completed",
      statusLabel: "Completed",
      isWorking: false,
      currentFocus: "",
      stepCount: 2,
      lastReplySnippet: "Parsed final reply",
    };
  };

  const rows = enrichDesktopConversations(
    [
      { id: "conv-question", state: { runState: "RUN_STATE_IDLE" } },
      { id: "conv-tail", state: { runState: "RUN_STATE_IDLE" } },
      { id: "conv-live", state: { runState: "RUN_STATE_RUNNING" } },
    ],
    {
      parseQuick,
      deriveStatusMetadata: (rs) => ({
        derivedState: rs === "RUN_STATE_RUNNING" ? "running" : "idle",
        statusLabel: rs === "RUN_STATE_RUNNING" ? "Working" : "Idle",
        currentFocus: "",
        statusDetail: "",
      }),
      quickCache,
      desktopFeedPreviews,
      maxQuickParse: 1,
    },
  );

  assert.equal(calls.length, 2);
  assert.equal(rows[0].telemetry.derivedState, "waiting_question");
  assert.equal(rows[0].telemetry.statusDetail, "Which option?");
  assert.equal(rows[0].telemetry.stepCount, 4);
  assert.equal(rows[1].telemetry.derivedState, "idle");
  assert.equal(rows[1].telemetry.lastReplySnippet, "Background preview text");
  assert.equal(rows[2].telemetry.derivedState, "running");
  assert.equal(rows[2].telemetry.currentFocus, "Editing server.mjs");
  assert.equal(rows[2].telemetry.stepCount, 7);
});

test("CodexManager and ClaudeManager emit conversations_dirty and expose live stepCount on serializeConversation", () => {
  const codexEvents = [];
  const codex = new CodexManager({ onEvent: (ev) => codexEvents.push(ev) });
  const rawCodexId = "thread-live-1";
  const cConvId = codexConvId(rawCodexId);
  codex.metaByRawId.set(rawCodexId, { id: rawCodexId, cwd: "C:/repo" });
  codex.handleNotification("turn/started", { threadId: rawCodexId, turn: { id: "t1" } });
  codex.handleNotification("item/started", {
    threadId: rawCodexId,
    item: { id: "i1", type: "commandExecution", command: "npm test" },
  });

  const serializedRunning = codex.serializeConversation({
    id: rawCodexId,
    preview: "Run tests",
    createdAt: 1700000000,
    updatedAt: 1700000010,
    status: { type: "active", activeFlags: [] },
  });
  assert.equal(serializedRunning.id, cConvId);
  assert.equal(serializedRunning.telemetry.derivedState, "running");
  assert.equal(serializedRunning.telemetry.isWorking, true);
  assert.equal(serializedRunning.telemetry.stepCount, 1);
  assert.equal(serializedRunning.telemetry.lastTool, "commandExecution");
  assert.ok(serializedRunning.telemetry.currentFocus.includes("npm test"));
  assert.ok(codexEvents.some((e) => e.type === "conversations_dirty" && e.convId === cConvId));

  codex.handleNotification("turn/completed", { threadId: rawCodexId, turn: { id: "t1", status: "completed" } });
  const serializedDone = codex.serializeConversation({
    id: rawCodexId,
    preview: "Tests passed",
    createdAt: 1700000000,
    updatedAt: 1700000020,
    status: { type: "idle", activeFlags: [] },
  });
  assert.equal(serializedDone.telemetry.derivedState, "idle");
  assert.equal(serializedDone.telemetry.isWorking, false);
  assert.equal(serializedDone.telemetry.stepCount, 1);

  const claudeEvents = [];
  const claude = new ClaudeManager({ onEvent: (ev) => claudeEvents.push(ev) });
  const rawClaudeId = "claude-sess-1";
  const clConvId = claudeConvId(rawClaudeId);
  const clLive = claude.ensureLiveSession(rawClaudeId);
  clLive.running = true;
  clLive.activeStartedMs = Date.now() - 2500;
  clLive.lastTool = "Bash";
  clLive.currentFocus = "Running Bash…";
  clLive.liveAssistant = {
    startedMs: clLive.activeStartedMs,
    text: "",
    thinking: "",
    steps: [{ name: "Bash", status: "RUNNING" }, { name: "Read", status: "COMPLETED" }],
  };

  const clSerialized = claude.serializeConversation({
    sessionId: rawClaudeId,
    cwd: "C:/repo",
    firstPrompt: "Check tests",
    lastModified: Date.now(),
  });
  assert.equal(clSerialized.id, clConvId);
  assert.equal(clSerialized.telemetry.derivedState, "running");
  assert.equal(clSerialized.telemetry.isWorking, true);
  assert.equal(clSerialized.telemetry.stepCount, 2);
  assert.equal(clSerialized.telemetry.lastTool, "Bash");
  assert.equal(clSerialized.telemetry.statusDetail, "Running Bash…");
});

test("createChatFeedCache invalidate preserves stale snapshot on slow reloads while immediately resolving fast reloads", async () => {
  const cache = createChatFeedCache({ freshMs: 10_000, staleMs: 120_000, budgetMs: 1000 });
  let step = 0;
  const first = await cache("codex:active", async () => ({ v: ++step }));
  assert.equal(first.available, true);
  assert.equal(first.delayed, false);
  assert.equal(first.data.v, 1);

  cache.invalidate("codex:");
  const fastAfterInvalidate = await cache("codex:active", async () => {
    await new Promise((r) => setTimeout(r, 15));
    return { v: ++step };
  });
  assert.equal(fastAfterInvalidate.available, true);
  assert.equal(fastAfterInvalidate.delayed, false);
  assert.equal(fastAfterInvalidate.data.v, 2);

  cache.invalidate("codex:");
  const slowAfterInvalidate = await cache("codex:active", async () => {
    await new Promise((r) => setTimeout(r, 500));
    return { v: ++step };
  });
  assert.equal(slowAfterInvalidate.available, true);
  assert.equal(slowAfterInvalidate.delayed, true);
  assert.equal(slowAfterInvalidate.data.v, 2);
});

test("enrichDesktopConversations overlays fresh disk mtime and pending turn activity when LS snapshot lags", () => {
  const nowMs = Date.UTC(2026, 11, 8, 12, 0, 10);
  const oldLsIso = new Date(nowMs - 15_000).toISOString();
  const freshDiskMs = nowMs - 2_000;
  const seenStates = [];

  const rows = enrichDesktopConversations(
    [{ id: "desktop-lag-1", state: { runState: "RUN_STATE_IDLE", updateTime: oldLsIso } }],
    {
      parseQuick: (_id, rs) => {
        seenStates.push(rs);
        return {
          derivedState: rs === "RUN_STATE_RUNNING" ? "running" : "idle",
          statusLabel: rs === "RUN_STATE_RUNNING" ? "Working" : "Idle",
          isWorking: rs === "RUN_STATE_RUNNING",
          currentFocus: rs === "RUN_STATE_RUNNING" ? "Running npm test…" : "",
          stepCount: 3,
          logMtimeMs: freshDiskMs,
          isPendingTurnActivity: true,
        };
      },
      deriveStatusMetadata: () => ({ derivedState: "idle", statusLabel: "Idle" }),
      quickCache: new Map(),
      desktopFeedPreviews: new Map(),
      nowMs,
    },
  );

  assert.deepEqual(seenStates, ["RUN_STATE_IDLE", "RUN_STATE_RUNNING"]);
  assert.equal(rows[0].state.runState, "RUN_STATE_RUNNING");
  assert.equal(rows[0].state.updateTime, new Date(freshDiskMs).toISOString());
  assert.equal(rows[0].telemetry.derivedState, "running");
  assert.equal(rows[0].telemetry.currentFocus, "Running npm test…");
  assert.equal(rows[0].telemetry.logMtimeMs, undefined);
  assert.equal(rows[0].telemetry.isPendingTurnActivity, undefined);
});

test("CodexManager handles split multi-chunk JSON lines and oversize line recovery cleanly", async () => {
  const child = new EventEmitter();
  child.stdin = new PassThrough();
  child.stdout = new PassThrough();
  child.kill = () => {};
  const codex = new CodexManager({
    exe: process.execPath,
    timeoutMs: 2000,
    spawnProcess: () => child,
  });

  child.stdin.on("data", (buf) => {
    const lines = buf.toString("utf8").split(/\r?\n/).filter(Boolean);
    for (const line of lines) {
      const req = JSON.parse(line);
      if (req.method === "initialize") {
        const resp = JSON.stringify({ id: req.id, result: { userAgent: "mock" } }) + "\n";
        // Deliver split across multiple chunks
        child.stdout.write(resp.slice(0, 12));
        queueMicrotask(() => child.stdout.write(resp.slice(12)));
      } else if (req.method === "thread/list") {
        const resp = JSON.stringify({ id: req.id, result: { data: [{ id: "t-split", preview: "Split OK" }], nextCursor: "" } }) + "\n";
        child.stdout.write(resp.slice(0, 8));
        child.stdout.write(resp.slice(8, 25));
        child.stdout.write(resp.slice(25));
      } else if (req.method === "thread/turns/list") {
        // Send >32MB oversize line with valid id prefix, followed by normal line
        const prefix = `{"id":${req.id},"result":{"big":"`;
        child.stdout.write(prefix);
        const pad = Buffer.alloc(1024 * 1024, 97);
        for (let i = 0; i < 34; i++) child.stdout.write(pad);
        child.stdout.write('"}}\n');
      }
    }
  });

  const listRes = await codex.listThreads({ limit: 5 });
  assert.equal(listRes.rows.length, 1);
  assert.equal(listRes.rows[0].annotations.title, "Split OK");

  await assert.rejects(
    codex.sendRequest("thread/turns/list", { threadId: "t-split" }, 5000),
    /Oversize Codex RPC response/,
  );

  // Stream remains clean for subsequent calls
  const listAgain = await codex.listThreads({ limit: 5 });
  assert.equal(listAgain.rows[0].annotations.title, "Split OK");
});

test("detectRunningDesktopBackgroundTasks tracks active non-daemon tasks after intermediate status replies", async () => {
  const convDir = await fsp.mkdtemp(path.join(os.tmpdir(), "cybr-bgtask-"));
  const tasksDir = path.join(convDir, ".system_generated", "tasks");
  await fsp.mkdir(tasksDir, { recursive: true });
  await fsp.writeFile(path.join(tasksDir, "task-241.log"), "building...\n", "utf8");
  await fsp.writeFile(path.join(tasksDir, "task-daemon.log"), "listening\n", "utf8");

  const baseRows = [
    {
      step_index: 239,
      type: "PLANNER_RESPONSE",
      tool_calls: [{ name: "run_command", args: { IsDaemon: true, toolSummary: "Start daemon" } }],
    },
    {
      step_index: 239,
      type: "GENERIC",
      status: "RUNNING",
      content: "Tool is running as a background task with task id: conv/task-daemon\nLog: ...",
    },
    {
      step_index: 240,
      type: "PLANNER_RESPONSE",
      tool_calls: [{ name: "run_command", args: { toolSummary: "Rebuild and test RTX" } }],
    },
    {
      step_index: 241,
      type: "GENERIC",
      status: "RUNNING",
      content: "Tool is running as a background task with task id: conv/task-241\nTask logs: ...",
    },
    {
      step_index: 242,
      type: "PLANNER_RESPONSE",
      content: "Testing 3x3 importance dilation on RTX now.",
    },
  ];

  try {
    const active = detectRunningDesktopBackgroundTasks(baseRows, {
      convDir,
      formatToolPresentGerund: (_n, args) => `Running ${args.toolSummary}`,
    });
    assert.equal(active.runningTasks.length, 1);
    assert.equal(active.runningTasks[0].taskId, "conv/task-241");
    assert.equal(active.runningTasks[0].focus, "Running Rebuild and test RTX");
    assert.ok(active.latestTaskMtimeMs > 0);

    // Promote RUN_STATE_RUNNING inside enrichDesktopConversations even when LS reports RUN_STATE_IDLE & matching timestamp
    const enriched = enrichDesktopConversations(
      [{ id: "conv", state: { runState: "RUN_STATE_IDLE", updateTime: new Date().toISOString() } }],
      {
        parseQuick: () => ({
          derivedState: "running",
          statusLabel: "Working",
          isWorking: true,
          currentFocus: active.runningTasks[0].focus,
          stepCount: 243,
          logMtimeMs: active.latestTaskMtimeMs,
        }),
        deriveStatusMetadata: () => ({ derivedState: "idle", statusLabel: "Idle" }),
        quickCache: new Map(),
        desktopFeedPreviews: new Map(),
      },
    );
    assert.equal(enriched[0].state.runState, "RUN_STATE_RUNNING");
    assert.equal(enriched[0].telemetry.derivedState, "running");
    assert.equal(enriched[0].telemetry.isWorking, true);

    // Once SYSTEM_MESSAGE reports completion, active background tasks drop to 0
    const completedRows = [
      ...baseRows,
      {
        step_index: 243,
        type: "SYSTEM_MESSAGE",
        content: 'Task id "conv/task-241" finished with result:\nCommand exited with code 0.',
      },
    ];
    const done = detectRunningDesktopBackgroundTasks(completedRows, { convDir });
    assert.equal(done.runningTasks.length, 0);
  } finally {
    await fsp.rm(convDir, { recursive: true, force: true });
  }
});

test("detectCodexExternalActivityFromFile detects active external CLI/IDE turns and clears when completed", async () => {
  const dir = await fsp.mkdtemp(path.join(os.tmpdir(), "cybr-codex-ext-"));
  const file = path.join(dir, "rollout.jsonl");
  try {
    await fsp.writeFile(
      file,
      [
        JSON.stringify({ type: "event_msg", timestamp: new Date().toISOString(), payload: { type: "task_started" } }),
        JSON.stringify({ type: "response_item", timestamp: new Date().toISOString(), payload: { type: "function_call", call_id: "c1", name: "shell_command" } }),
      ].join("\n") + "\n",
      "utf8",
    );
    const active = await detectCodexExternalActivityFromFile(file, Date.now());
    assert.equal(active.working, true);
    assert.equal(active.openCallCount, 1);
    assert.equal(active.focus, "Running shell_command…");

    await fsp.appendFile(
      file,
      [
        JSON.stringify({ type: "response_item", timestamp: new Date().toISOString(), payload: { type: "function_call_output", call_id: "c1", output: "ok" } }),
        JSON.stringify({ type: "event_msg", timestamp: new Date().toISOString(), payload: { type: "task_complete" } }),
      ].join("\n") + "\n",
      "utf8",
    );
    const done = await detectCodexExternalActivityFromFile(file, Date.now());
    assert.equal(done.working, false);
    assert.equal(done.openCallCount, 0);
  } finally {
    await fsp.rm(dir, { recursive: true, force: true });
  }
});

test("detectRunningDesktopBackgroundTasks aligns update_steps/update_focus GENERIC rows and keeps 15m quiet task active", async () => {
  const convDir = await fsp.mkdtemp(path.join(os.tmpdir(), "cybr-align-"));
  const tasksDir = path.join(convDir, ".system_generated", "tasks");
  await fsp.mkdir(tasksDir, { recursive: true });
  const daemonLog = path.join(tasksDir, "task-daemon.log");
  const buildLog = path.join(tasksDir, "task-1518.log");
  await fsp.writeFile(daemonLog, "serving\n", "utf8");
  await fsp.writeFile(buildLog, "baking lightmaps...\n", "utf8");

  const nowMs = Date.now();
  const sixMinAgo = new Date(nowMs - 6 * 60_000);
  await fsp.utimes(buildLog, sixMinAgo, sixMinAgo);
  await fsp.utimes(daemonLog, sixMinAgo, sixMinAgo);

  const rows = [
    {
      step_index: 1515,
      type: "PLANNER_RESPONSE",
      tool_calls: [
        { name: "update_steps", args: { steps: "[]" } },
        { name: "update_focus", args: { focus: "Baking shader cache" } },
        { name: "run_command", args: { IsDaemon: false, toolSummary: "Bake Mk18 render lighting" } },
      ],
    },
    { step_index: 1516, type: "GENERIC", status: "DONE", content: "ok" },
    { step_index: 1517, type: "GENERIC", status: "DONE", content: "ok" },
    { step_index: 1518, type: "GENERIC", status: "RUNNING", content: "Tool is running as a background task with task id: conv/task-1518" },
    {
      step_index: 1519,
      type: "PLANNER_RESPONSE",
      tool_calls: [
        { name: "update_focus", args: { focus: "Daemon step" } },
        { name: "run_command", args: { IsDaemon: true, toolSummary: "Dev server" } },
      ],
    },
    { step_index: 1520, type: "GENERIC", status: "DONE", content: "ok" },
    { step_index: 1521, type: "GENERIC", status: "RUNNING", content: "Tool is running as a background task with task id: conv/task-daemon" },
  ];

  try {
    assert.ok(getActiveTaskLogMtimeMs(convDir, "conv/task-1518", { nowMs }) > 0);
    const active = detectRunningDesktopBackgroundTasks(rows, {
      convDir,
      nowMs,
      formatToolPresentGerund: (_n, args) => `Running ${args.toolSummary}`,
    });
    assert.equal(active.runningTasks.length, 1);
    assert.equal(active.runningTasks[0].taskId, "conv/task-1518");
    assert.equal(active.runningTasks[0].focus, "Running Bake Mk18 render lighting");

    // Verify long-lived background tasks >25 rows before tail stay active while killed tasks stay stopped
    await fsp.writeFile(path.join(convDir, ".system_generated", "tasks", "task-123.log"), "old killed log\n", "utf8");
    const longRows = [
      {
        step_index: 123,
        type: "PLANNER_RESPONSE",
        tool_calls: [{ name: "run_command", args: { IsDaemon: false, toolSummary: "Killed run" } }],
      },
      { step_index: 124, type: "GENERIC", status: "RUNNING", content: "Tool is running as a background task with task id: conv/task-123" },
      { step_index: 125, type: "GENERIC", status: "DONE", content: 'Task "conv/task-123" cancelled.' },
      {
        step_index: 1515,
        type: "PLANNER_RESPONSE",
        tool_calls: [{ name: "run_command", args: { IsDaemon: false, toolSummary: "Long GPU training" } }],
      },
      { step_index: 1518, type: "GENERIC", status: "RUNNING", content: "Tool is running as a background task with task id: conv/task-1518" },
      ...Array.from({ length: 30 }, (_, idx) => ({ step_index: 1520 + idx, type: "PLANNER_RESPONSE", content: `Step ${idx}` })),
    ];
    const longActive = detectRunningDesktopBackgroundTasks(longRows, {
      convDir,
      nowMs,
      formatToolPresentGerund: (_n, args) => `Running ${args.toolSummary}`,
    });
    assert.equal(longActive.runningTasks.length, 1);
    assert.equal(longActive.runningTasks[0].taskId, "conv/task-1518");
  } finally {
    await fsp.rm(convDir, { recursive: true, force: true });
  }
});

test("gemini-helpers resolve direct exe, reload updated ls-env, map placeholders, and read logs incrementally", async () => {
  const dir = await fsp.mkdtemp(path.join(os.tmpdir(), "cybr-gem-"));
  try {
    const exePath = path.join(dir, "language_server.exe");
    const batPath = path.join(dir, "agentapi.bat");
    await fsp.writeFile(exePath, "", "utf8");
    await fsp.writeFile(batPath, `@echo off\r\n"${exePath}" agentapi %*\r\n`, "utf8");

    const resolved = resolveAgentApiCommand(batPath);
    assert.equal(resolved.direct, true);
    assert.equal(resolved.command, exePath);
    assert.deepEqual(resolved.prefixArgs, ["agentapi"]);

    const envPath = path.join(dir, "ls-env.json");
    await fsp.writeFile(envPath, JSON.stringify({ lsAddress: "127.0.0.1:1001", csrfToken: "tok1" }), "utf8");
    const firstEnv = readLiveLsEnv(envPath, { env: {} });
    assert.equal(firstEnv.lsAddress, "127.0.0.1:1001");

    const futureTime = new Date(Date.now() + 2000);
    await fsp.writeFile(envPath, JSON.stringify({ lsAddress: "127.0.0.1:2002", csrfToken: "tok2" }), "utf8");
    await fsp.utimes(envPath, futureTime, futureTime);
    const reloadedEnv = readLiveLsEnv(envPath, { env: {}, prevState: firstEnv });
    assert.equal(reloadedEnv.lsAddress, "127.0.0.1:2002");
    assert.equal(reloadedEnv.csrfToken, "tok2");
    assert.equal(reloadedEnv.reloaded, true);

    // Must still reload newer ls-env.json even when started with initial process env vars
    const seededEnvPath = path.join(dir, "ls-env-seeded.json");
    const staleProcessEnv = { ANTIGRAVITY_LS_ADDRESS: "127.0.0.1:3001", ANTIGRAVITY_CSRF_TOKEN: "tokA" };
    const seeded = readLiveLsEnv(seededEnvPath, { env: staleProcessEnv });
    assert.equal(seeded.lsAddress, "127.0.0.1:3001");
    assert.equal(seeded.csrfToken, "tokA");
    const laterTime = new Date(Date.now() + 3000);
    await fsp.writeFile(seededEnvPath, "\uFEFF" + JSON.stringify({ lsAddress: "127.0.0.1:3002", csrfToken: "tokB" }), "utf8");
    await fsp.utimes(seededEnvPath, laterTime, laterTime);
    const hotReloaded = readLiveLsEnv(seededEnvPath, { env: staleProcessEnv, prevState: seeded, force: true });
    assert.equal(hotReloaded.lsAddress, "127.0.0.1:3002");
    assert.equal(hotReloaded.csrfToken, "tokB");
    assert.equal(hotReloaded.reloaded, true);

    const placeholders = buildModelPlaceholderMap([
      { label: "Gemini 4 Neon (XHigh)", modelOrAlias: { model: "MODEL_PLACEHOLDER_M535" } },
    ]);
    assert.deepEqual(
      buildGeminiModelCandidates("gemini-4-neon-xhigh", () => "pro", placeholders),
      ["gemini-4-neon-xhigh", "MODEL_PLACEHOLDER_M535", "pro"],
    );

    const norm = normalizeDesktopConversation(
      { id: "g1", annotations: { title: "Shader Fix" } },
      { model: "gemini-4-neon-high", runState: "RUN_STATE_RUNNING", telemetry: { derivedState: "running" } },
    );
    assert.equal(norm.provider, "gemini");
    assert.equal(norm.providerLabel, "Gemini");
    assert.equal(norm.source, "desktop");
    assert.equal(norm.annotations.model, "gemini-4-neon-high");
    assert.equal(norm.telemetry.derivedState, "running");

    const convDir = path.join(dir, "g1");
    const logsDir = path.join(convDir, ".system_generated", "logs");
    await fsp.mkdir(logsDir, { recursive: true });
    const logPath = path.join(logsDir, "transcript.jsonl");
    await fsp.writeFile(
      logPath,
      [
        JSON.stringify({ step_index: 0, type: "USER_INPUT", content: "Hello", truncated_fields: ["content"] }),
        JSON.stringify({ step_index: 1, type: "PLANNER_RESPONSE", content: "Working", truncated_fields: ["content"] }),
        JSON.stringify({ step_index: 2, type: "PLANNER_RESPONSE", content: "Recent", truncated_fields: ["content"] }),
      ].join("\n") + "\n",
      "utf8",
    );
    const cacheMap = new Map();
    const fullCalls = [];
    const mockReadFull = (_dir, needed) => {
      fullCalls.push(Array.from(needed).sort((a, b) => a - b));
      const m = new Map();
      for (const k of needed) m.set(k, { step_index: k, content: `full-${k}` });
      return m;
    };

    const firstRead = readDesktopLogIncremental({
      convId: "g1",
      convDir,
      logPath,
      cacheMap,
      recentFullOnly: true,
      recentRowWindow: 1,
      readFullLines: mockReadFull,
    });
    assert.equal(firstRead.rows.length, 3);
    assert.deepEqual(fullCalls[0], [2]);

    await fsp.appendFile(
      logPath,
      JSON.stringify({ step_index: 3, type: "PLANNER_RESPONSE", content: "Next", truncated_fields: ["content"] }) + "\n",
      "utf8",
    );
    const secondRead = readDesktopLogIncremental({
      convId: "g1",
      convDir,
      logPath,
      cacheMap,
      recentFullOnly: true,
      recentRowWindow: 1,
      readFullLines: mockReadFull,
    });
    assert.equal(secondRead.rows.length, 4);
    assert.deepEqual(fullCalls[1], [3]);
  } finally {
    await fsp.rm(dir, { recursive: true, force: true });
  }
});

test("buildCascadeAskQuestionPayload and desktop transcript preserve ask_question even when preceded by text", async () => {
  const step = {
    type: "CORTEX_STEP_TYPE_ASK_QUESTION",
    status: "CORTEX_STEP_STATUS_WAITING",
    metadata: {
      sourceTrajectoryStepInfo: {
        trajectoryId: "traj-1",
        stepIndex: 33,
      },
    },
    requestedInteraction: {
      askQuestion: {
        questions: [
          {
            question: "Which firearm archetype?",
            isMultiSelect: false,
            options: [
              { id: "1", text: "(Recommended) Semi-auto tactical shotgun" },
              { id: "2", text: "Precision chassis rifle" },
            ],
          },
          {
            question: "Extra notes?",
            isMultiSelect: false,
            options: [],
          },
        ],
      },
    },
  };
  const payload = buildCascadeAskQuestionPayload({
    cascadeId: "be46c271",
    step,
    answers: {
      "Which firearm archetype?": "Semi-auto tactical shotgun",
      "Extra notes?": "FDE finish",
    },
    cancelled: false,
  });
  assert.equal(payload.cascadeId, "be46c271");
  assert.equal(payload.interaction.trajectoryId, "traj-1");
  assert.equal(payload.interaction.stepIndex, 33);
  assert.equal(payload.interaction.askQuestion.cancelled, false);
  assert.deepEqual(payload.interaction.askQuestion.responses[0].selectedOptionIds, ["1"]);
  assert.equal(payload.interaction.askQuestion.responses[0].writeInResponse, "");
  assert.equal(payload.interaction.askQuestion.responses[1].writeInResponse, "FDE finish");
  assert.equal(payload.interaction.askQuestion.responses[1].skipped, false);

  const dir = await fsp.mkdtemp(path.join(os.tmpdir(), "cybr-desk-q-"));
  try {
    const convDir = path.join(dir, "qconv");
    const logsDir = path.join(convDir, ".system_generated", "logs");
    await fsp.mkdir(logsDir, { recursive: true });
    await fsp.writeFile(
      path.join(logsDir, "transcript.jsonl"),
      [
        JSON.stringify({ step_index: 0, type: "USER_INPUT", content: "<USER_REQUEST>\nHelp\n</USER_REQUEST>" }),
        JSON.stringify({
          step_index: 1,
          type: "PLANNER_RESPONSE",
          content: "Here are a few options before we proceed:",
          tool_calls: [{
            name: "ask_question",
            args: {
              questions: [{
                question: "Pick one?",
                is_multi_select: false,
                options: ["(Recommended) Shotgun", "Rifle"],
              }],
            },
          }],
        }),
      ].join("\n") + "\n",
      "utf8",
    );
    const tools = createDesktopTranscriptTools({
      brainRoot: dir,
      artifactCache: new Map(),
      quickCache: new Map(),
      transcriptCache: new Map(),
      logParseCache: new Map(),
    });
    const quick = tools.parseTranscriptQuick("qconv", "RUN_STATE_RUNNING");
    assert.equal(quick.derivedState, "waiting_input");
    const full = tools.parseTranscriptFull("qconv", -1, "RUN_STATE_RUNNING");
    assert.equal(full.derivedState, "waiting_input");
    assert.equal(full.items.at(-1).text, "Here are a few options before we proceed:");
    assert.equal(full.items.at(-1).activity.steps[0].kind, "question");
    assert.equal(full.items.at(-1).activity.steps[0].status, "WAITING");
  } finally {
    await fsp.rm(dir, { recursive: true, force: true });
  }
});
