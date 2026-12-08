import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import fsp from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { EventEmitter } from "node:events";
import { PassThrough } from "node:stream";
import { createChatFeedCache } from "./chat-feed-cache.mjs";
import { createFeedCoordinator, enrichDesktopConversations } from "./feed-progress.mjs";
import { CodexManager, codexConvId } from "./codex-manager.mjs";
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
