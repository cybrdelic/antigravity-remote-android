import fs from "node:fs";
import path from "node:path";

export function modelFamilyLabel(model) {
  const raw = String(model || "").trim();
  const m = raw.toLowerCase();
  if (!m) return "Gemini 4 Neon";
  if (m === "<synthetic>") return "Claude";
  if (m.includes("fable-5") && m.includes("1m")) return "Claude Opus 4.7 (1M)";
  if (m.includes("fable-5")) return "Claude Opus 4.7";
  if (m.includes("codex") || m.includes("gpt-5") || /^o[134](?:-|$)/.test(m)) return raw;
  if (m.includes("neon")) return "Gemini 4 Neon";
  if (m.includes("carbon")) return "Gemini 4 Carbon";
  if (m.includes("hydrogen")) return "Gemini 4 Hydrogen";
  if (m.includes("argon")) return "Gemini 4 Argon";
  if (m.includes("claude") || m.includes("opus") || m.includes("sonnet") || m.includes("haiku")) {
    return raw.includes("-") ? raw : "Claude";
  }
  if (m.includes("3.8") || m.includes("3.7") || m.includes("3.6") || m.includes("flash")) return "Gemini Flash";
  if (m.includes("3.1") || m.includes("pro")) return "Gemini Pro";
  return raw;
}

function emptyBucket() {
  return {
    inputTokens: 0,
    outputTokens: 0,
    cacheReadTokens: 0,
    totalTokens: 0,
    turns: 0,
    responses: 0,
    byModel: {},
  };
}

function addTokenEvent(b, modelFam, inTok, outTok, cacheTok, countAsTurn = false) {
  b.inputTokens += inTok;
  b.outputTokens += outTok;
  b.cacheReadTokens += cacheTok;
  b.totalTokens += inTok + outTok;
  b.responses += 1;
  if (countAsTurn) b.turns += 1;
  const key = modelFam || "Unknown";
  const prev = b.byModel[key] || {
    model: key,
    inputTokens: 0,
    outputTokens: 0,
    cacheReadTokens: 0,
    totalTokens: 0,
    responses: 0,
  };
  prev.inputTokens += inTok;
  prev.outputTokens += outTok;
  prev.cacheReadTokens += cacheTok;
  prev.totalTokens += inTok + outTok;
  prev.responses += 1;
  b.byModel[key] = prev;
}

function finalizeBucket(b) {
  return {
    inputTokens: b.inputTokens,
    outputTokens: b.outputTokens,
    cacheReadTokens: b.cacheReadTokens,
    totalTokens: b.totalTokens,
    turns: b.turns,
    responses: b.responses,
    byModel: Object.values(b.byModel).sort((a, x) => x.totalTokens - a.totalTokens),
  };
}

function collectFilesRecursive(rootDir, ext, out = [], depth = 0) {
  if (!rootDir || depth > 5 || !fs.existsSync(rootDir)) return out;
  let entries;
  try {
    entries = fs.readdirSync(rootDir, { withFileTypes: true });
  } catch {
    return out;
  }
  for (const e of entries) {
    const full = path.join(rootDir, e.name);
    if (e.isDirectory()) {
      if (e.name.startsWith(".")) continue;
      collectFilesRecursive(full, ext, out, depth + 1);
    } else if (e.isFile() && e.name.endsWith(ext)) {
      out.push(full);
    }
  }
  return out;
}

export function parseCodexSessionEvents(raw, fallbackTs) {
  const events = [];
  let model = "gpt-5.3-codex";
  let prevIn = 0;
  let prevCached = 0;
  let prevOut = 0;
  for (const line of String(raw || "").split(/\r?\n/)) {
    if (!line) continue;
    let row;
    try {
      row = JSON.parse(line);
    } catch {
      continue;
    }
    const ts = Date.parse(row.timestamp || "") || fallbackTs;
    if (row.type === "turn_context" && row.payload?.model) {
      model = String(row.payload.model);
      continue;
    }
    if (row.type !== "event_msg" || !row.payload) continue;
    const p = row.payload;
    if (p.type === "user_message") {
      events.push({ ts, user: true });
    } else if (p.type === "token_count" && p.info?.total_token_usage) {
      const tot = p.info.total_token_usage;
      const totIn = Number(tot.input_tokens || 0);
      const totCached = Number(tot.cached_input_tokens || 0);
      const totOut = Number(tot.output_tokens || 0);
      const dIn = Math.max(0, totIn - prevIn);
      const dCached = Math.max(0, totCached - prevCached);
      const dOut = Math.max(0, totOut - prevOut);
      if (totIn >= prevIn) prevIn = totIn;
      if (totCached >= prevCached) prevCached = totCached;
      if (totOut >= prevOut) prevOut = totOut;
      const uncachedIn = Math.max(0, dIn - dCached);
      if (uncachedIn + dCached + dOut > 0) {
        events.push({
          ts,
          model: modelFamilyLabel(model),
          inTok: uncachedIn,
          outTok: dOut,
          cacheTok: dCached,
        });
      }
    }
  }
  return events;
}

export function parseClaudeSessionEvents(raw, fallbackTs) {
  const userTurns = [];
  const assistantByKey = new Map();
  let lastModel = "claude";
  let anonIdx = 0;

  for (const line of String(raw || "").split(/\r?\n/)) {
    if (!line) continue;
    let row;
    try {
      row = JSON.parse(line);
    } catch {
      continue;
    }
    if (row.isMeta || row.isSidechain) continue;
    const ts = Date.parse(row.timestamp || "") || fallbackTs;
    const m = row.message;
    if (row.type === "user" && m) {
      const blocks = Array.isArray(m.content) ? m.content : [];
      const hasOnlyToolResult = blocks.length > 0 && blocks.every((b) => b?.type === "tool_result");
      if (!hasOnlyToolResult) {
        userTurns.push({ ts, user: true });
      }
      continue;
    }
    if (row.type === "assistant" && m?.usage && typeof m.usage === "object") {
      const rawModel = typeof m.model === "string" ? m.model.trim() : "";
      if (rawModel && rawModel !== "<synthetic>") {
        lastModel = rawModel;
      }
      if (rawModel === "<synthetic>") continue;
      const u = m.usage;
      const inTok = Number(u.input_tokens || 0);
      const outTok = Number(u.output_tokens || 0);
      const cacheTok = Number(u.cache_read_input_tokens || 0) + Number(u.cache_creation_input_tokens || 0);
      if (inTok + outTok + cacheTok <= 0) continue;
      const key = typeof m.id === "string" && m.id ? m.id : (row.uuid || `anon:${anonIdx++}`);
      assistantByKey.set(key, {
        ts,
        model: modelFamilyLabel(rawModel || lastModel),
        inTok,
        outTok,
        cacheTok,
      });
    }
  }
  return [...userTurns, ...assistantByKey.values()];
}

function parseGeminiTranscriptEvents(raw, fallbackTs) {
  const events = [];
  for (const line of String(raw || "").split(/\r?\n/)) {
    if (!line) continue;
    let row;
    try {
      row = JSON.parse(line);
    } catch {
      continue;
    }
    if (row.type === "USER_INPUT") {
      events.push({ ts: Date.parse(row.created_at || "") || fallbackTs, user: true });
    } else if (row.type === "PLANNER_RESPONSE") {
      const inTok = Number(row.input_tokens || 0);
      const outTok = Number(row.output_tokens || 0);
      const cacheTok = Number(row.cache_read_tokens || 0);
      if (inTok + outTok + cacheTok > 0) {
        events.push({
          ts: Date.parse(row.created_at || "") || fallbackTs,
          model: modelFamilyLabel(row.model || ""),
          inTok,
          outTok,
          cacheTok,
        });
      }
    }
  }
  return events;
}

function readCachedEvents(filePath, parser, cache) {
  let st;
  try {
    st = fs.statSync(filePath);
  } catch {
    return null;
  }
  const prev = cache.get(filePath);
  if (prev && prev.mtimeMs === st.mtimeMs && prev.size === st.size) {
    return prev.events;
  }
  try {
    const raw = fs.readFileSync(filePath, "utf8");
    const events = parser(raw, st.mtimeMs);
    cache.set(filePath, { mtimeMs: st.mtimeMs, size: st.size, events });
    return events;
  } catch {
    return [];
  }
}

export function aggregateAllProvidersUsage({
  brainRoot,
  codexSessionsRoot,
  claudeProjectsRoot,
  cliEvents = [],
  geminiRunning = 0,
  codexRunning = 0,
  claudeRunning = 0,
  claudePlan = "",
  usageCache = new Map(),
  now = Date.now(),
}) {
  const cutoff5h = now - 5 * 3600 * 1000;
  const cutoff7d = now - 7 * 24 * 3600 * 1000;

  const makeState = (id, label, plan, quotaNote) => ({
    id,
    label,
    plan,
    quotaNote,
    conversationCount: 0,
    runningCount: 0,
    w5h: emptyBucket(),
    w7d: emptyBucket(),
    all: emptyBucket(),
  });

  const provs = {
    gemini: makeState(
      "gemini",
      "Gemini / Antigravity",
      "Antigravity",
      "Measured from local Antigravity transcripts & agy CLI runs (account % is shown inside Antigravity Desktop /usage)."
    ),
    codex: makeState(
      "codex",
      "Codex",
      "ChatGPT / Codex",
      "Measured from local Codex session logs alongside live Codex 5h & 7d account limits."
    ),
    claude: makeState(
      "claude",
      "Claude Code",
      claudePlan || "Claude Code",
      "Measured from local Claude session logs alongside SDK 5h & 7d rate limits."
    ),
  };
  provs.gemini.runningCount = geminiRunning;
  provs.codex.runningCount = codexRunning;
  provs.claude.runningCount = claudeRunning;

  const total5h = emptyBucket();
  const total7d = emptyBucket();
  const totalAll = emptyBucket();

  const applyEvents = (provState, events, defaultTurn = false) => {
    for (const ev of events) {
      if (ev.user) {
        provState.all.turns += 1;
        totalAll.turns += 1;
        if (ev.ts >= cutoff7d) {
          provState.w7d.turns += 1;
          total7d.turns += 1;
        }
        if (ev.ts >= cutoff5h) {
          provState.w5h.turns += 1;
          total5h.turns += 1;
        }
      } else {
        addTokenEvent(provState.all, ev.model, ev.inTok, ev.outTok, ev.cacheTok, defaultTurn);
        addTokenEvent(totalAll, ev.model, ev.inTok, ev.outTok, ev.cacheTok, defaultTurn);
        if (ev.ts >= cutoff7d) {
          addTokenEvent(provState.w7d, ev.model, ev.inTok, ev.outTok, ev.cacheTok, defaultTurn);
          addTokenEvent(total7d, ev.model, ev.inTok, ev.outTok, ev.cacheTok, defaultTurn);
        }
        if (ev.ts >= cutoff5h) {
          addTokenEvent(provState.w5h, ev.model, ev.inTok, ev.outTok, ev.cacheTok, defaultTurn);
          addTokenEvent(total5h, ev.model, ev.inTok, ev.outTok, ev.cacheTok, defaultTurn);
        }
      }
    }
  };

  // 1. Gemini / Antigravity transcripts + agy CLI
  try {
    if (brainRoot && fs.existsSync(brainRoot)) {
      for (const d of fs.readdirSync(brainRoot, { withFileTypes: true })) {
        if (!d.isDirectory() || d.name.startsWith("_")) continue;
        const logPath = path.join(brainRoot, d.name, ".system_generated", "logs", "transcript.jsonl");
        const events = readCachedEvents(logPath, parseGeminiTranscriptEvents, usageCache);
        if (!events) continue;
        provs.gemini.conversationCount += 1;
        applyEvents(provs.gemini, events);
      }
    }
  } catch {}

  for (const ev of cliEvents) {
    applyEvents(provs.gemini, [{
      ts: Number(ev.ts || now),
      model: modelFamilyLabel(ev.model || "agy-cli"),
      inTok: Number(ev.inputTokens || 0),
      outTok: Number(ev.outputTokens || 0),
      cacheTok: Number(ev.cacheReadTokens || 0),
    }], true);
  }

  // 2. Codex session JSONLs
  const codexFiles = collectFilesRecursive(codexSessionsRoot, ".jsonl");
  for (const f of codexFiles) {
    const events = readCachedEvents(f, parseCodexSessionEvents, usageCache);
    if (!events) continue;
    provs.codex.conversationCount += 1;
    applyEvents(provs.codex, events);
  }

  // 3. Claude Code session JSONLs
  const claudeFiles = collectFilesRecursive(claudeProjectsRoot, ".jsonl");
  const subSeg = `${path.sep}subagents${path.sep}`;
  for (const f of claudeFiles) {
    const events = readCachedEvents(f, parseClaudeSessionEvents, usageCache);
    if (!events) continue;
    if (!f.includes(subSeg)) provs.claude.conversationCount += 1;
    applyEvents(provs.claude, events);
  }

  const totalConversations = provs.gemini.conversationCount + provs.codex.conversationCount + provs.claude.conversationCount;
  const totalRunning = geminiRunning + codexRunning + claudeRunning;

  return {
    generatedAt: new Date(now).toISOString(),
    conversationCount: totalConversations,
    runningCount: totalRunning,
    quotaNote: "Measured from local session logs across Gemini, Codex, and Claude Code.",
    window5h: finalizeBucket(total5h),
    window7d: finalizeBucket(total7d),
    allTime: finalizeBucket(totalAll),
    byProvider: ["codex", "claude", "gemini"].map((k) => ({
      id: provs[k].id,
      label: provs[k].label,
      plan: provs[k].plan,
      quotaNote: provs[k].quotaNote,
      conversationCount: provs[k].conversationCount,
      runningCount: provs[k].runningCount,
      window5h: finalizeBucket(provs[k].w5h),
      window7d: finalizeBucket(provs[k].w7d),
      allTime: finalizeBucket(provs[k].all),
    })),
  };
}
