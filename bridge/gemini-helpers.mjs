import fs from "node:fs";

const MODEL_SLUG_ALIASES = new Map([
  ["gemini-4-neon-high", ["gemini 4 neon (high)"]],
  ["gemini-4-neon-xhigh", ["gemini 4 neon (xhigh)"]],
  ["gemini-4-neon-medium", ["gemini 4 neon (medium)"]],
  ["gemini-4-neon-low", ["gemini 4 neon (low)"]],
  ["gemini-4-carbon-high", ["gemini 4 carbon (high)"]],
  ["gemini-4-carbon-medium", ["gemini 4 carbon (medium)"]],
  ["gemini-4-carbon-low", ["gemini 4 carbon (low)"]],
  ["gemini-4-hydrogen-xhigh", ["gemini 4 hydrogen (xhigh)"]],
  ["gemini-4-hydrogen-high", ["gemini 4 hydrogen (high)"]],
  ["gemini-4-hydrogen-medium", ["gemini 4 hydrogen (medium)"]],
  ["gemini-4-hydrogen-low", ["gemini 4 hydrogen (low)"]],
  ["orchestrator", ["orchestrator (neon)", "orchestrator (auto)"]],
  ["gemini-pro-orchestrator-neon", ["orchestrator (neon)"]],
  ["gemini-pro-orchestrator", ["orchestrator (carbon)"]],
  ["gemini-pro-orchestrator-argon", ["orchestrator (argon)"]],
  ["claude-opus-5-5-high", ["claude opus 5.5 (high)"]],
  ["claude-opus-5-5-medium", ["claude opus 5.5 (medium)"]],
  ["claude-opus-5-5-low", ["claude opus 5.5 (low)"]],
  ["claude-sonnet-5-5-high", ["claude sonnet 5.5 (high)"]],
  ["claude-sonnet-5-5-medium", ["claude sonnet 5.5 (medium)"]],
  ["claude-sonnet-5-5-low", ["claude sonnet 5.5 (low)"]],
]);

/**
 * Resolves direct language_server.exe invocation from agentapi.bat so prompts with newlines,
 * quotes, %, &, |, or ^ bypass cmd.exe batch parsing completely.
 */
export function resolveAgentApiCommand(
  targetPath,
  { existsSync = fs.existsSync, readFileSync = fs.readFileSync } = {},
) {
  if (!targetPath) return null;
  if (!/\.(?:bat|cmd)$/i.test(targetPath)) {
    return existsSync(targetPath) ? { command: targetPath, prefixArgs: [], direct: true } : null;
  }
  if (!existsSync(targetPath)) return null;
  try {
    const content = readFileSync(targetPath, "utf8");
    const quoted = content.match(/"([^"\r\n]*?language_server[^"\r\n]*\.exe)"\s+agentapi\b/i);
    const bare = content.match(/(?:^|\s)([^\s"\r\n]*?language_server[^\s"\r\n]*\.exe)\s+agentapi\b/im);
    const exePath = (quoted?.[1] || bare?.[1] || "").trim();
    if (exePath && existsSync(exePath)) {
      return { command: exePath, prefixArgs: ["agentapi"], direct: true };
    }
  } catch {}
  return { command: "cmd.exe", prefixArgs: ["/c", targetPath], direct: false };
}

/**
 * Reads LS address/CSRF from process env or disk, reloading whenever ls-env.json updates on disk.
 */
export function readLiveLsEnv(
  lsEnvPath,
  {
    env = process.env,
    prevState = null,
    force = false,
    existsSync = fs.existsSync,
    statSync = fs.statSync,
    readFileSync = fs.readFileSync,
    writeFileSync = fs.writeFileSync,
  } = {},
) {
  const envAddr = env?.ANTIGRAVITY_LS_ADDRESS || "";
  const envToken = env?.ANTIGRAVITY_CSRF_TOKEN || "";

  let mtimeMs = -1;
  try {
    if (existsSync(lsEnvPath)) {
      mtimeMs = Math.round(statSync(lsEnvPath).mtimeMs);
    }
  } catch {}

  // Initial load: seed ls-env.json from startup process env if provided
  if (!prevState && envAddr && envToken) {
    let seededMtime = mtimeMs;
    try {
      let existing = null;
      if (existsSync(lsEnvPath)) {
        existing = JSON.parse(String(readFileSync(lsEnvPath, "utf8") || "").replace(/^\uFEFF/, ""));
      }
      if (!existing || existing.lsAddress !== envAddr || existing.csrfToken !== envToken) {
        writeFileSync(
          lsEnvPath,
          JSON.stringify({ lsAddress: envAddr, csrfToken: envToken, updatedAt: new Date().toISOString() }, null, 2),
          "utf8",
        );
        seededMtime = Math.round(statSync(lsEnvPath).mtimeMs);
      }
    } catch {}
    return { lsAddress: envAddr, csrfToken: envToken, mtimeMs: seededMtime, reloaded: false };
  }

  if (!force && prevState && prevState.lsAddress && prevState.csrfToken && mtimeMs >= 0 && prevState.mtimeMs === mtimeMs) {
    return { ...prevState, reloaded: false };
  }

  let lsAddress = "";
  let csrfToken = "";
  try {
    if (existsSync(lsEnvPath)) {
      const saved = JSON.parse(String(readFileSync(lsEnvPath, "utf8") || "").replace(/^\uFEFF/, ""));
      lsAddress = saved?.lsAddress || "";
      csrfToken = saved?.csrfToken || "";
    }
  } catch {}

  if (!lsAddress || !csrfToken) {
    lsAddress = lsAddress || envAddr;
    csrfToken = csrfToken || envToken;
  }

  return {
    lsAddress,
    csrfToken,
    mtimeMs,
    reloaded: Boolean(prevState && (prevState.lsAddress !== lsAddress || prevState.csrfToken !== csrfToken)),
  };
}

export function buildModelPlaceholderMap(clientModelConfigs) {
  const map = new Map();
  if (!Array.isArray(clientModelConfigs)) return map;
  const byLabel = new Map();
  for (const cfg of clientModelConfigs) {
    const label = String(cfg?.label || "").trim().toLowerCase();
    const model = String(cfg?.modelOrAlias?.model || "").trim();
    if (label && model) byLabel.set(label, model);
  }
  for (const [slug, labels] of MODEL_SLUG_ALIASES.entries()) {
    for (const lbl of labels) {
      const found = byLabel.get(lbl);
      if (found) {
        map.set(slug, found);
        break;
      }
    }
  }
  return map;
}

export function buildGeminiModelCandidates(rawModel, resolveTierParam, placeholderBySlug) {
  const raw = String(rawModel || "").trim();
  const candidates = [];
  const push = (val) => {
    if (val && !candidates.includes(val)) candidates.push(val);
  };
  if (raw) push(raw);
  const mapped = placeholderBySlug instanceof Map ? placeholderBySlug.get(raw.toLowerCase()) : "";
  if (mapped) push(mapped);
  if (typeof resolveTierParam === "function") {
    push(resolveTierParam(raw || "pro"));
  }
  return candidates.length ? candidates : ["pro"];
}

export function normalizeDesktopConversation(rawConv, defaults = {}) {
  const base = (rawConv && typeof rawConv === "object") ? { ...rawConv } : {};
  const id = String(base.id || defaults.id || "");
  if (id) base.id = id;
  base.provider = "gemini";
  base.providerLabel = defaults.providerLabel || "Gemini";
  base.source = "desktop";

  const state = (base.state && typeof base.state === "object") ? { ...base.state } : {};
  if (!state.runState && defaults.runState) state.runState = defaults.runState;
  if (!state.updateTime && defaults.updateTime) state.updateTime = defaults.updateTime;
  base.state = state;

  const annotations = (base.annotations && typeof base.annotations === "object") ? { ...base.annotations } : {};
  if (!annotations.title && defaults.title) annotations.title = defaults.title;
  if (!annotations.model && defaults.model) annotations.model = defaults.model;
  base.annotations = annotations;

  const metadata = (base.metadata && typeof base.metadata === "object") ? { ...base.metadata } : {};
  if (!metadata.projectId && defaults.projectId) metadata.projectId = defaults.projectId;
  base.metadata = metadata;

  if (defaults.telemetry && typeof defaults.telemetry === "object") {
    base.telemetry = { ...(base.telemetry || {}), ...defaults.telemetry };
  }
  return base;
}

export function isLsConnectionError(err) {
  const msg = String(err?.message || err || "").toLowerCase();
  const code = String(err?.code || err?.cause?.code || "").toUpperCase();
  return (
    code === "ECONNREFUSED"
    || code === "ECONNRESET"
    || code === "ETIMEDOUT"
    || code === "EPIPE"
    || msg.includes("fetch failed")
    || msg.includes("econnrefused")
    || msg.includes("econnreset")
    || msg.includes("http 401")
    || msg.includes("http 403")
    || msg.includes("csrf")
  );
}

function lruPut(map, key, value, maxEntries = 16) {
  if (map.has(key)) map.delete(key);
  map.set(key, value);
  if (map.size > maxEntries) {
    const oldest = map.keys().next().value;
    map.delete(oldest);
  }
}

function parseJsonlChunkInto(text, entry, startRowPos) {
  const lines = text.split(/\r?\n/);
  let rowPos = startRowPos;
  for (const line of lines) {
    if (!line) continue;
    try {
      const obj = JSON.parse(line);
      entry.rows.push(obj);
      const stepIdx = typeof obj.step_index === "number" ? obj.step_index : rowPos;
      if (
        Array.isArray(obj.truncated_fields)
        && (obj.truncated_fields.includes("content")
          || obj.truncated_fields.includes("thinking")
          || obj.truncated_fields.includes("tool_calls"))
      ) {
        entry.neededFullList.push({ stepIdx, rowPos });
      }
      if (obj.type === "SYSTEM_MESSAGE" && typeof obj.content === "string") {
        const m = obj.content.match(/Task id "([^"]+)" (?:finished|was cancell?ed) with result:\s*([\s\S]*?)(?:\nLog:|$)/);
        if (m && m[1]) {
          entry.taskDoneMap.set(m[1].trim(), m[2].trim());
        }
      } else if (obj.type === "GENERIC" && obj.status === "DONE" && typeof obj.content === "string") {
        const cm = obj.content.match(/Task "([^"]+)" cancell?ed\./i);
        if (cm && cm[1] && !entry.taskDoneMap.has(cm[1].trim())) {
          entry.taskDoneMap.set(cm[1].trim(), obj.content.trim());
        }
      }
      rowPos++;
    } catch {}
  }
}

/**
 * Append-safe incremental reader for Desktop Gemini transcript.jsonl + transcript_full.jsonl.
 * Avoids re-parsing multi-megabyte logs on appends and limits transcript_full reads on windowed requests.
 */
export function readDesktopLogIncremental({
  convId,
  convDir,
  logPath,
  cacheMap,
  afterStep = -1,
  recentFullOnly = false,
  recentRowWindow = 180,
  readFullLines,
}) {
  const st = fs.statSync(logPath);
  if (!st.size) {
    return { rows: [], fullMap: new Map(), taskDoneMap: new Map(), fullLoadedAll: true };
  }

  const headLen = Math.min(512, st.size);
  const headBuf = Buffer.allocUnsafe(headLen);
  const fd = fs.openSync(logPath, "r");
  let entry = cacheMap?.get(convId) || null;
  let ephemeralRows = [];
  let ephemeralNeeded = [];
  let ephemeralTaskDone = [];

  try {
    fs.readSync(fd, headBuf, 0, headLen, 0);
    const headHex = headBuf.toString("hex");

    if (entry && st.size >= entry.consumedBytes && entry.headHex === headHex) {
      const unreadBytes = st.size - entry.consumedBytes;
      if (unreadBytes > 0) {
        const deltaBuf = Buffer.allocUnsafe(unreadBytes);
        const bytesRead = fs.readSync(fd, deltaBuf, 0, unreadBytes, entry.consumedBytes);
        const validBuf = deltaBuf.subarray(0, bytesRead);
        const lastNl = validBuf.lastIndexOf(10);
        const completeLen = lastNl >= 0 ? lastNl + 1 : 0;
        if (completeLen > 0) {
          parseJsonlChunkInto(validBuf.subarray(0, completeLen).toString("utf8"), entry, entry.rows.length);
          entry.consumedBytes += completeLen;
        }
        if (completeLen < validBuf.length) {
          const tailStr = validBuf.subarray(completeLen).toString("utf8").trim();
          if (tailStr) {
            const temp = { rows: ephemeralRows, neededFullList: ephemeralNeeded, taskDoneMap: new Map() };
            parseJsonlChunkInto(tailStr, temp, entry.rows.length);
            for (const [k, v] of temp.taskDoneMap.entries()) ephemeralTaskDone.push([k, v]);
          }
        }
      }
      if (cacheMap) lruPut(cacheMap, convId, entry, 16);
    } else {
      const fullBuf = Buffer.allocUnsafe(st.size);
      const totalRead = fs.readSync(fd, fullBuf, 0, st.size, 0);
      const validBuf = fullBuf.subarray(0, totalRead);
      const lastNl = validBuf.lastIndexOf(10);
      const completeLen = lastNl >= 0 ? lastNl + 1 : 0;
      entry = {
        headHex,
        consumedBytes: completeLen,
        rows: [],
        neededFullList: [],
        taskDoneMap: new Map(),
        fullMap: new Map(),
      };
      if (completeLen > 0) {
        parseJsonlChunkInto(validBuf.subarray(0, completeLen).toString("utf8"), entry, 0);
      }
      if (completeLen < validBuf.length) {
        const tailStr = validBuf.subarray(completeLen).toString("utf8").trim();
        if (tailStr) {
          const temp = { rows: ephemeralRows, neededFullList: ephemeralNeeded, taskDoneMap: new Map() };
          parseJsonlChunkInto(tailStr, temp, entry.rows.length);
          for (const [k, v] of temp.taskDoneMap.entries()) ephemeralTaskDone.push([k, v]);
        }
      }
      if (cacheMap) lruPut(cacheMap, convId, entry, 16);
    }
  } finally {
    fs.closeSync(fd);
  }

  const allRows = ephemeralRows.length ? entry.rows.concat(ephemeralRows) : entry.rows;
  const minRowPos = (recentFullOnly && afterStep === -1 && allRows.length > recentRowWindow)
    ? (allRows.length - recentRowWindow)
    : 0;

  const missingIndices = new Set();
  const collectMissing = (list) => {
    for (const item of list) {
      if (afterStep > -1 && item.stepIdx <= afterStep) continue;
      if (minRowPos > 0 && item.rowPos < minRowPos) continue;
      if (!entry.fullMap.has(item.stepIdx)) missingIndices.add(item.stepIdx);
    }
  };
  collectMissing(entry.neededFullList);
  collectMissing(ephemeralNeeded);

  let fullMap = entry.fullMap;
  if (missingIndices.size > 0 && typeof readFullLines === "function") {
    const resolved = readFullLines(convDir, missingIndices);
    for (const [k, v] of resolved.entries()) {
      if (entry.neededFullList.some((x) => x.stepIdx === k && !ephemeralNeeded.some((e) => e.stepIdx === k))) {
        entry.fullMap.set(k, v);
      } else {
        if (fullMap === entry.fullMap) fullMap = new Map(entry.fullMap);
        fullMap.set(k, v);
      }
    }
  }

  let taskDoneMap = entry.taskDoneMap;
  if (ephemeralTaskDone.length) {
    taskDoneMap = new Map(entry.taskDoneMap);
    for (const [k, v] of ephemeralTaskDone) taskDoneMap.set(k, v);
  }

  return {
    rows: allRows,
    fullMap,
    taskDoneMap,
    fullLoadedAll: minRowPos === 0 && afterStep === -1,
  };
}

/**
 * Formats an Antigravity LanguageServerService HandleCascadeUserInteractionRequest payload
 * for an active `ask_question` waiting step.
 */
export function buildCascadeAskQuestionPayload({
  cascadeId = "",
  step = null,
  trajectoryId = "",
  stepIndex = null,
  answers = null,
  cancelled = false,
} = {}) {
  const stepMeta = step?.metadata?.sourceTrajectoryStepInfo || {};
  const resolvedTrajId = String(trajectoryId || stepMeta.trajectoryId || "").trim();
  const rawIdx = stepIndex ?? stepMeta.stepIndex;
  const resolvedStepIdx = Number.isFinite(Number(rawIdx)) ? Number(rawIdx) : 0;

  const askSpec = step?.requestedInteraction?.askQuestion || step?.askQuestion || {};
  const specQuestions = Array.isArray(askSpec.questions) ? askSpec.questions : [];
  const answerObj = answers && typeof answers === "object" && !Array.isArray(answers) ? answers : {};
  const answerEntries = Object.entries(answerObj);

  const responses = cancelled
    ? []
    : specQuestions.map((q, qIdx) => {
        const qText = String(q?.question || "");
        const opts = Array.isArray(q?.options)
          ? q.options.map((o, oIdx) => ({
              id: String(o?.id ?? oIdx + 1),
              text: String(o?.text ?? o?.label ?? ""),
            }))
          : [];
        const isMulti = Boolean(q?.isMultiSelect ?? q?.multiSelect);

        let rawVal = undefined;
        if (Object.prototype.hasOwnProperty.call(answerObj, qText)) {
          rawVal = answerObj[qText];
        } else if (Object.prototype.hasOwnProperty.call(answerObj, String(qIdx))) {
          rawVal = answerObj[String(qIdx)];
        } else if (specQuestions.length === 1 && answerEntries.length === 1) {
          rawVal = answerEntries[0][1];
        } else {
          const normQ = qText.trim().toLowerCase();
          const fuzzy = answerEntries.find(([k]) => String(k || "").trim().toLowerCase() === normQ);
          if (fuzzy) rawVal = fuzzy[1];
        }

        const valList = Array.isArray(rawVal)
          ? rawVal.map((x) => String(x ?? "").trim()).filter(Boolean)
          : (typeof rawVal === "string" && rawVal.trim() ? [rawVal.trim()] : []);

        const selectedOptionIds = [];
        const writeInParts = [];
        const stripRec = (s) => String(s || "").replace(/^\(Recommended\)\s*/i, "").trim();

        for (const item of valList) {
          const normItem = stripRec(item).toLowerCase();
          const matchedOpt = opts.find((o) =>
            o.id === item
            || o.text === item
            || stripRec(o.text).toLowerCase() === normItem
          );
          if (matchedOpt) {
            if (!selectedOptionIds.includes(matchedOpt.id)) {
              selectedOptionIds.push(matchedOpt.id);
            }
          } else {
            writeInParts.push(item);
          }
        }

        const skipped = selectedOptionIds.length === 0 && writeInParts.length === 0;
        return {
          question: qText,
          options: opts,
          isMultiSelect: isMulti,
          selectedOptionIds,
          writeInResponse: writeInParts.join(", "),
          skipped,
        };
      });

  return {
    cascadeId: String(cascadeId || ""),
    interaction: {
      trajectoryId: resolvedTrajId,
      stepIndex: resolvedStepIdx,
      askQuestion: {
        cancelled: Boolean(cancelled),
        responses,
      },
    },
  };
}

