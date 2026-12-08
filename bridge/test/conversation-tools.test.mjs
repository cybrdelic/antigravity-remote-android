import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { EventEmitter } from "node:events";

import {
  buildHandoffPrompt,
  buildSseHub,
  listProviderCommands,
  parseTaskLogTail,
  stripAnsi,
} from "../conversation-tools.mjs";
import { executeGitAction, inspectGitRepos } from "../git-workspace.mjs";
import { antigravityUsage, claimAntigravityBankedReset } from "../provider-usage.mjs";

test("stripAnsi normalizes ANSI codes and carriage return progress lines", () => {
  const dirty = "\u001b[32mFra:12\rFra:18 | Mem:410M\u001b[0m\r\n\u001b]0;Blender\u0007Done frame\n";
  assert.equal(stripAnsi(dirty), "Fra:18 | Mem:410M\nDone frame\n");
});

test("parseTaskLogTail reads offset increments safely and blocks traversal", () => {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), "cybr-tasklog-"));
  const tasksDir = path.join(tmp, ".system_generated", "tasks");
  fs.mkdirSync(tasksDir, { recursive: true });
  fs.writeFileSync(path.join(tasksDir, "task-42.log"), "\u001b[36mline 1\u001b[0m\nline 2\n", "utf8");

  const full = parseTaskLogTail(tmp, "task-42", { offset: -1 });
  assert.equal(full.ok, true);
  assert.equal(full.exists, true);
  assert.match(full.content, /line 1\nline 2/);
  assert.ok(full.nextOffset > 0);

  fs.appendFileSync(path.join(tasksDir, "task-42.log"), "line 3\n", "utf8");
  const delta = parseTaskLogTail(tmp, "task-42", { offset: full.nextOffset });
  assert.equal(delta.content, "line 3\n");
  assert.ok(delta.nextOffset > full.nextOffset);

  // Path traversal attempt falls back to sanitized basename only
  const evil = parseTaskLogTail(tmp, "../../etc/passwd", { offset: 0 });
  assert.equal(evil.taskId, "passwd");
  assert.equal(evil.exists, false);

  fs.rmSync(tmp, { recursive: true, force: true });
});

test("buildSseHub emits events to matching subscribers and cleans up on close", async () => {
  const hub = buildSseHub({ heartbeatMs: 60000, coalesceMs: 10 });
  const req1 = new EventEmitter();
  const req2 = new EventEmitter();
  const chunks1 = [];
  const chunks2 = [];
  const res1 = { writeHead() {}, write: (c) => chunks1.push(c), end() {}, writableEnded: false, destroyed: false };
  const res2 = { writeHead() {}, write: (c) => chunks2.push(c), end() {}, writableEnded: false, destroyed: false };

  hub.addClient(req1, res1, "conv-a");
  hub.addClient(req2, res2, "conv-b");
  assert.equal(hub.getClientCount(), 2);

  hub.emit("turn_completed", { convId: "conv-a", status: "completed" });
  hub.emit("transcript_dirty", { convId: "conv-b" });
  await new Promise((r) => setTimeout(r, 35));

  assert.ok(chunks1.some((c) => c.includes("event: turn_completed") && c.includes("conv-a")));
  assert.ok(!chunks2.some((c) => c.includes("conv-a")));
  assert.ok(chunks2.some((c) => c.includes("event: transcript_dirty") && c.includes("conv-b")));

  req1.emit("close");
  assert.equal(hub.getClientCount(), 1);
  hub.close();
});

test("listProviderCommands merges dynamic Claude SDK commands and Codex revert anchors", () => {
  const claude = listProviderCommands({
    provider: "claude",
    claudeCommands: [
      { name: "cost", description: "Show session cost", argumentHint: "" },
      { name: "blender-render", description: "Project skill", argumentHint: "<scene>" },
    ],
  });
  assert.ok(claude.commands.some((c) => c.slash === "/cost"));
  assert.ok(claude.commands.some((c) => c.slash === "/blender-render" && c.scope === "claude-sdk"));

  const codex = listProviderCommands({
    provider: "codex",
    revertPoints: [{ turnId: "turn_2", index: 2, preview: "Fix lighting" }],
  });
  assert.ok(codex.commands.some((c) => c.slash === "/revert" && c.interactive));
  assert.equal(codex.revertPoints.length, 1);
});

test("buildHandoffPrompt distills recent context, touched files, and instruction", () => {
  const prompt = buildHandoffPrompt({
    sourceTitle: "Shader pass tuning",
    sourceProvider: "Antigravity Gemini",
    sourceModel: "gemini-4-neon-high",
    cwd: "/work/scene",
    transcript: {
      timeline: [
        { kind: "user", text: "Fix roughness on glass", filesChanged: [{ name: "scene.py" }] },
        { kind: "assistant", text: "Updated roughness to 0.08 in Principled BSDF." },
      ],
    },
    userPrompt: "Now run Cycles verify pass",
  });
  assert.match(prompt, /Antigravity Gemini \(gemini-4-neon-high\)/);
  assert.match(prompt, /scene\.py/);
  assert.match(prompt, /Now run Cycles verify pass/);

  const qPrompt = buildHandoffPrompt({
    sourceTitle: "Shotgun build",
    sourceProvider: "Gemini",
    transcript: {
      items: [
        { kind: "user", text: "Fix CAD parts" },
        {
          kind: "assistant",
          text: "",
          activity: {
            steps: [{ kind: "question", questions: [{ question: "Which target should we prioritize?" }] }],
          },
        },
      ],
    },
    userPrompt: "All three together",
  });
  assert.match(qPrompt, /Assistant asked: Which target should we prioritize\?/);
  assert.match(qPrompt, /Next task: All three together/);
});

test("git-workspace supports branch list, checkout, stash, stash_pop, and confirmed discard", async () => {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), "cybr-git-"));
  execFileSync("git", ["-C", tmp, "init"]);
  execFileSync("git", ["-C", tmp, "config", "user.email", "test@example.com"]);
  execFileSync("git", ["-C", tmp, "config", "user.name", "Test User"]);
  fs.writeFileSync(path.join(tmp, "main.txt"), "v1\n", "utf8");
  execFileSync("git", ["-C", tmp, "add", "."]);
  execFileSync("git", ["-C", tmp, "commit", "-m", "init"]);
  execFileSync("git", ["-C", tmp, "branch", "feature/ui"]);

  fs.writeFileSync(path.join(tmp, "main.txt"), "v2\n", "utf8");
  const stashed = await executeGitAction({ roots: [tmp], action: "stash", message: "wip" });
  assert.equal(stashed.ok, true);
  assert.equal(fs.readFileSync(path.join(tmp, "main.txt"), "utf8").trim(), "v1");

  await executeGitAction({ roots: [tmp], action: "checkout", branch: "feature/ui" });
  const inspected = await inspectGitRepos([tmp]);
  assert.equal(inspected[0].branch, "feature/ui");
  assert.equal(inspected[0].stashCount, 1);
  assert.ok(inspected[0].branches.includes("feature/ui"));

  await executeGitAction({ roots: [tmp], action: "stash_pop" });
  assert.equal(fs.readFileSync(path.join(tmp, "main.txt"), "utf8").trim(), "v2");

  await assert.rejects(
    () => executeGitAction({ roots: [tmp], action: "discard", filePath: "main.txt", confirm: false }),
    /confirm: true/i
  );
  await executeGitAction({ roots: [tmp], action: "discard", filePath: "main.txt", confirm: true });
  assert.equal(fs.readFileSync(path.join(tmp, "main.txt"), "utf8").trim(), "v1");

  fs.rmSync(tmp, { recursive: true, force: true });
});

test("antigravityUsage exposes bankedResets and claimAntigravityBankedReset calls LS cleanly", async () => {
  const snap = antigravityUsage(null, Date.now(), {
    response: {
      groups: [
        { displayName: "Gemini Models", buckets: [{ window: "5h", remainingFraction: 0.4, resetTime: new Date(Date.now() + 3600000).toISOString() }] },
      ],
      bankedResets: [
        { resetId: "br_1", displayLabel: "Weekly Bonus Reset", claimable: true, remainingCount: 1, bucketIds: ["gemini-5h"] },
      ],
    },
  });
  assert.equal(snap.bankedResets.length, 1);
  assert.equal(snap.bankedResets[0].resetId, "br_1");

  let capturedBody = null;
  const claim = await claimAntigravityBankedReset({
    lsAddress: "127.0.0.1:62259",
    csrfToken: "tok",
    resetId: "br_1",
    fetchFn: async (_url, opts) => {
      capturedBody = JSON.parse(opts.body);
      return { ok: true, status: 200, text: async () => JSON.stringify({ quotaSummary: { ok: true } }) };
    },
  });
  assert.equal(claim.ok, true);
  assert.equal(capturedBody.resetId, "br_1");
});
