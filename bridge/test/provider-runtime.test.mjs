import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { EventEmitter } from "node:events";
import { PassThrough } from "node:stream";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { claudeModels, createProviderModelService } from "../provider-models.mjs";
import { antigravityUsage, claudeUsage, readUsageCapture, writeUsageCapture } from "../provider-usage.mjs";
import { CodexManager, codexConvId, isValidCodexModelId, sanitizeCodexModel } from "../codex-manager.mjs";
import { ClaudeManager, claudeConvId, isValidClaudeCodeModelId, sanitizeClaudeCodeModel } from "../claude-manager.mjs";
import { aggregateAllProvidersUsage, parseClaudeSessionEvents, parseCodexSessionEvents } from "../usage-aggregator.mjs";
import { ClaudeImagePool, claudeRichItems, detectClaudeExternalActivity, extractClaudeMainChainFromJsonl, safeMarkdown } from "../claude-rich-history.mjs";
import { ProviderAnnotations } from "../provider-annotations.mjs";
import { MessageQueueManager } from "../message-queue.mjs";
import { executeGitAction, inspectGitRepos, validateWorkspaceAndFile } from "../git-workspace.mjs";

const execFileAsync = promisify(execFile);

test("claudeModels preserves [1m] variant IDs, efforts, descriptions, and launch capabilities", async () => {
  const models = claudeModels([
    {
      value: "claude-fable-5[1m]",
      displayName: "Opus 4.7 1M",
      description: "Most capable with 1M context",
      supportsEffort: true,
      supportedEffortLevels: ["low", "medium", "high", "xhigh", "max"],
    },
    { value: "bad id with spaces", displayName: "Invalid" },
  ]);
  assert.equal(models.length, 1);
  assert.equal(models[0].id, "claude-fable-5[1m]");
  assert.equal(models[0].label, "Opus 4.7 1M");
  assert.equal(models[0].description, "Most capable with 1M context");
  assert.deepEqual(models[0].efforts.map((e) => e.id), ["low", "medium", "high", "xhigh", "max"]);
  assert.equal(models[0].defaultEffort, "high");

  const svc = createProviderModelService({
    codex: async () => ({ id: "codex", status: "ok", source: "codex-app-server", reason: "none", launchEnabled: false, selectionMode: "preference_only", revision: "rev1", models: [{ id: "gpt-5.3-codex", label: "Codex", isDefault: true, efforts: [], defaultEffort: null }] }),
    claude: async () => ({ id: "claude-code", status: "ok", source: "claude-agent-sdk", reason: "none", launchEnabled: false, selectionMode: "preference_only", revision: "rev2", models }),
    launchEnabled: { codex: true, "claude-code": true },
  });
  const snap = await svc();
  assert.equal(snap.providers[0].launchEnabled, true);
  assert.equal(snap.providers[0].selectionMode, "live_launch");
  assert.equal(snap.providers[1].launchEnabled, true);
  assert.equal(snap.providers[1].models[0].id, "claude-fable-5[1m]");
});

test("claudeUsage normalizes SDKRateLimitEvent payloads and atomic usage capture roundtrip", async (t) => {
  const now = 1_800_000_000_000;
  const resets = now / 1000 + 3600;
  const u = claudeUsage({
    sdk_rate_limits: [
      { status: "allowed", rateLimitType: "five_hour", utilization: 0.425, resetsAt: resets },
      { status: "allowed_warning", rateLimitType: "seven_day", utilization: 0.81, resetsAt: resets + 86400 },
    ],
  }, now);
  assert.equal(u.status, "ok");
  assert.equal(u.source, "claude-agent-sdk");
  assert.equal(u.windows.length, 2);
  assert.equal(u.windows[0].usedPercent, 42.5);
  assert.equal(u.windows[1].usedPercent, 81);

  const dir = await fs.mkdtemp(path.join(os.tmpdir(), "cybr-usage-rt-"));
  t.after(() => fs.rm(dir, { recursive: true, force: true }));
  await writeUsageCapture("claude-code", {
    sdk_rate_limits: [{ status: "rejected", rateLimitType: "five_hour", resetsAt: Date.now() / 1000 + 600 }],
  }, dir);
  const loaded = await readUsageCapture("claude-code", dir);
  assert.equal(loaded.windows[0].usedPercent, 100);
});

test("CodexManager handles list preview titles, rich items, approvals, requestUserInput, steer, and lifecycle", async (t) => {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), "cybr-codex-mgr-"));
  t.after(() => fs.rm(dir, { recursive: true, force: true }));
  const ann = new ProviderAnnotations(path.join(dir, "annotations.json"));

  const sentRpcs = [];
  let child;
  const mgr = new CodexManager({
    exe: process.execPath,
    annotations: ann,
    spawnProcess: () => {
      child = new EventEmitter();
      child.stdin = new PassThrough();
      child.stdout = new PassThrough();
      child.kill = () => {};
      child.stdin.on("data", (buf) => {
        for (const line of String(buf).split(/\r?\n/)) {
          if (!line.trim()) continue;
          const msg = JSON.parse(line);
          sentRpcs.push(msg);
          queueMicrotask(() => {
            if (!msg.method) return;
            if (msg.method === "initialize") {
              child.stdout.write(JSON.stringify({ id: msg.id, result: {} }) + "\n");
            } else if (msg.method === "thread/list") {
              child.stdout.write(JSON.stringify({
                id: msg.id,
                result: {
                  data: [{
                    id: "thr_alpha",
                    preview: "Refactor login flow cleanly",
                    name: "",
                    model: "gpt-5.3-codex",
                    reasoningEffort: "high",
                    createdAt: 1700000000,
                    updatedAt: 1700000100,
                    cwd: dir,
                    gitInfo: { branch: "feat/auth" },
                  }],
                  nextCursor: null,
                },
              }) + "\n");
            } else if (msg.method === "thread/read") {
              child.stdout.write(JSON.stringify({
                id: msg.id,
                result: { thread: { id: "thr_alpha", preview: "Refactor login flow cleanly", model: "gpt-5.3-codex", cwd: dir } },
              }) + "\n");
            } else if (msg.method === "thread/turns/list") {
              child.stdout.write(JSON.stringify({
                id: msg.id,
                result: {
                  data: [
                    {
                      id: "turn_2",
                      status: "completed",
                      startedAt: 1700000050,
                      durationMs: 2500,
                      items: [
                        { id: "u2", type: "userMessage", content: [{ type: "text", text: "Fix bug" }] },
                        { id: "r2", type: "reasoning", summary: ["Checking auth middleware"], content: [] },
                        { id: "c2", type: "commandExecution", command: "rg -n login src/", cwd: dir, status: "completed", commandActions: [{ type: "search" }], aggregatedOutput: "src/auth.ts:12" },
                        { id: "f2", type: "fileChange", status: "completed", changes: [{ path: path.join(dir, "auth.ts"), kind: "update", diff: "-oldLine\n+newLine\n+secondLine" }] },
                        { id: "m2", type: "agentMessage", text: "Fixed auth bug cleanly." },
                      ],
                    },
                    {
                      id: "turn_1",
                      status: "completed",
                      startedAt: 1700000010,
                      durationMs: 1200,
                      items: [
                        { id: "u1", type: "userMessage", content: [{ type: "text", text: "Initial inspect" }] },
                        { id: "m1", type: "agentMessage", text: "Reading codebase." },
                      ],
                    },
                  ],
                  nextCursor: "older_cursor_1",
                },
              }) + "\n");
            } else if (msg.method === "thread/resume" || msg.method === "thread/name/set") {
              child.stdout.write(JSON.stringify({ id: msg.id, result: {} }) + "\n");
            } else if (msg.method === "turn/start") {
              child.stdout.write(JSON.stringify({ id: msg.id, result: { turn: { id: "turn_3" } } }) + "\n");
              // Emit a command approval + user input server request
              child.stdout.write(JSON.stringify({ id: 901, method: "item/commandExecution/requestApproval", params: { threadId: "thr_alpha", turnId: "turn_3", itemId: "cmd_9", command: "npm test" } }) + "\n");
              child.stdout.write(JSON.stringify({ id: 902, method: "item/tool/requestUserInput", params: { threadId: "thr_alpha", turnId: "turn_3", itemId: "q_9", questions: [{ id: "scope", header: "Target", question: "Run full suite?", options: [{ label: "Yes", description: "All tests" }] }] } }) + "\n");
            } else if (msg.method === "turn/steer" || msg.method === "turn/interrupt") {
              child.stdout.write(JSON.stringify({ id: msg.id, result: {} }) + "\n");
            } else if (msg.method === "account/rateLimits/read") {
              child.stdout.write(JSON.stringify({ id: msg.id, result: { rateLimits: { limitId: "codex", primary: { usedPercent: 12, windowDurationMins: 300, resetsAt: Date.now() / 1000 + 3600 } } } }) + "\n");
            }
          });
        }
      });
      return child;
    },
  });

  const { rows } = await mgr.listThreads();
  assert.equal(rows.length, 1);
  const convId = codexConvId("thr_alpha");
  assert.equal(rows[0].id, convId);
  assert.equal(rows[0].annotations.title, "Refactor login flow cleanly");
  assert.equal(rows[0].provider, "codex");

  const tr = await mgr.getTranscriptPayload(convId);
  assert.equal(tr.nextCursor, "older_cursor_1");
  // Chronological order: turn_1 before turn_2
  assert.equal(tr.items[0].text, "Initial inspect");
  assert.equal(tr.items[1].text, "Reading codebase.");
  assert.equal(tr.items[2].text, "Fix bug");
  assert.equal(tr.items[3].text, "Fixed auth bug cleanly.");
  assert.deepEqual(tr.items[3].activity.thoughts, ["Checking auth middleware"]);
  assert.equal(tr.items[3].activity.exploredCount, 1);
  assert.equal(tr.filesChanged[0].addedLines, 2);
  assert.equal(tr.filesChanged[0].removedLines, 1);

  await mgr.sendMessage(convId, { text: "Run tests", model: "gpt-5.3-codex", reasoningEffort: "high" });
  await new Promise((r) => setTimeout(r, 20));
  const trLive = await mgr.getTranscriptPayload(convId);
  assert.equal(trLive.pendingPermissions.length, 2);
  assert.equal(trLive.pendingPermissions[1].kind, "question");

  mgr.resolvePermission(convId, "901", { optionId: "acceptForSession" });
  mgr.resolvePermission(convId, "902", { answers: { scope: "Yes" } });
  const rpcReply901 = sentRpcs.find((x) => x.id === 901 && x.result);
  const rpcReply902 = sentRpcs.find((x) => x.id === 902 && x.result);
  assert.deepEqual(rpcReply901.result, { decision: "acceptForSession" });
  assert.deepEqual(rpcReply902.result, { answers: { scope: { answers: ["Yes"] } } });

  const usage = await mgr.readRateLimits();
  assert.equal(usage.windows[0].usedPercent, 12);
  mgr.stopClient();
});

test("claudeRichItems pairs tool_use + tool_result, extracts thinking, diffs, filesChanged, and preserves user prompts", () => {
  const convId = "provider:native:claude:" + "a".repeat(32);
  const pool = new ClaudeImagePool();
  const res = claudeRichItems([
    {
      type: "user",
      timestamp: "2026-12-07T10:00:00Z",
      message: { role: "user", content: "<system-reminder>Ignore wrapper</system-reminder>\nUpdate README please" },
    },
    {
      type: "assistant",
      timestamp: "2026-12-07T10:00:02Z",
      message: {
        role: "assistant",
        model: "claude-fable-5[1m]",
        usage: { input_tokens: 1200, cache_read_input_tokens: 4000, output_tokens: 300 },
        content: [
          { type: "thinking", thinking: "Inspecting README structure first." },
          { type: "tool_use", id: "tu_1", name: "Edit", input: { file_path: "C:\\repo\\README.md", old_string: "Old heading", new_string: "New heading\nSubtitle" } },
        ],
      },
    },
    {
      type: "user",
      timestamp: "2026-12-07T10:00:03Z",
      message: {
        role: "user",
        content: [{ type: "tool_result", tool_use_id: "tu_1", content: "Successfully edited file." }],
      },
    },
    {
      type: "assistant",
      timestamp: "2026-12-07T10:00:05Z",
      message: {
        role: "assistant",
        model: "claude-fable-5[1m]",
        content: [{ type: "text", text: "Updated README.md with the new subtitle." }],
      },
    },
  ], convId, pool);

  assert.equal(res.items.length, 2);
  assert.equal(res.items[0].kind, "user");
  assert.equal(res.items[0].text, "Update README please");
  assert.equal(res.items[1].kind, "assistant");
  assert.equal(res.items[1].model, "claude-fable-5[1m]");
  assert.deepEqual(res.items[1].activity.thoughts, ["Inspecting README structure first."]);
  assert.equal(res.items[1].activity.steps.length, 1);
  assert.equal(res.items[1].activity.steps[0].kind, "edit");
  assert.equal(res.items[1].activity.steps[0].output, "Successfully edited file.");
  assert.equal(res.items[1].activity.steps[0].addedLines, 2);
  assert.equal(res.items[1].activity.steps[0].removedLines, 1);
  assert.equal(res.filesChanged[0].name, "README.md");
  assert.equal(res.usageSummary.contextUsedTokens, 5500);
  assert.ok(!safeMarkdown("<system-reminder>Only hidden</system-reminder>"));
});

test("MessageQueueManager supports enqueue, edit, reorder, pause/resume, pop, requeueFront, and persistence", async () => {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), "cybr-queue-"));
  const filePath = path.join(dir, "queues.json");
  const convId = "provider:native:codex:" + "b".repeat(32);

  const q1 = new MessageQueueManager({ filePath });
  const a = q1.enqueue(convId, { text: "First prompt", mode: "send" });
  const b = q1.enqueue(convId, { text: "Second prompt", mode: "steer" });
  assert.equal(q1.getQueue(convId).items.length, 2);
  assert.equal(q1.getQueue(convId).items[0].id, a.item.id);

  q1.updateItem(convId, b.item.id, { direction: "up", text: "Second edited" });
  assert.equal(q1.getQueue(convId).items[0].id, b.item.id);
  assert.equal(q1.getQueue(convId).items[0].text, "Second edited");

  q1.setPaused(convId, true);
  assert.equal(q1.popItem(convId), null);
  q1.setPaused(convId, false);
  const popped = q1.popItem(convId);
  assert.equal(popped.text, "Second edited");
  assert.equal(q1.getQueue(convId).items.length, 1);

  q1.requeueFront(convId, popped);
  assert.equal(q1.getQueue(convId).items[0].id, b.item.id);

  const q2 = new MessageQueueManager({ filePath });
  assert.equal(q2.getQueue(convId).items.length, 2);
  assert.equal(q2.getQueue(convId).items[0].text, "Second edited");

  q2.removeItem(convId, a.item.id);
  assert.equal(q2.getQueue(convId).items.length, 1);
  q2.clearQueue(convId);
  assert.equal(q2.getQueue(convId).items.length, 0);
});

test("detectClaudeExternalActivity detects open external tool_use vs finished turns and respects includeSidechain", () => {
  const now = Date.now();
  const active = detectClaudeExternalActivity([
    { type: "user", timestamp: new Date(now - 3000).toISOString(), message: { role: "user", content: "Run tests" } },
    { type: "assistant", timestamp: new Date(now - 1000).toISOString(), message: { role: "assistant", stop_reason: null, content: [{ type: "tool_use", id: "t1", name: "Bash", input: { command: "npm test" } }] } },
  ], now - 500, now);
  assert.equal(active.working, true);
  assert.equal(active.openToolCount, 1);
  assert.ok(active.focus.includes("Bash"));

  const stale = detectClaudeExternalActivity([
    { type: "assistant", timestamp: new Date(now - 960000).toISOString(), message: { role: "assistant", stop_reason: null, content: [{ type: "tool_use", id: "t1", name: "Bash", input: {} }] } },
  ], now - 950000, now);
  assert.equal(stale.working, false);

  const done = detectClaudeExternalActivity([
    { type: "assistant", timestamp: new Date(now - 500).toISOString(), message: { role: "assistant", stop_reason: "end_turn", content: [{ type: "text", text: "All good" }] } },
  ], now - 200, now);
  assert.equal(done.working, false);

  const sidechain = claudeRichItems([
    { type: "user", isSidechain: true, timestamp: "2026-12-08T00:00:00Z", message: { role: "user", content: "Subagent task" } },
    { type: "assistant", isSidechain: true, timestamp: "2026-12-08T00:00:02Z", message: { role: "assistant", content: [{ type: "text", text: "Subagent answer" }] } },
  ], "c1", null, { includeSidechain: true });
  assert.equal(sidechain.items.length, 2);
  assert.equal(sidechain.items[1].text, "Subagent answer");
});

test("git-workspace inspects diffs/commits, executes stage/unstage/commit, and blocks traversal", async () => {
  const ws = await fs.mkdtemp(path.join(os.tmpdir(), "cybr-git-"));
  await execFileAsync("git", ["-C", ws, "init"]);
  await execFileAsync("git", ["-C", ws, "config", "user.email", "test@cybr.local"]);
  await execFileAsync("git", ["-C", ws, "config", "user.name", "Cybr Test"]);

  const f1 = path.join(ws, "app.txt");
  await fs.writeFile(f1, "line1\nline2\n");
  await execFileAsync("git", ["-C", ws, "add", "app.txt"]);
  await execFileAsync("git", ["-C", ws, "commit", "-m", "init commit"]);

  await fs.writeFile(f1, "line1\nline2-edited\nline3\n");
  const repos1 = await inspectGitRepos([ws]);
  assert.equal(repos1.length, 1);
  assert.equal(repos1[0].files[0].relPath, "app.txt");
  assert.equal(repos1[0].files[0].staged, false);
  assert.equal(repos1[0].recentCommits[0].message, "init commit");

  assert.throws(() => validateWorkspaceAndFile([ws], ws, "../../etc/passwd"), /outside workspace/);
  assert.throws(() => validateWorkspaceAndFile([ws], path.join(os.tmpdir(), "other"), "app.txt"), /outside/);

  await executeGitAction({ roots: [ws], workspace: ws, action: "stage", filePath: "app.txt" });
  const repos2 = await inspectGitRepos([ws]);
  assert.equal(repos2[0].stagedCount, 1);
  assert.equal(repos2[0].files[0].staged, true);

  await executeGitAction({ roots: [ws], workspace: ws, action: "unstage", filePath: "app.txt" });
  const repos3 = await inspectGitRepos([ws]);
  assert.equal(repos3[0].stagedCount, 0);

  await executeGitAction({ roots: [ws], workspace: ws, action: "commit", message: "second commit", stageAll: true });
  const repos4 = await inspectGitRepos([ws]);
  assert.equal(repos4[0].files.length, 0);
  assert.equal(repos4[0].recentCommits[0].message, "second commit");
});

test("CodexManager reconciles external inProgress turn and clears stale live.running + exposes compactThread", async () => {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), "cybr-codex-reconcile-"));
  let turnStatus = "inProgress";
  let onTurnDoneCount = 0;

  const mgr = new CodexManager({
    exe: process.execPath,
    annotations: new ProviderAnnotations(path.join(dir, "ann.json")),
    onTurnCompleted: () => { onTurnDoneCount++; },
    spawnProcess: () => {
      const child = new EventEmitter();
      child.stdout = new PassThrough();
      child.stderr = new PassThrough();
      child.stdin = new PassThrough();
      child.kill = () => {};
      let buf = "";
      child.stdin.on("data", (chunk) => {
        buf += chunk.toString("utf8");
        while (buf.includes("\n")) {
          const i = buf.indexOf("\n");
          const line = buf.slice(0, i);
          buf = buf.slice(i + 1);
          if (!line.trim()) continue;
          const msg = JSON.parse(line);
          queueMicrotask(() => {
            if (!msg.method) return;
            if (msg.method === "initialize") {
              child.stdout.write(JSON.stringify({ id: msg.id, result: {} }) + "\n");
            } else if (msg.method === "thread/list") {
              child.stdout.write(JSON.stringify({
                id: msg.id,
                result: { data: [{ id: "thr_ext", preview: "External CLI thread", model: "gpt-5.3-codex", cwd: dir, updatedAt: 1700000200 }], nextCursor: null },
              }) + "\n");
            } else if (msg.method === "thread/read") {
              child.stdout.write(JSON.stringify({
                id: msg.id,
                result: { thread: { id: "thr_ext", preview: "External CLI thread", model: "gpt-5.3-codex", cwd: dir } },
              }) + "\n");
            } else if (msg.method === "thread/turns/list") {
              child.stdout.write(JSON.stringify({
                id: msg.id,
                result: {
                  data: [{
                    id: "t_ext_1",
                    status: turnStatus,
                    startedAt: Math.floor(Date.now() / 1000) - 4,
                    items: [{ id: "u_e1", type: "userMessage", content: [{ type: "text", text: "Hello" }] }],
                  }],
                  nextCursor: null,
                },
              }) + "\n");
            } else if (msg.method === "thread/compact/start" || msg.method === "review/start") {
              child.stdout.write(JSON.stringify({ id: msg.id, result: {} }) + "\n");
            }
          });
        }
      });
      return child;
    },
  });

  await mgr.listThreads();
  const convId = codexConvId("thr_ext");
  const tr1 = await mgr.getTranscriptPayload(convId);
  assert.equal(tr1.derivedState, "running");
  assert.equal(tr1.statusLabel, "Working");
  assert.equal(tr1.isWorking, true);

  // Now simulate stale live.running while persisted turn became completed
  const live = mgr.ensureLiveSession("thr_ext");
  live.running = true;
  turnStatus = "completed";
  const tr2 = await mgr.getTranscriptPayload(convId);
  assert.equal(tr2.derivedState, "idle");
  assert.equal(tr2.isWorking, false);

  const cmp = await mgr.compactThread(convId);
  assert.equal(cmp.ok, true);
  assert.equal(cmp.command, "compact");

  await mgr.setSessionConfig(convId, { model: "gpt-5.4", effort: "high", approvalMode: "auto" });
  const tr3 = await mgr.getTranscriptPayload(convId);
  assert.equal(tr3.context.activeModel, "gpt-5.4");
  assert.equal(tr3.conversation.telemetry.reasoningEffort, "high");
  mgr.stopClient();
});

test("cross-provider model guard rejects Antigravity/Gemini/Codex models for Claude Code and filters <synthetic>", () => {
  assert.equal(isValidClaudeCodeModelId("claude-fable-5[1m]"), true);
  assert.equal(isValidClaudeCodeModelId("fable"), true);
  assert.equal(isValidClaudeCodeModelId("default"), true);
  assert.equal(isValidClaudeCodeModelId("claude-opus-5-5-high"), false);
  assert.equal(isValidClaudeCodeModelId("gemini-4-neon-high"), false);
  assert.equal(isValidClaudeCodeModelId("gpt-5.3-codex"), false);
  assert.equal(isValidClaudeCodeModelId("<synthetic>"), false);
  assert.equal(sanitizeClaudeCodeModel("claude-opus-5-5-high", "claude-fable-5[1m]"), "claude-fable-5[1m]");

  assert.equal(isValidCodexModelId("gpt-5.3-codex"), true);
  assert.equal(isValidCodexModelId("claude-fable-5[1m]"), false);
  assert.equal(isValidCodexModelId("orchestrator"), false);
  assert.equal(sanitizeCodexModel("claude-opus-5-5-high", "gpt-5.4"), "gpt-5.4");

  const rich = claudeRichItems([
    { type: "user", uuid: "u1", timestamp: "2026-12-08T09:00:00Z", message: { role: "user", content: "hi" } },
    { type: "assistant", uuid: "a1", timestamp: "2026-12-08T09:00:01Z", message: { role: "assistant", model: "claude-sonnet-4-6", content: [{ type: "text", text: "hello" }] } },
    { type: "assistant", uuid: "a2", timestamp: "2026-12-08T09:00:02Z", message: { role: "assistant", model: "<synthetic>", content: [{ type: "text", text: "API Error" }] } },
  ]);
  assert.equal(rich.usageSummary.activeModel, "claude-sonnet-4-6");
  assert.equal(rich.items[1].model, "claude-sonnet-4-6");

  const richSynthOnly = claudeRichItems([
    { type: "user", uuid: "u1", timestamp: "2026-12-08T09:00:00Z", message: { role: "user", content: "hi" } },
    { type: "assistant", uuid: "a2", timestamp: "2026-12-08T09:00:02Z", message: { role: "assistant", model: "<synthetic>", content: [{ type: "text", text: "API Error" }] } },
  ]);
  assert.equal(richSynthOnly.usageSummary.activeModel, "claude");
  assert.equal(richSynthOnly.items[1].model, "claude");
});

test("claudeUsage extracts unifiedWindows (five_hour and seven_day) alongside top-level rateLimitType", () => {
  const res = claudeUsage({
    sdk_rate_limits: [{
      status: "allowed",
      rateLimitType: "five_hour",
      resetsAt: 1796741400,
      unifiedWindows: {
        five_hour: { utilization: 0, resetsAt: 1796741400, status: "allowed" },
        seven_day: { utilization: 0.03, resetsAt: 1797271200, status: "allowed" },
      },
    }],
  }, 1_796_730_000_000);
  assert.equal(res.status, "ok");
  assert.equal(res.windows.length, 2);
  assert.equal(res.windows[0].id, "five_hour");
  assert.equal(res.windows[0].usedPercent, 0);
  assert.equal(res.windows[1].id, "seven_day");
  assert.equal(res.windows[1].usedPercent, 3);
});

test("usage-aggregator deduplicates Codex cumulative totals and Claude streaming message chunks across providers", async () => {
  const now = Date.parse("2026-12-08T10:00:00Z");
  const codexRaw = [
    JSON.stringify({ timestamp: "2026-12-08T09:00:00Z", type: "turn_context", payload: { model: "gpt-5.3-codex" } }),
    JSON.stringify({ timestamp: "2026-12-08T09:00:01Z", type: "event_msg", payload: { type: "user_message" } }),
    JSON.stringify({ timestamp: "2026-12-08T09:00:05Z", type: "event_msg", payload: { type: "token_count", info: { total_token_usage: { input_tokens: 1000, cached_input_tokens: 200, output_tokens: 100 } } } }),
    JSON.stringify({ timestamp: "2026-12-08T09:00:06Z", type: "event_msg", payload: { type: "token_count", info: { total_token_usage: { input_tokens: 1000, cached_input_tokens: 200, output_tokens: 100 } } } }),
  ].join("\n");
  const codexEvs = parseCodexSessionEvents(codexRaw, now);
  assert.equal(codexEvs.filter((e) => !e.user).length, 1);
  assert.equal(codexEvs[1].inTok, 800);
  assert.equal(codexEvs[1].cacheTok, 200);
  assert.equal(codexEvs[1].outTok, 100);

  const claudeRaw = [
    JSON.stringify({ timestamp: "2026-12-08T09:10:00Z", type: "user", message: { role: "user", content: "go" } }),
    JSON.stringify({ timestamp: "2026-12-08T09:10:02Z", type: "assistant", message: { id: "msg_1", model: "claude-fable-5[1m]", usage: { input_tokens: 10, output_tokens: 5, cache_read_input_tokens: 0 } } }),
    JSON.stringify({ timestamp: "2026-12-08T09:10:04Z", type: "assistant", message: { id: "msg_1", model: "claude-fable-5[1m]", usage: { input_tokens: 10, output_tokens: 50, cache_read_input_tokens: 100 } } }),
  ].join("\n");
  const claudeEvs = parseClaudeSessionEvents(claudeRaw, now);
  assert.equal(claudeEvs.filter((e) => !e.user).length, 1);
  assert.equal(claudeEvs[1].outTok, 50);

  const tmp = await fs.mkdtemp(path.join(os.tmpdir(), "cybr-usage-agg-"));
  const codexDir = path.join(tmp, "codex");
  const claudeDir = path.join(tmp, "claude");
  await fs.mkdir(codexDir, { recursive: true });
  await fs.mkdir(claudeDir, { recursive: true });
  await fs.writeFile(path.join(codexDir, "rollout-1.jsonl"), codexRaw, "utf8");
  await fs.writeFile(path.join(claudeDir, "sess-1.jsonl"), claudeRaw, "utf8");

  const summary = aggregateAllProvidersUsage({
    brainRoot: path.join(tmp, "missing-brain"),
    codexSessionsRoot: codexDir,
    claudeProjectsRoot: claudeDir,
    claudePlan: "Claude Pro",
    now,
  });
  assert.equal(summary.conversationCount, 2);
  assert.equal(summary.byProvider.length, 3);
  const codexProv = summary.byProvider.find((p) => p.id === "codex");
  const claudeProv = summary.byProvider.find((p) => p.id === "claude");
  assert.equal(codexProv.window5h.totalTokens, 900);
  assert.equal(claudeProv.window5h.totalTokens, 60);
  assert.equal(claudeProv.plan, "Claude Pro");
});

test("antigravityUsage normalizes GetUserStatus + RetrieveUserQuotaSummary (5h and weekly) quota pools", () => {
  const res = antigravityUsage({
    userStatus: {
      planStatus: {
        planInfo: { planName: "Pro" },
        availablePromptCredits: 500,
        availableFlowCredits: 100,
      },
      cascadeModelConfigData: {
        clientModelConfigs: [
          { label: "Gemini 4 Neon (High)", quotaInfo: { remainingFraction: 0.96, resetTime: "2026-12-08T14:06:55Z" } },
          { label: "Gemini 4 Carbon (High)", quotaInfo: { remainingFraction: 0.96, resetTime: "2026-12-08T14:06:55Z" } },
          { label: "Claude Opus 5.5 (High)", quotaInfo: { remainingFraction: 1, resetTime: "2026-12-08T15:01:29Z" } },
        ],
      },
    },
  }, Date.parse("2026-12-08T10:00:00Z"), {
    response: {
      groups: [
        {
          displayName: "Gemini Models",
          buckets: [
            {
              bucketId: "gemini-weekly",
              window: "weekly",
              remainingFraction: 0.023,
              resetTime: "2026-12-08T06:03:59Z",
              description: "You have used some of your weekly limit, it will fully refresh in 2 days, 12 hours.",
            },
            {
              bucketId: "gemini-5h",
              window: "5h",
              remainingFraction: 0.99,
              description: "Will refresh in 4 hours, 59 minutes.",
            },
          ],
        },
        {
          displayName: "Claude and GPT models",
          buckets: [
            { bucketId: "3p-weekly", window: "weekly", remainingFraction: 1 },
            { bucketId: "3p-5h", window: "5h", remainingFraction: 1 },
          ],
        },
      ],
    },
  });
  assert.equal(res.status, "partial");
  assert.equal(res.source, "antigravity-ls");
  assert.equal(res.plan, "Antigravity Pro");
  assert.match(res.note, /500 prompt/);
  assert.equal(res.windows.length, 4);
  assert.equal(res.windows[0].label, "Gemini · 5-hour limit");
  assert.equal(res.windows[0].remainingPercent, 96);
  assert.equal(res.windows[0].usedPercent, 4);
  assert.equal(res.windows[1].label, "Gemini · Weekly limit");
  assert.equal(res.windows[1].remainingPercent, 2.3);
  assert.equal(res.windows[1].usedPercent, 97.7);
  assert.equal(res.windows[1].windowMinutes, 10080);
  assert.ok(Date.parse(res.windows[1].resetAt) > Date.parse("2026-12-10T00:00:00Z"));
  assert.equal(res.windows[2].label, "Antigravity Claude · 5h");
  assert.equal(res.windows[3].label, "Antigravity Claude · Weekly");

  // userTier.name (e.g. Google AI Ultra) overrides planInfo.planName ("Pro")
  const ultra = antigravityUsage({
    userStatus: {
      userTier: { id: "g1-ultra-lite-tier", name: "Google AI Ultra" },
      planStatus: { planInfo: { planName: "Pro" }, availablePromptCredits: 500, availableFlowCredits: 100 },
      cascadeModelConfigData: {
        clientModelConfigs: [
          { label: "Gemini 4 Neon (High)", quotaInfo: { remainingFraction: 0.9, resetTime: "2026-12-09T19:00:00Z" } },
        ],
      },
    },
  }, Date.parse("2026-12-09T15:00:00Z"));
  assert.equal(ultra.plan, "Google AI Ultra");
});

test("detectClaudeExternalActivity preserves long-running open tool renders beyond 25s up to 15m", () => {
  const now = Date.parse("2026-12-08T10:15:00Z");
  const twoMinAgo = now - 120_000;
  const openRenderEntries = [
    { type: "user", timestamp: new Date(twoMinAgo - 1000).toISOString(), message: { role: "user", content: "render scene" } },
    {
      type: "assistant",
      timestamp: new Date(twoMinAgo).toISOString(),
      message: {
        role: "assistant",
        content: [{ type: "tool_use", id: "tu_render_1", name: "Bash", input: { command: "blender -b scene.blend" } }],
      },
    },
  ];
  const active = detectClaudeExternalActivity(openRenderEntries, twoMinAgo, now);
  assert.equal(active.working, true);
  assert.equal(active.openToolCount, 1);
  assert.match(active.focus, /Bash/);

  const idleNoToolEntries = [
    { type: "user", timestamp: new Date(twoMinAgo - 1000).toISOString(), message: { role: "user", content: "hi" } },
  ];
  const staleThinking = detectClaudeExternalActivity(idleNoToolEntries, twoMinAgo, now);
  assert.equal(staleThinking.working, false);
});

test("CodexManager and ClaudeManager handle question permissions, arrays, events, and 409/404 errors", async () => {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), "cybr-qperm-"));
  try {
    const sent = [];
    const codex = new CodexManager({ exe: process.execPath });
    codex.sendRaw = (msg) => sent.push(msg);
    const rawC = "thr_q_test";
    const convC = codexConvId(rawC);
    const liveC = codex.ensureLiveSession(rawC);
    liveC.running = true;
    codex.handleServerRequest({
      id: 77,
      method: "item/tool/requestUserInput",
      params: {
        threadId: rawC,
        turnId: "t1",
        itemId: "i1",
        questions: [{
          id: "targets",
          header: "Targets",
          question: "Select targets",
          isMultiSelect: true,
          isOther: true,
          options: [{ label: "Android", description: "Mobile APK" }, { label: "Bridge", description: "Node daemon" }],
        }],
      },
    });
    assert.equal(liveC.pendingPermissions.get("77").questions[0].isMultiSelect, true);
    const cMeta = codex.serializeConversation({ id: rawC, title: "Q test", status: { type: "active", activeFlags: [] } });
    assert.equal(cMeta.telemetry.derivedState, "waiting_question");
    const cOut = codex.resolvePermission(convC, "77", { answers: { targets: ["Android", "Bridge"] } });
    assert.equal(cOut.ok, true);
    assert.equal(cOut.resolvedPopup, true);
    assert.deepEqual(sent[0].result, { answers: { targets: { answers: ["Android", "Bridge"] } } });
    assert.throws(() => codex.resolvePermission(convC, "77", {}), (err) => err.statusCode === 409);
    assert.throws(() => codex.resolvePermission("provider:native:codex:missing", "77", {}), (err) => err.statusCode === 404);

    const claudeEvents = [];
    const claude = new ClaudeManager({ executable: process.execPath, onEvent: (e) => claudeEvents.push(e) });
    const rawCl = "cl_q_test";
    const convCl = claudeConvId(rawCl);
    const liveCl = claude.ensureLiveSession(rawCl);
    const decisionPromise = new Promise((resolve) => {
      liveCl.pendingPermissions.set("tu_1", {
        requestId: "tu_1",
        kind: "question",
        toolName: "AskUserQuestion",
        input: { questions: [{ question: "Mode?", header: "Mode", multiSelect: false, options: [{ label: "Fast", description: "Quick" }] }] },
        toolUseID: "tu_1",
        resolve,
      });
    });
    const clOut = claude.resolvePermission(convCl, "tu_1", { answers: { "Mode?": ["Fast"] } });
    assert.equal(clOut.ok, true);
    assert.equal(clOut.resolvedPopup, true);
    const decision = await decisionPromise;
    assert.equal(decision.behavior, "allow");
    assert.deepEqual(decision.updatedInput.answers, { "Mode?": "Fast" });
    assert.equal(claudeEvents.some((e) => e.type === "transcript_dirty" && e.convId === convCl), true);
    assert.throws(() => claude.resolvePermission(convCl, "tu_1", {}), (err) => err.statusCode === 409);
  } finally {
    await fs.rm(dir, { recursive: true, force: true });
  }
});

test("claudeRichItems, extractClaudeMainChainFromJsonl, and ClaudeManager detect mid-tool stops, heal orphaned parentUuids, and paginate by turns", async () => {
  const convId = "provider:native:claude:" + "c".repeat(32);

  // 1) Unanswered tool_use becomes STOPPED (when idle) or RUNNING (when live)
  const rawEntries = [
    { type: "user", uuid: "u1", parentUuid: null, timestamp: "2026-12-08T10:00:00Z", message: { role: "user", content: "Inspect branch" } },
    {
      type: "assistant",
      uuid: "a1",
      parentUuid: "u1",
      timestamp: "2026-12-08T10:00:02Z",
      message: {
        role: "assistant",
        model: "claude-opus-4-7",
        stop_reason: "tool_use",
        content: [
          { type: "text", text: "Checking repository state." },
          { type: "tool_use", id: "tu_done", name: "Bash", input: { command: "git status" } },
        ],
      },
    },
    { type: "user", uuid: "u2", parentUuid: "a1", timestamp: "2026-12-08T10:00:03Z", message: { role: "user", content: [{ type: "tool_result", tool_use_id: "tu_done", content: "clean" }] } },
    {
      type: "assistant",
      uuid: "a2",
      parentUuid: "u2",
      timestamp: "2026-12-08T10:00:05Z",
      message: {
        role: "assistant",
        model: "claude-opus-4-7",
        stop_reason: "tool_use",
        content: [{ type: "tool_use", id: "tu_open", name: "Bash", input: { command: "git pull" } }],
      },
    },
  ];

  const stoppedRich = claudeRichItems(rawEntries, convId, null, { isRunning: false });
  assert.equal(stoppedRich.endedMidTurn, true);
  assert.equal(stoppedRich.openToolCount, 1);
  assert.equal(stoppedRich.items[1].wasStopped, true);
  assert.equal(stoppedRich.items[1].activity.steps[0].status, "DONE");
  assert.equal(stoppedRich.items[1].activity.steps[1].status, "STOPPED");

  const runningRich = claudeRichItems(rawEntries, convId, null, { isRunning: true });
  assert.equal(runningRich.items[1].wasStopped, false);
  assert.equal(runningRich.items[1].activity.steps[1].status, "RUNNING");

  // 2) extractClaudeMainChainFromJsonl bridges across orphaned parentUuid while respecting true rewind forks
  const jsonlWithBreak = [
    JSON.stringify({ type: "user", uuid: "m1", parentUuid: null, timestamp: "2026-12-08T09:00:00Z", message: { role: "user", content: "First prompt" } }),
    JSON.stringify({ type: "assistant", uuid: "m2", parentUuid: "m1", timestamp: "2026-12-08T09:00:02Z", message: { role: "assistant", stop_reason: "end_turn", content: [{ type: "text", text: "First reply" }] } }),
    JSON.stringify({ type: "user", uuid: "m3", parentUuid: "missing_parent_uuid", timestamp: "2026-12-08T09:02:00Z", message: { role: "user", content: "Resumed after break" } }),
    JSON.stringify({ type: "assistant", uuid: "m4", parentUuid: "m3", timestamp: "2026-12-08T09:02:03Z", message: { role: "assistant", stop_reason: "end_turn", content: [{ type: "text", text: "Final reply" }] } }),
  ].join("\n");
  const recovered = extractClaudeMainChainFromJsonl(jsonlWithBreak);
  assert.deepEqual(recovered.map((e) => e.uuid), ["m1", "m2", "m3", "m4"]);

  const jsonlWithRewind = [
    JSON.stringify({ type: "user", uuid: "r1", parentUuid: null, timestamp: "2026-12-08T09:00:00Z", message: { role: "user", content: "Root" } }),
    JSON.stringify({ type: "assistant", uuid: "r2_abandoned", parentUuid: "r1", timestamp: "2026-12-08T09:00:02Z", message: { role: "assistant", stop_reason: "end_turn", content: [{ type: "text", text: "Abandoned" }] } }),
    JSON.stringify({ type: "assistant", uuid: "r3_active", parentUuid: "r1", timestamp: "2026-12-08T09:01:00Z", message: { role: "assistant", stop_reason: "end_turn", content: [{ type: "text", text: "Rewound active" }] } }),
  ].join("\n");
  const rewound = extractClaudeMainChainFromJsonl(jsonlWithRewind);
  assert.deepEqual(rewound.map((e) => e.uuid), ["r1", "r3_active"]);

  // 3) Turn-based pagination & stopped derivedState in ClaudeManager
  const rawSid = "ab".repeat(16);
  const fullMessages = [];
  for (let t = 1; t <= 3; t++) {
    const uid = `user_${t}`;
    const aid = `asst_${t}`;
    fullMessages.push({
      type: "user",
      uuid: uid,
      timestamp: `2026-12-08T10:0${t}:00Z`,
      message: { role: "user", content: `Prompt ${t}` },
    });
    const steps = [];
    for (let s = 1; s <= 6; s++) {
      const tid = `tu_${t}_${s}`;
      fullMessages.push({
        type: "assistant",
        uuid: `${aid}_pre_${s}`,
        timestamp: `2026-12-08T10:0${t}:0${s}Z`,
        message: { role: "assistant", model: "claude-opus-4-7", stop_reason: "tool_use", content: [{ type: "tool_use", id: tid, name: "Bash", input: { command: `echo ${s}` } }] },
      });
      if (!(t === 3 && s === 6)) {
        fullMessages.push({
          type: "user",
          uuid: `tr_${t}_${s}`,
          timestamp: `2026-12-08T10:0${t}:1${s}Z`,
          message: { role: "user", content: [{ type: "tool_result", tool_use_id: tid, content: "ok" }] },
        });
      }
      void steps;
    }
    if (t < 3) {
      fullMessages.push({
        type: "assistant",
        uuid: `${aid}_done`,
        timestamp: `2026-12-08T10:0${t}:30Z`,
        message: { role: "assistant", model: "claude-opus-4-7", stop_reason: "end_turn", content: [{ type: "text", text: `Done ${t}` }] },
      });
    }
  }
  const staleMtime = Date.now() - 3_600_000;
  const cm = new ClaudeManager({ executable: process.execPath });
  cm.loadSdk = async () => ({
    listSessions: async () => [{ sessionId: rawSid, summary: "Branch work", firstPrompt: "Prompt 1", lastModified: staleMtime, createdAt: staleMtime - 5000 }],
    getSessionInfo: async () => ({ sessionId: rawSid, summary: "Branch work", firstPrompt: "Prompt 1", lastModified: staleMtime, createdAt: staleMtime - 5000 }),
    getSessionMessages: async () => fullMessages,
  });

  const trPage1 = await cm.getTranscriptPayload(claudeConvId(rawSid), { limit: 4 });
  assert.equal(trPage1.derivedState, "stopped");
  assert.equal(trPage1.statusLabel, "Stopped");
  assert.equal(trPage1.stoppedMidTurn, true);
  assert.match(trPage1.statusDetail, /Bash/);
  assert.equal(trPage1.items.length, 4);
  assert.deepEqual(trPage1.items.map((x) => x.stepIndex), [2, 3, 4, 5]);
  assert.equal(trPage1.items[0].kind, "user");
  assert.equal(trPage1.items[0].text, "Prompt 2");
  assert.equal(trPage1.items[3].kind, "assistant");
  assert.equal(trPage1.items[3].wasStopped, true);
  assert.equal(trPage1.items[3].activity.steps.at(-1).status, "STOPPED");
  assert.equal(trPage1.hasMoreOlder, true);
  assert.equal(trPage1.nextCursor, "2");

  const trPage2 = await cm.getTranscriptPayload(claudeConvId(rawSid), { limit: 4, cursor: trPage1.nextCursor });
  assert.equal(trPage2.items.length, 2);
  assert.deepEqual(trPage2.items.map((x) => x.stepIndex), [0, 1]);
  assert.equal(trPage2.items[0].text, "Prompt 1");
  assert.equal(trPage2.hasMoreOlder, false);
});

test("safeMarkdown preserves local markdown images, ClaudeImagePool tokens are deterministic, and claudeRichItems collects Read and markdown images", async () => {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), "cybr-claude-img-"));
  try {
    // 1) Local & relative markdown images preserve '!'; external http(s) pixel URLs are disarmed
    assert.equal(safeMarkdown("See ![shot](renders/out.png)"), "See ![shot](renders/out.png)");
    assert.equal(safeMarkdown("![win](C:/repo/shot.png)"), "![win](C:/repo/shot.png)");
    assert.equal(safeMarkdown("![track](https://evil.example/pixel.png)"), "[track](https://evil.example/pixel.png)");

    // 2) Minimal valid 1x1 PNG file on disk
    const pngBytes = Buffer.from(
      "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO7+8WQAAAAASUVORK5CYII=",
      "base64",
    );
    const imgPath = path.join(dir, "sheet.png");
    await fs.writeFile(imgPath, pngBytes);

    const convId = "provider:native:claude:" + "d".repeat(32);
    const pool = new ClaudeImagePool();
    const firstPut = pool.put(convId, { mime: "image/png", bytes: pngBytes });
    const secondPut = pool.put(convId, { mime: "image/png", bytes: pngBytes });
    assert.ok(firstPut?.urlPath);
    assert.equal(firstPut.urlPath, secondPut.urlPath);

    const rich = claudeRichItems([
      {
        type: "user",
        timestamp: "2026-12-09T01:00:00Z",
        message: {
          role: "user",
          content: [
            { type: "text", text: "Check this screenshot" },
            { type: "image", source: { type: "base64", media_type: "image/png", data: pngBytes.toString("base64") } },
          ],
        },
      },
      {
        type: "assistant",
        timestamp: "2026-12-09T01:00:02Z",
        message: {
          role: "assistant",
          model: "claude-opus-4-6",
          content: [
            { type: "tool_use", id: "tu_img_1", name: "Read", input: { file_path: imgPath } },
          ],
        },
      },
      {
        type: "user",
        timestamp: "2026-12-09T01:00:03Z",
        message: { role: "user", content: [{ type: "tool_result", tool_use_id: "tu_img_1", content: "Image read." }] },
      },
      {
        type: "assistant",
        timestamp: "2026-12-09T01:00:05Z",
        message: {
          role: "assistant",
          model: "claude-opus-4-6",
          stop_reason: "end_turn",
          content: [{ type: "text", text: "Here it is:\n\n![Sheet](sheet.png)" }],
        },
      },
    ], convId, pool, { cwd: dir });

    assert.equal(rich.items[0].kind, "user");
    assert.equal(rich.items[0].media.length, 1);
    assert.equal(rich.items[1].activity.steps[0].media.length, 1);
    assert.match(rich.items[1].text, /!\[Sheet\]\(sheet\.png\)/);
    assert.ok(rich.media.some((m) => m.name === "sheet.png"));
  } finally {
    await fs.rm(dir, { recursive: true, force: true });
  }
});

test("claudeRichItems and ClaudeManager hide task-notifications, bridge compact_boundary, map PowerShell/Monitor/TaskStop, and expose backgroundTasks + getTaskLog", async () => {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), "cybr-claude-bg-"));
  try {
    const outFile = path.join(dir, "bgtask1.output");
    await fs.writeFile(outFile, "line 1\nrender ok\n", "utf8");
    const rawSid = "cd".repeat(16);
    const convId = claudeConvId(rawSid);

    // Build JSONL with pre-compaction turns + compact_boundary (logicalParentUuid) + isCompactSummary
    const entries = [
      {
        type: "user",
        uuid: "u_init",
        parentUuid: null,
        timestamp: "2026-12-09T01:00:00Z",
        message: { role: "user", content: "<system-reminder>\nInternal wrapper\n</system-reminder>\nRender all guns" },
      },
      {
        type: "assistant",
        uuid: "a_bg",
        parentUuid: "u_init",
        timestamp: "2026-12-09T01:00:05Z",
        message: {
          role: "assistant",
          model: "claude-opus-5-5",
          stop_reason: "tool_use",
          content: [
            { type: "tool_use", id: "tu_ps", name: "PowerShell", input: { command: "render.py", description: "Render dark studio", run_in_background: true } },
            { type: "tool_use", id: "tu_mon", name: "Monitor", input: { command: "tail render.log", description: "Render watch" } },
          ],
        },
      },
      {
        type: "user",
        uuid: "u_res",
        parentUuid: "a_bg",
        timestamp: "2026-12-09T01:00:06Z",
        toolUseResult: { backgroundTaskId: "bgtask1", backgroundOutputPath: outFile },
        message: {
          role: "user",
          content: [
            { type: "tool_result", tool_use_id: "tu_ps", content: `Command running in background with ID: bgtask1. Output is being written to: ${outFile}. You will be notified.` },
            { type: "tool_result", tool_use_id: "tu_mon", content: "Monitor started (task mon1)" },
          ],
        },
      },
      {
        type: "user",
        uuid: "u_mon_evt",
        parentUuid: "u_res",
        timestamp: "2026-12-09T01:00:20Z",
        origin: { kind: "task-notification", producer: "session-task" },
        message: {
          role: "user",
          content: "<task-notification>\n<task-id>mon1</task-id>\n<summary>Monitor event: \"Render watch\"</summary>\n<event>Rendered frame 1</event>\n</task-notification>",
        },
      },
      {
        type: "assistant",
        uuid: "a_synth1",
        parentUuid: "u_mon_evt",
        timestamp: "2026-12-09T01:01:00Z",
        isApiErrorMessage: true,
        message: { role: "assistant", model: "<synthetic>", stop_reason: "stop_sequence", content: [{ type: "text", text: "You've hit your 5-hour limit" }] },
      },
      {
        type: "user",
        uuid: "u_notif",
        parentUuid: "a_synth1",
        timestamp: "2026-12-09T02:00:00Z",
        origin: { kind: "task-notification", producer: "session-task" },
        message: {
          role: "user",
          content: `<task-notification>\n<task-id>bgtask1</task-id>\n<tool-use-id>tu_ps</tool-use-id>\n<output-file>${outFile}</output-file>\n<status>completed</status>\n<summary>Background command "Render dark studio" completed (exit code 0)</summary>\n</task-notification>`,
        },
      },
      {
        type: "assistant",
        uuid: "a_synth2",
        parentUuid: "u_notif",
        timestamp: "2026-12-09T02:00:01Z",
        isApiErrorMessage: true,
        message: { role: "assistant", model: "<synthetic>", stop_reason: "stop_sequence", content: [{ type: "text", text: "You've hit your 5-hour limit" }] },
      },
      {
        type: "system",
        subtype: "compact_boundary",
        uuid: "sys_cmp",
        parentUuid: null,
        logicalParentUuid: "a_synth2",
        timestamp: "2026-12-09T03:00:00Z",
        content: "Conversation compacted",
      },
      {
        type: "user",
        uuid: "u_cmp",
        parentUuid: "sys_cmp",
        isCompactSummary: true,
        isVisibleInTranscriptOnly: true,
        timestamp: "2026-12-09T03:00:01Z",
        message: { role: "user", content: "This session is being continued from a previous conversation that ran out of context." },
      },
      {
        type: "user",
        uuid: "u_cont",
        parentUuid: "u_cmp",
        timestamp: "2026-12-09T03:00:05Z",
        message: { role: "user", content: "continue" },
      },
      {
        type: "assistant",
        uuid: "a_cont",
        parentUuid: "u_cont",
        timestamp: "2026-12-09T03:00:12Z",
        message: { role: "assistant", model: "claude-opus-5-5", stop_reason: "end_turn", content: [{ type: "text", text: "All renders done." }] },
      },
    ];

    const jsonl = entries.map((e) => JSON.stringify(e)).join("\n");
    const chain = extractClaudeMainChainFromJsonl(jsonl);
    assert.ok(chain.some((e) => e.uuid === "u_init"), "compact_boundary must bridge logicalParentUuid");
    assert.ok(chain.some((e) => e.uuid === "a_cont"));

    const rich = claudeRichItems(chain, convId, null, { isRunning: false });
    const users = rich.items.filter((it) => it.kind === "user");
    assert.deepEqual(users.map((u) => u.text), ["Render all guns", "continue"]);
    assert.equal(rich.items[1].text, "You've hit your 5-hour limit", "duplicate consecutive synthetic text collapsed");
    assert.ok(rich.items[1].activity.durationSec < 600, "long rate-limit sleep should not inflate active duration");

    const bgStep = rich.items[1].activity.steps.find((s) => s.name === "tu_ps");
    assert.equal(bgStep.kind, "command");
    assert.equal(bgStep.label, "Background command");
    assert.equal(bgStep.status, "DONE");
    assert.match(bgStep.output, /completed \(exit code 0\)/);

    const monStep = rich.items[1].activity.steps.find((s) => s.name === "tu_mon");
    assert.equal(monStep.kind, "command");
    assert.equal(monStep.label, "Monitor");
    assert.match(monStep.output, /Rendered frame 1/);

    const cmpStep = rich.items[1].activity.steps.find((s) => s.label === "Compacted context");
    assert.ok(cmpStep);
    assert.equal(rich.backgroundTasks.length, 2);
    assert.equal(rich.backgroundTasks.find((t) => t.taskId === "bgtask1").status, "DONE");

    // Verify ClaudeManager exposes backgroundTasks & getTaskLog tail safely
    const cm = new ClaudeManager({ executable: process.execPath });
    cm.loadSdk = async () => ({
      listSessions: async () => [{ sessionId: rawSid, summary: "Render test", lastModified: Date.now() - 120_000 }],
      getSessionInfo: async () => ({ sessionId: rawSid, summary: "Render test", lastModified: Date.now() - 120_000 }),
      getSessionMessages: async () => chain,
    });
    const payload = await cm.getTranscriptPayload(convId, { limit: 20 });
    assert.equal(payload.backgroundTasks.length, 2);
    assert.equal("outputFile" in payload.backgroundTasks[0], false);
    assert.equal(payload.derivedState, "idle");

    const bgLog = await cm.getTaskLog(convId, "bgtask1", { offset: 0 });
    assert.equal(bgLog.exists, true);
    assert.match(bgLog.content, /render ok/);

    const monLog = await cm.getTaskLog(convId, "mon1", { offset: 0 });
    assert.equal(monLog.exists, true);
    assert.match(monLog.content, /Rendered frame 1/);

    // Interrupted tail entry marks stopped without creating a fake user chat bubble
    const interruptedRich = claudeRichItems([
      { type: "user", uuid: "iu1", timestamp: "2026-12-09T04:00:00Z", message: { role: "user", content: "Run check" } },
      { type: "assistant", uuid: "ia1", timestamp: "2026-12-09T04:00:02Z", message: { role: "assistant", model: "claude-opus-5-5", content: [{ type: "text", text: "Starting" }] } },
      { type: "user", uuid: "iu2", timestamp: "2026-12-09T04:00:03Z", message: { role: "user", content: "[Request interrupted by user for tool use]" } },
    ], convId, null, { isRunning: false });
    assert.equal(interruptedRich.items.length, 2);
    assert.equal(interruptedRich.items[1].wasStopped, true);
    assert.equal(interruptedRich.endedMidTurn, true);
  } finally {
    await fs.rm(dir, { recursive: true, force: true });
  }
});

test("Claude and Codex extract local markdown/bare MP4 videos into turn.media + gallery and pass CybrRemote inline media instructions", async () => {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), "cybr-media-vid-"));
  try {
    const subDir = path.join(dir, "cybr-geo", "demo_outputs");
    await fs.mkdir(subDir, { recursive: true });
    const mp4A = path.join(subDir, "pistol_reel.mp4");
    const mp4B = path.join(subDir, "shotgun_reel.mp4");
    await fs.writeFile(mp4A, Buffer.from("fake-mp4-a"));
    await fs.writeFile(mp4B, Buffer.from("fake-mp4-b"));

    const convId = claudeConvId("ef".repeat(16));
    const rich = claudeRichItems([
      { type: "user", uuid: "vu1", timestamp: "2026-12-09T05:00:00Z", message: { role: "user", content: "output vids here" } },
      {
        type: "assistant",
        uuid: "va1",
        timestamp: "2026-12-09T05:00:02Z",
        message: {
          role: "assistant",
          model: "claude-opus-5-5",
          stop_reason: "end_turn",
          content: [
            {
              type: "text",
              text: `Here are the reels:\n- [Pistol Reel](demo_outputs/pistol_reel.mp4)\n- Shot 2: \`${mp4B}\``,
            },
          ],
        },
      },
    ], convId, null, { cwd: dir });

    assert.equal(rich.items[1].media.length, 2);
    assert.equal(rich.media.length, 2);
    assert.equal(rich.items[1].media[0].mediaKind, "video");
    assert.equal(rich.items[1].media[0].mimeType, "video/mp4");
    assert.match(rich.items[1].media[0].thumbUrlPath, /&thumb=1$/);
    assert.match(rich.items[1].media[0].urlPath, /&raw=1$/);
    assert.equal(rich.items[1].media[1].name, "shotgun_reel.mp4");
    assert.ok(rich.referencedPaths.includes(path.normalize(mp4A)));
    assert.ok(rich.referencedPaths.includes(path.normalize(mp4B)));

    // ClaudeManager passes systemPrompt preset+append telling Claude CybrRemote plays local videos
    let seenClaudeOpts = null;
    const cm = new ClaudeManager({ executable: process.execPath });
    cm.loadSdk = async () => ({
      listSessions: async () => [{ sessionId: "ef".repeat(16), cwd: dir }],
      getSessionInfo: async () => ({ sessionId: "ef".repeat(16), cwd: dir }),
      getSessionMessages: async () => [],
      query: ({ options }) => {
        seenClaudeOpts = options;
        return (async function* () {
          yield { type: "result", result: "ok" };
        })();
      },
    });
    await cm.sendMessage(convId, { text: "output vids" });
    assert.equal(seenClaudeOpts?.systemPrompt?.type, "preset");
    assert.equal(seenClaudeOpts?.systemPrompt?.preset, "claude_code");
    assert.match(seenClaudeOpts?.systemPrompt?.append || "", /CybrRemote/i);
    assert.match(seenClaudeOpts?.systemPrompt?.append || "", /\.mp4/i);

    // CodexManager attaches developerInstructions and parses local video refs into turn.media
    const codexCalls = [];
    const xm = new CodexManager({ executable: process.execPath });
    xm.sendRequest = async (method, params) => {
      codexCalls.push({ method, params });
      if (method === "thread/start") {
        return { thread: { id: "thr_vid_1", cwd: dir, model: "gpt-5.3-codex" } };
      }
      if (method === "turn/start") return { turn: { id: "turn_1" } };
      if (method === "thread/read") {
        return { thread: { id: "thr_vid_1", cwd: dir, model: "gpt-5.3-codex", status: { type: "idle" } } };
      }
      if (method === "thread/turns/list") {
        return {
          data: [
            {
              id: "turn_1",
              status: "completed",
              items: [
                { id: "u1", type: "userMessage", content: [{ type: "text", text: "output vids" }] },
                { id: "a1", type: "agentMessage", text: `![Pistol](${mp4A})` },
              ],
            },
          ],
        };
      }
      return {};
    };
    const created = await xm.createSession({ cwd: dir, prompt: "output vids" });
    const startCall = codexCalls.find((c) => c.method === "thread/start");
    assert.match(startCall?.params?.developerInstructions || "", /CybrRemote/i);
    const codexTr = await xm.getTranscriptPayload(created.conversationId, { limit: 10 });
    assert.equal(codexTr.items[1].media.length, 1);
    assert.equal(codexTr.items[1].media[0].mediaKind, "video");
    assert.match(codexTr.items[1].media[0].thumbUrlPath, /&thumb=1$/);
  } finally {
    await fs.rm(dir, { recursive: true, force: true });
  }
});
