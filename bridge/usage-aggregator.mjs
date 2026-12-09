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

function mergeBucket(dst, src) {
  dst.inputTokens += src.inputTokens;
  dst.outputTokens += src.outputTokens;
  dst.cacheReadTokens += src.cacheReadTokens;
  dst.totalTokens += src.totalTokens;
  dst.turns += src.turns;
  dst.responses += src.responses;
  for (const [modelFam, mv] of Object.entries(src.byModel)) {
    const prev = dst.byModel[modelFam] || {
      model: modelFam,
      inputTokens: 0,
      outputTokens: 0,
      cacheReadTokens: 0,
      totalTokens: 0,
      responses: 0,
    };
    prev.inputTokens += mv.inputTokens;
    prev.outputTokens += mv.outputTokens;
    prev.cacheReadTokens += mv.cacheReadTokens;
    prev.totalTokens += mv.totalTokens;
    prev.responses += mv.responses;
    dst.byModel[modelFam] = prev;
  }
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

function forEachJsonLine(raw, keywords, onRow) {
  const s = String(raw || "");
  let pos = 0;
  while (pos < s.length) {
    let nl = s.indexOf("\n", pos);
    if (nl === -1) nl = s.length;
    const end = nl > pos && s.charCodeAt(nl - 1) === 13 ? nl - 1 : nl;
    if (end > pos) {
      const line = s.slice(pos, end);
      if (keywords.some((kw) => line.includes(kw))) {
        try {
          onRow(JSON.parse(line));
        } catch {}
      }
    }
    pos = nl + 1;
  }
}

function parseCodexDelta(raw, fallbackTs, state) {
  const events = [];
  forEachJsonLine(raw, ['"turn_context"', '"token_count"', '"user_message"'], (row) => {
    const ts = Date.parse(row.timestamp || "") || fallbackTs;
    if (row.type === "turn_context" && row.payload?.model) {
      state.model = String(row.payload.model);
      return;
    }
    if (row.type !== "event_msg" || !row.payload) return;
    const p = row.payload;
    if (p.type === "user_message") {
      events.push({ ts, user: true });
    } else if (p.type === "token_count" && p.info?.total_token_usage) {
      const tot = p.info.total_token_usage;
      const totIn = Number(tot.input_tokens || 0);
      const totCached = Number(tot.cached_input_tokens || 0);
      const totOut = Number(tot.output_tokens || 0);
      if (totIn < state.prevIn || totCached < state.prevCached || totOut < state.prevOut) {
        state.resetDetected = true;
        return;
      }
      const dIn = totIn - state.prevIn;
      const dCached = totCached - state.prevCached;
      const dOut = totOut - state.prevOut;
      state.prevIn = totIn;
      state.prevCached = totCached;
      state.prevOut = totOut;
      const uncachedIn = Math.max(0, dIn - dCached);
      if (uncachedIn + dCached + dOut > 0) {
        events.push({
          ts,
          model: modelFamilyLabel(state.model),
          inTok: uncachedIn,
          outTok: dOut,
          cacheTok: dCached,
        });
      }
    }
  });
  return events;
}

export function parseCodexSessionEvents(raw, fallbackTs) {
  const state = { model: "gpt-5.3-codex", prevIn: 0, prevCached: 0, prevOut: 0, resetDetected: false };
  return parseCodexDelta(raw, fallbackTs, state);
}

export function parseClaudeSessionEvents(raw, fallbackTs) {
  const userTurns = [];
  const assistantByKey = new Map();
  let lastModel = "claude";
  let anonIdx = 0;

  forEachJsonLine(raw, ['"user"', '"usage"'], (row) => {
    if (row.isMeta || row.isSidechain) return;
    const ts = Date.parse(row.timestamp || "") || fallbackTs;
    const m = row.message;
    if (row.type === "user" && m) {
      const blocks = Array.isArray(m.content) ? m.content : [];
      const hasOnlyToolResult = blocks.length > 0 && blocks.every((b) => b?.type === "tool_result");
      if (!hasOnlyToolResult) {
        userTurns.push({ ts, user: true });
      }
      return;
    }
    if (row.type === "assistant" && m?.usage && typeof m.usage === "object") {
      const rawModel = typeof m.model === "string" ? m.model.trim() : "";
      if (rawModel && rawModel !== "<synthetic>") {
        lastModel = rawModel;
      }
      if (rawModel === "<synthetic>") return;
      const u = m.usage;
      const inTok = Number(u.input_tokens || 0);
      const outTok = Number(u.output_tokens || 0);
      const cacheTok = Number(u.cache_read_input_tokens || 0) + Number(u.cache_creation_input_tokens || 0);
      if (inTok + outTok + cacheTok <= 0) return;
      const key = typeof m.id === "string" && m.id ? m.id : (row.uuid || `anon:${anonIdx++}`);
      assistantByKey.set(key, {
        ts,
        model: modelFamilyLabel(rawModel || lastModel),
        inTok,
        outTok,
        cacheTok,
      });
    }
  });
  return [...userTurns, ...assistantByKey.values()];
}

function parseGeminiTranscriptEvents(raw, fallbackTs) {
  const events = [];
  forEachJsonLine(raw, ['"USER_INPUT"', '"PLANNER_RESPONSE"'], (row) => {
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
  });
  return events;
}

function compactRecentEvents(recentEvents, cutoffRecent) {
  const kept = recentEvents.filter((ev) => ev.ts >= cutoffRecent);
  if (kept.length <= 64) return kept;
  const binned = new Map();
  for (const ev of kept) {
    const bTs = Math.floor(ev.ts / 60_000) * 60_000;
    const key = ev.user ? `U:${bTs}` : `M:${bTs}:${ev.model || ""}`;
    if (ev.user) {
      const prev = binned.get(key) || { ts: bTs, user: true, turns: 0 };
      prev.turns += ev.turns || 1;
      binned.set(key, prev);
    } else {
      const prev = binned.get(key) || { ts: bTs, model: ev.model, inTok: 0, outTok: 0, cacheTok: 0, responses: 0 };
      prev.inTok += ev.inTok || 0;
      prev.outTok += ev.outTok || 0;
      prev.cacheTok += ev.cacheTok || 0;
      prev.responses += ev.responses || 1;
      binned.set(key, prev);
    }
  }
  return Array.from(binned.values());
}

function summarizeEvents(events, cutoffRecent) {
  const allBucket = emptyBucket();
  const recentEvents = [];
  for (const ev of events) {
    if (ev.user) {
      allBucket.turns += ev.turns || 1;
    } else {
      addTokenEvent(allBucket, ev.model, ev.inTok, ev.outTok, ev.cacheTok, false);
    }
    if (ev.ts >= cutoffRecent) {
      recentEvents.push(ev);
    }
  }
  return { allBucket, recentEvents: compactRecentEvents(recentEvents, cutoffRecent) };
}

function readRangeUtf8(filePath, start, end) {
  const len = end - start;
  if (len <= 0) return "";
  const fd = fs.openSync(filePath, "r");
  try {
    const buf = Buffer.allocUnsafe(len);
    let off = 0;
    while (off < len) {
      const n = fs.readSync(fd, buf, off, len - off, start + off);
      if (n <= 0) break;
      off += n;
    }
    return buf.subarray(0, off).toString("utf8");
  } finally {
    fs.closeSync(fd);
  }
}

function readCachedFileSummary(filePath, parser, cache, cutoff7d, cutoffRecent, isCodex = false) {
  let st;
  try {
    st = fs.statSync(filePath);
  } catch {
    return null;
  }
  const prev = cache.get(filePath);
  if (prev && prev.mtimeMs === st.mtimeMs && prev.size === st.size) {
    if (prev.recentCutoff <= cutoff7d) return prev;
  }
  try {
    // Fast O(delta) append read for growing Codex rollouts (avoids re-reading multi-MB logs)
    if (isCodex && prev && prev.codexState && typeof prev.parsedBytes === "number"
        && st.size > prev.parsedBytes && prev.recentCutoff <= cutoff7d) {
      const deltaRaw = readRangeUtf8(filePath, prev.parsedBytes, st.size);
      const lastNl = deltaRaw.lastIndexOf("\n");
      if (lastNl >= 0) {
        const completeText = deltaRaw.slice(0, lastNl + 1);
        const stateCopy = { ...prev.codexState, resetDetected: false };
        const deltaEvents = parseCodexDelta(completeText, st.mtimeMs, stateCopy);
        if (!stateCopy.resetDetected) {
          for (const ev of deltaEvents) {
            if (ev.user) prev.allBucket.turns += 1;
            else addTokenEvent(prev.allBucket, ev.model, ev.inTok, ev.outTok, ev.cacheTok, false);
            if (ev.ts >= cutoffRecent) prev.recentEvents.push(ev);
          }
          prev.recentEvents = compactRecentEvents(prev.recentEvents, cutoffRecent);
          prev.codexState = stateCopy;
          prev.parsedBytes = prev.parsedBytes + Buffer.byteLength(completeText, "utf8");
          prev.mtimeMs = st.mtimeMs;
          prev.size = st.size;
          return prev;
        }
      }
    }

    const raw = fs.readFileSync(filePath, "utf8");
    let codexState = null;
    let events;
    if (isCodex) {
      codexState = { model: "gpt-5.3-codex", prevIn: 0, prevCached: 0, prevOut: 0, resetDetected: false };
      events = parseCodexDelta(raw, st.mtimeMs, codexState);
    } else {
      events = parser(raw, st.mtimeMs);
    }
    const { allBucket, recentEvents } = summarizeEvents(events, cutoffRecent);
    const lastNl = raw.lastIndexOf("\n");
    const parsedBytes = lastNl >= 0 ? Buffer.byteLength(raw.slice(0, lastNl + 1), "utf8") : st.size;
    const entry = {
      mtimeMs: st.mtimeMs,
      size: st.size,
      recentCutoff: cutoffRecent,
      allBucket,
      recentEvents,
      ...(codexState ? { codexState, parsedBytes } : {}),
    };
    cache.set(filePath, entry);
    return entry;
  } catch {
    return { mtimeMs: 0, size: 0, recentCutoff: cutoffRecent, allBucket: emptyBucket(), recentEvents: [] };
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
  geminiPlan = "",
  claudePlan = "",
  usageCache = new Map(),
  now = Date.now(),
}) {
  const cutoff5h = now - 5 * 3600 * 1000;
  const cutoff7d = now - 7 * 24 * 3600 * 1000;
  const cutoffRecent = cutoff7d - 24 * 3600 * 1000;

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
      geminiPlan || "Antigravity",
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

  const applyRecentEvents = (provState, events, defaultTurn = false) => {
    for (const ev of events) {
      if (ev.user) {
        const turns = ev.turns || 1;
        if (ev.ts >= cutoff7d) {
          provState.w7d.turns += turns;
          total7d.turns += turns;
        }
        if (ev.ts >= cutoff5h) {
          provState.w5h.turns += turns;
          total5h.turns += turns;
        }
      } else {
        const addBucket = (b) => {
          const prevResp = b.responses;
          addTokenEvent(b, ev.model, ev.inTok, ev.outTok, ev.cacheTok, defaultTurn);
          if (ev.responses && ev.responses > 1) {
            b.responses = prevResp + ev.responses;
            const bm = b.byModel[ev.model || "Unknown"];
            if (bm) bm.responses += ev.responses - 1;
          }
        };
        if (ev.ts >= cutoff7d) {
          addBucket(provState.w7d);
          addBucket(total7d);
        }
        if (ev.ts >= cutoff5h) {
          addBucket(provState.w5h);
          addBucket(total5h);
        }
      }
    }
  };

  const applySummary = (provState, summary) => {
    mergeBucket(provState.all, summary.allBucket);
    mergeBucket(totalAll, summary.allBucket);
    if (summary.recentEvents.length) {
      applyRecentEvents(provState, summary.recentEvents, false);
    }
  };

  // 1. Gemini / Antigravity transcripts + agy CLI
  try {
    if (brainRoot && fs.existsSync(brainRoot)) {
      for (const d of fs.readdirSync(brainRoot, { withFileTypes: true })) {
        if (!d.isDirectory() || d.name.startsWith("_")) continue;
        const logPath = path.join(brainRoot, d.name, ".system_generated", "logs", "transcript.jsonl");
        const summary = readCachedFileSummary(logPath, parseGeminiTranscriptEvents, usageCache, cutoff7d, cutoffRecent);
        if (!summary) continue;
        provs.gemini.conversationCount += 1;
        applySummary(provs.gemini, summary);
      }
    }
  } catch {}

  for (const ev of cliEvents) {
    const one = {
      ts: Number(ev.ts || now),
      model: modelFamilyLabel(ev.model || "agy-cli"),
      inTok: Number(ev.inputTokens || 0),
      outTok: Number(ev.outputTokens || 0),
      cacheTok: Number(ev.cacheReadTokens || 0),
    };
    addTokenEvent(provs.gemini.all, one.model, one.inTok, one.outTok, one.cacheTok, true);
    addTokenEvent(totalAll, one.model, one.inTok, one.outTok, one.cacheTok, true);
    applyRecentEvents(provs.gemini, [one], true);
  }

  // 2. Codex session JSONLs
  const codexFiles = collectFilesRecursive(codexSessionsRoot, ".jsonl");
  for (const f of codexFiles) {
    const summary = readCachedFileSummary(f, parseCodexSessionEvents, usageCache, cutoff7d, cutoffRecent, true);
    if (!summary) continue;
    provs.codex.conversationCount += 1;
    applySummary(provs.codex, summary);
  }

  // 3. Claude Code session JSONLs
  const claudeFiles = collectFilesRecursive(claudeProjectsRoot, ".jsonl");
  const subSeg = `${path.sep}subagents${path.sep}`;
  for (const f of claudeFiles) {
    const summary = readCachedFileSummary(f, parseClaudeSessionEvents, usageCache, cutoff7d, cutoffRecent);
    if (!summary) continue;
    if (!f.includes(subSeg)) provs.claude.conversationCount += 1;
    applySummary(provs.claude, summary);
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
