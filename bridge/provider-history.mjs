import fs from "node:fs/promises";
import path from "node:path";
import { createHash } from "node:crypto";

const providers = { codex: "Codex", claude: "Claude Code", gemini: "Gemini" };
const digest = (value) => createHash("sha256").update(value).digest("hex").slice(0, 32);
const text = (value, max = 4096) => typeof value === "string" ? value.slice(0, max) : "";
const isPathEqual = (a, b) => process.platform === "win32" ? a.toLowerCase() === b.toLowerCase() : a === b;
const time = (x) => typeof x === "string" && Number.isFinite(Date.parse(x)) ? new Date(x).toISOString() : "";
const inside = (dir, file) => {
  const rel = path.relative(dir, file);
  return rel && rel !== ".." && !rel.startsWith(".." + path.sep) && !path.isAbsolute(rel);
};
const withTextBlocks = (content, allowed) => typeof content === "string" ? content :
  Array.isArray(content) ? content.filter(x => allowed.includes(x?.type)).map(x => text(x.text)).filter(Boolean).join("\n") : "";

export function parseProviderTranscript(provider, bytes) {
  const result = { items: [], projectPaths: [], sessionIds: [], createTime: "", updateTime: "" };
  const push = (kind, body, timestamp, model) => {
    if (!body?.trim() || /^<(local-command|command-(name|message|args)|system-reminder)/i.test(body)) return;
    result.items.push({stepIndex: result.items.length, kind, text: text(body, 4096), timestamp: time(timestamp), model: text(model, 100)});
  };
  if (provider === "gemini") {
    const data = JSON.parse(bytes);
    if (!Array.isArray(data.messages) || typeof data.sessionId !== "string" || !data.sessionId) throw new Error("format");
    result.projectHash = data.projectHash;
    result.sessionIds.push(data.sessionId);
    result.createTime = time(data.startTime);
    result.updateTime = time(data.lastUpdated);
    for (const row of data.messages) {
      if (row?.type !== "user" && row?.type !== "gemini") continue;
      push(row.type === "user" ? "user" : "assistant", withTextBlocks(row.content, ["text"]) ||
        (Array.isArray(row.content) ? row.content.filter(x => x?.text && x.type == null).map(x=>text(x.text)).join("\n") : ""), row.timestamp, row.model);
    }
  } else {
    for (const line of bytes.split(/\r?\n/)) {
      if (!line.trim()) continue;
      const row = JSON.parse(line);
      if (provider === "codex") {
        if (row.type === "session_meta") {
          if (row.payload?.cwd) result.projectPaths.push(row.payload.cwd);
          if (row.payload?.id) result.sessionIds.push(row.payload.id);
          result.createTime ||= time(row.timestamp);
        }
        const p = row.payload;
        if (row.type !== "response_item" || p?.type !== "message" || !["user", "assistant"].includes(p.role)) continue;
        push(p.role, withTextBlocks(p.content, p.role === "user" ? ["input_text"] : ["output_text"]), row.timestamp, p.model);
      } else {
        if (row.cwd) result.projectPaths.push(row.cwd);
        if (row.sessionId) result.sessionIds.push(row.sessionId);
        if (!["user", "assistant"].includes(row.type) || row.message?.role !== row.type || row.isSidechain || row.isMeta) continue;
        push(row.type, withTextBlocks(row.message.content, ["text"]), row.timestamp, row.message.model);
      }
    }
  }
  result.createTime ||= result.items.find(x=>x.timestamp)?.timestamp || "";
  result.updateTime ||= result.items.findLast(x=>x.timestamp)?.timestamp || result.createTime;
  return result;
}

export class ProviderHistory {
  #cache = new Map();
  #next = 0;
  #refresh = null;
  #projects;
  constructor(config) {
    this.#projects = Array.isArray(config?.transcripts) ? config.transcripts.slice(0, 16) : [];
    this.omitted = Array.isArray(config?.transcripts) && config.transcripts.length > 16;
  }
  async #read(entry) {
    const {provider, project, transcript, transcriptRoot, projectHash} = entry;
    if (!Object.hasOwn(providers, provider) || ![project, transcript, transcriptRoot].every(x => typeof x === "string" && path.isAbsolute(x))) throw Error("invalid opt-in entry");
    const file = await fs.realpath(transcript), root = await fs.realpath(transcriptRoot);
    const cwd = await fs.realpath(project);
    if (!(await fs.stat(cwd)).isDirectory() || !inside(root, file) || !isPathEqual(file, path.resolve(transcript)) ||
        !(provider === "gemini" ? /^session-.*\.json$/i : provider === "codex" ? /^rollout-.*\.jsonl$/i : /^[\da-f-]{36}\.jsonl$/i).test(path.basename(file))) throw Error("not a selected transcript");
    const stat = await fs.stat(file);
    if (!stat.isFile() || stat.size > 512*1024) throw Error("transcript exceeds 512 KiB; use a smaller source");
    const handle = await fs.open(file, "r");
    let bytes;
    try {
      const same = await handle.stat();
      if (!same.isFile() || same.ino !== stat.ino || same.dev !== stat.dev) throw Error("transcript changed");
      const buffer = Buffer.alloc(512*1024 + 1);
      let length = 0;
      while (length < buffer.length) {
        const {bytesRead} = await handle.read(buffer, length, buffer.length - length, length);
        if (!bytesRead) break;
        length += bytesRead;
      }
      if (length > 512*1024) throw Error("transcript exceeds 512 KiB; use a smaller source");
      bytes = buffer.toString("utf8", 0, length);
    } finally { await handle.close(); }
    const out = parseProviderTranscript(provider, bytes);
    const ids = new Set(out.sessionIds);
    if (ids.size !== 1 || ![...ids][0] || (provider === "gemini" ?
      !(typeof projectHash === "string" && /^[a-f\d]{64}$/i.test(projectHash) && out.projectHash === projectHash) :
      !out.projectPaths.length || !out.projectPaths.every(x=>typeof x === "string" && path.isAbsolute(x) && isPathEqual(path.resolve(x), cwd)))) throw Error("project or session identity mismatch");
    const keyCwd = process.platform === "win32" ? cwd.toLowerCase() : cwd;
    const id = "provider:" + provider + ":" + digest(keyCwd + "\0" + [...ids][0]);
    const title = out.items.find(x=>x.kind==="user")?.text.trim().split(/\r?\n/)[0].slice(0,100) || "Conversation";
    const conversation = {id, source:"provider_history", provider, providerLabel:providers[provider],
      metadata:{projectId:"provider-project:" + digest(keyCwd), createTime:out.createTime},
      annotations:{title}, state:{summary:path.basename(cwd), updateTime:out.updateTime, runState:"RUN_STATE_IDLE"},
      telemetry:{statusLabel:"Read-only history", derivedState:"idle"}};
    const items = out.items.slice(-100);
    return { conversation, items, statusLabel:"Read-only history", statusDetail:out.items.length > 100 ? "Latest 100 messages" : "",
      derivedState:"idle", totalSteps:out.items.length };
  }
  async #load() {
    if (this.#refresh) return this.#refresh;
    if (this.#next > Date.now()) return;
    this.#refresh = (async()=>{
      const next = new Map(), errors = this.omitted ? ["Provider history: only 16 selected transcripts supported"] : [];
      for (const entry of this.#projects) {
        try {
          const data = await this.#read(entry);
          next.set(data.conversation.id, data);
        } catch (error) {
          const name = typeof entry?.provider === "string" && Object.hasOwn(providers, entry.provider) ? providers[entry.provider] : "Provider history";
          const reason = error?.message;
          errors.push(name + ": " + (["invalid opt-in entry","not a selected transcript","project or session identity mismatch","transcript exceeds 512 KiB; use a smaller source"].includes(reason) ? reason : "selected transcript missing, inaccessible or unreadable"));
        }
      }
      this.#cache = next;
      this.errors = errors;
      this.#next = Date.now() + 30000;
    })();
    try { await this.#refresh; } finally { this.#refresh = null; }
  }
  async list() {
    await this.#load();
    return { rows:[...this.#cache.values()].map(x=>x.conversation), errors:this.errors || [] };
  }
  async read(id) {
    await this.#load();
    return this.#cache.get(id);
  }
}
