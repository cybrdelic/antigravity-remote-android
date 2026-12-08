import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

import { ProviderSettingsStore, normalizeApprovalMode, normalizeProviderKey } from "../provider-settings.mjs";
import { AcpManager } from "../acp-manager.mjs";
import { CodexManager } from "../codex-manager.mjs";
import { ClaudeManager } from "../claude-manager.mjs";

test("ProviderSettingsStore normalizes aliases, toggles yoloAll, and persists across restarts", () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "cybr-prov-settings-"));
  const filePath = path.join(dir, "provider-settings.json");
  try {
    assert.equal(normalizeApprovalMode("bypassPermissions"), "yolo");
    assert.equal(normalizeApprovalMode("acceptEdits"), "auto");
    assert.equal(normalizeApprovalMode("read-only"), "plan");
    assert.equal(normalizeApprovalMode("default"), "ask");
    assert.equal(normalizeProviderKey("claude-code"), "claude");

    const store1 = new ProviderSettingsStore(filePath);
    store1.update({ yoloAll: true });
    let snap = store1.getSnapshot();
    assert.equal(snap.providers.gemini.approvalMode, "yolo");
    assert.equal(snap.providers.codex.sandbox, "danger-full-access");
    assert.equal(snap.providers.claude.permissionMode, "bypassPermissions");

    store1.update({
      provider: "gemini",
      settings: { engine: "acp", effort: "xhigh", model: "gemini-4-neon-xhigh", approvalMode: "plan" },
    });

    const store2 = new ProviderSettingsStore(filePath);
    snap = store2.getSnapshot();
    assert.equal(snap.providers.gemini.engine, "acp");
    assert.equal(snap.providers.gemini.effort, "xhigh");
    assert.equal(snap.providers.gemini.approvalMode, "plan");
    assert.equal(snap.providers.gemini.acpMode, "plan");
    assert.equal(snap.providers.codex.approvalMode, "yolo");
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("AcpManager auto-approves tool permissions in yolo mode, keeps questions interactive, and syncs effort/mode", async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "cybr-acp-yolo-"));
  const storePath = path.join(dir, "acp.json");
  try {
    const acp = new AcpManager({ storePath });
    const rpcCalls = [];
    const sentResponses = [];
    acp.ensureInitialized = async () => {};
    acp.sendRaw = (obj) => sentResponses.push(obj);
    acp.sendRequest = async (method, params) => {
      rpcCalls.push({ method, params });
      if (method === "session/new") {
        return {
          sessionId: "raw_yolo_1",
          models: { availableModels: [{ modelId: "gemini-4-neon-high", name: "Gemini 4 Neon" }], currentModelId: "gemini-4-neon-high" },
        };
      }
      return {};
    };

    const created = await acp.createSession({
      cwd: dir,
      title: "YOLO ACP Test",
      model: "gemini-4-neon-high",
      effort: "xhigh",
      approvalMode: "yolo",
    });
    const convId = created.conversationId;
    const sess = acp.sessions.get(convId);
    assert.equal(sess.approvalMode, "yolo");
    assert.equal(sess.effort, "xhigh");
    assert.ok(rpcCalls.some((c) => c.method === "session/set_mode" && c.params.modeId === "auto"));
    assert.ok(rpcCalls.some((c) => c.method === "session/set_config_option" && c.params.configId === "thought_level" && c.params.value === "xhigh"));

    // Non-question tool permission must auto-approve without waiting in pendingPermissions
    acp.handleServerRequest({
      id: 77,
      method: "session/request_permission",
      params: {
        sessionId: "raw_yolo_1",
        toolCall: { kind: "execute", title: "Run build command" },
        options: [
          { optionId: "allow_once", name: "Allow once", kind: "allow_once" },
          { optionId: "allow_always", name: "Allow always", kind: "allow_always" },
          { optionId: "reject_once", name: "Deny", kind: "reject_once" },
        ],
      },
    });
    assert.equal(sess.pendingPermissions.size, 0);
    assert.equal(sentResponses.length, 1);
    assert.deepEqual(sentResponses[0], {
      jsonrpc: "2.0",
      id: 77,
      result: { outcome: { outcome: "selected", optionId: "allow_always" } },
    });

    // Questions MUST remain interactive even in yolo mode
    acp.handleServerRequest({
      id: 78,
      method: "session/request_permission",
      params: {
        sessionId: "raw_yolo_1",
        questions: [{ id: "q1", header: "Choice", question: "Pick target?", options: [{ label: "A" }, { label: "B" }] }],
      },
    });
    assert.equal(sess.pendingPermissions.size, 1);

    // Runtime annotation switch to plan + medium syncs live child
    await acp.updateAnnotations(convId, { approvalMode: "plan", effort: "medium" });
    assert.equal(sess.approvalMode, "plan");
    assert.equal(sess.effort, "medium");
    assert.ok(rpcCalls.some((c) => c.method === "session/set_mode" && c.params.modeId === "plan"));
    assert.ok(rpcCalls.some((c) => c.method === "session/set_config_option" && c.params.configId === "thought_level" && c.params.value === "medium"));
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("CodexManager setSessionConfig updates approvalPolicy and sandbox for yolo/plan switches", async () => {
  const mgr = new CodexManager();
  mgr.ensureStarted = async () => {};
  mgr.sendRequest = async () => ({});
  const rawId = "thread-yolo-test";
  const convId = mgr.registerThreadMeta({ id: rawId, cwd: os.tmpdir(), name: "Codex Test" });
  const live = mgr.ensureLiveSession(rawId);

  await mgr.setSessionConfig(convId, { approvalMode: "yolo" });
  assert.equal(live.approvalMode, "yolo");
  assert.equal(live.approvalPolicy, "never");
  assert.equal(live.sandbox, "danger-full-access");

  await mgr.setSessionConfig(convId, { approvalMode: "plan" });
  assert.equal(live.approvalMode, "plan");
  assert.equal(live.approvalPolicy, "on-request");
  assert.equal(live.sandbox, "read-only");
});

test("ClaudeManager #handleCanUseTool handles AskUserQuestion without qs ReferenceError and auto-allows Bash in yolo mode", async () => {
  const events = [];
  const claude = new ClaudeManager({
    executable: process.execPath,
    onEvent: (e) => events.push(e),
  });
  let sdkOpts = null;
  let stopStream = null;
  claude.loadSdk = async () => ({
    renameSession: async () => {},
    getSessionInfo: async () => null,
    query({ options }) {
      sdkOpts = options;
      async function* gen() {
        await new Promise((r) => { stopStream = r; });
      }
      const it = gen();
      it.setModel = async () => {};
      it.setPermissionMode = async () => {};
      it.applyFlagSettings = async () => {};
      it.interrupt = async () => { stopStream?.(); };
      return it;
    },
  });

  const { conversationId } = await claude.createSession({
    cwd: os.tmpdir(),
    prompt: "Check disk",
    approvalMode: "yolo",
    title: "Claude AskUserQuestion Test",
  });
  assert.ok(sdkOpts?.canUseTool);

  // Non-question tool in YOLO mode auto-allows immediately
  const bashDecision = await sdkOpts.canUseTool("Bash", { command: "echo hi" }, { toolUseID: "tool_bash_1" });
  assert.equal(bashDecision.behavior, "allow");

  // AskUserQuestion must NOT throw "qs is not defined" and must enqueue interactive question
  const askPromise = sdkOpts.canUseTool("AskUserQuestion", {
    questions: [
      { header: "Scope", question: "Delete old folders?", multiSelect: false, options: [{ label: "Yes" }, { label: "No" }] },
    ],
  }, { toolUseID: "tool_ask_1" });

  assert.ok(events.some((e) => e.type === "permission_request" && e.kind === "question" && e.title === "Scope"));
  const resolved = claude.resolvePermission(conversationId, "tool_ask_1", { answers: { "Delete old folders?": ["Yes"] } });
  assert.equal(resolved.ok, true);
  const decision = await askPromise;
  assert.equal(decision.behavior, "allow");
  assert.equal(decision.updatedInput.answers["Delete old folders?"], "Yes");
  stopStream?.();
});

test("ClaudeManager inherits annotations/providerSettings YOLO on omitted sendMessage, resolves pending approvals, tracks live steps DONE, and deduplicates disk vs live turn", async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "cybr-claude-yolo-live-"));
  const store = new ProviderSettingsStore(path.join(dir, "provider-settings.json"));
  const { ProviderAnnotations } = await import("../provider-annotations.mjs");
  const { claudeConvId } = await import("../claude-manager.mjs");
  const annotations = new ProviderAnnotations(path.join(dir, "annotations.json"));

  try {
    store.update({ provider: "claude", settings: { approvalMode: "yolo" } });
    let sdkOpts = null;
    let pushMsg = null;
    let finishStream = null;
    const diskMessages = [];

    const rawId = "de".repeat(16);
    const convId = claudeConvId(rawId);
    annotations.update(convId, { approvalMode: "yolo" });

    const claude = new ClaudeManager({
      executable: process.execPath,
      annotations,
      providerSettings: store,
    });
    claude.registerSessionMeta({
      sessionId: rawId,
      cwd: dir,
      summary: "Branch work",
      lastModified: Date.now(),
    });
    claude.loadSdk = async () => ({
      listSessions: async () => [],
      getSessionInfo: async () => ({ sessionId: rawId, cwd: dir, summary: "Branch work", lastModified: Date.now() }),
      getSessionMessages: async () => diskMessages,
      query({ options }) {
        sdkOpts = options;
        const q = [];
        let wake = null;
        pushMsg = (m) => { q.push(m); wake?.(); };
        async function* gen() {
          while (true) {
            if (q.length) {
              const next = q.shift();
              if (next === "__END__") return;
              yield next;
              continue;
            }
            await new Promise((r) => { wake = r; });
            wake = null;
          }
        }
        finishStream = () => pushMsg("__END__");
        const it = gen();
        it.setModel = async () => {};
        it.setPermissionMode = async (m) => { sdkOpts._switchedMode = m; };
        it.applyFlagSettings = async () => {};
        it.interrupt = async () => { finishStream?.(); };
        return it;
      },
    });

    // Send "Continue" without explicit approvalMode: must inherit YOLO & pass bypassPermissions
    await claude.sendMessage(convId, { text: "Continue from where you stopped" });
    assert.equal(sdkOpts.permissionMode, "bypassPermissions");

    const allowDecision = await sdkOpts.canUseTool("Bash", { command: "python x.py > out.txt" }, {
      toolUseID: "tool_bash_redir",
      decisionReason: "A file redirect in this command can't be checked before it runs",
    });
    assert.equal(allowDecision.behavior, "allow");

    // Multi-block streaming text inserts paragraph separation; tool_use -> tool_result marks step DONE
    pushMsg({ type: "stream_event", event: { type: "content_block_start", content_block: { type: "text" } } });
    pushMsg({ type: "stream_event", event: { type: "content_block_delta", delta: { type: "text_delta", text: "First step done." } } });
    pushMsg({ type: "stream_event", event: { type: "content_block_start", content_block: { type: "tool_use", id: "tu_live_1", name: "Bash" } } });
    pushMsg({ type: "assistant", message: { role: "assistant", content: [{ type: "tool_use", id: "tu_live_1", name: "Bash", input: { command: "echo ok", description: "Run check" } }] } });
    await new Promise((r) => setTimeout(r, 20));

    let tr = await claude.getTranscriptPayload(convId, { limit: 16 });
    assert.equal(tr.items.filter((i) => i.kind === "assistant").length, 1);
    assert.equal(tr.items.at(-1).activity.steps[0].status, "RUNNING");
    assert.equal(tr.items.at(-1).activity.steps[0].summary, "Run check");

    // tool_result arrives AND disk already flushed the assistant item: must NOT duplicate assistant item and must mark step DONE
    pushMsg({ type: "user", message: { role: "user", content: [{ type: "tool_result", tool_use_id: "tu_live_1", content: "ok" }] } });
    pushMsg({ type: "stream_event", event: { type: "content_block_start", content_block: { type: "text" } } });
    pushMsg({ type: "stream_event", event: { type: "content_block_delta", delta: { type: "text_delta", text: "Second paragraph." } } });
    await new Promise((r) => setTimeout(r, 20));

    const liveObj = claude.liveByRawId.get(rawId);
    assert.equal(liveObj.liveAssistant.text, "First step done.\n\nSecond paragraph.");
    assert.equal(liveObj.liveAssistant.steps[0].status, "DONE");

    diskMessages.push(
      { type: "user", uuid: "u_disk", timestamp: new Date().toISOString(), message: { role: "user", content: "Continue from where you stopped" } },
      {
        type: "assistant",
        uuid: "a_disk",
        timestamp: new Date().toISOString(),
        message: {
          role: "assistant",
          model: "claude-opus-4-6",
          content: [
            { type: "text", text: "First step done." },
            { type: "tool_use", id: "tu_live_1", name: "Bash", input: { command: "echo ok", description: "Run check" } },
          ],
        },
      },
      { type: "user", uuid: "u_tr", timestamp: new Date().toISOString(), message: { role: "user", content: [{ type: "tool_result", tool_use_id: "tu_live_1", content: "ok" }] } },
    );

    tr = await claude.getTranscriptPayload(convId, { limit: 16 });
    assert.equal(tr.items.length, 2); // 1 user + 1 merged live assistant (no duplicate second assistant!)
    assert.equal(tr.items[1].isLive, true);
    assert.equal(tr.items[1].activity.steps.length, 1);
    assert.equal(tr.items[1].activity.steps[0].status, "DONE");

    // If a chat was switched from ask -> yolo while a non-question Bash approval was pending, setSessionConfig auto-approves it
    await claude.setSessionConfig(convId, { approvalMode: "ask" });
    const pendingBash = sdkOpts.canUseTool("Bash", { command: "ls" }, { toolUseID: "tu_wait" });
    assert.equal(liveObj.pendingPermissions.size, 1);
    await claude.setSessionConfig(convId, { approvalMode: "yolo" });
    const autoResolved = await pendingBash;
    assert.equal(autoResolved.behavior, "allow");
    assert.equal(liveObj.pendingPermissions.size, 0);

    finishStream?.();
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
