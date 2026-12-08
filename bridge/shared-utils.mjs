import { createHash } from "node:crypto";

/** 32-char lowercase SHA-256 hex digest for stable conversation/session IDs. */
export function sha32(value) {
  return createHash("sha256").update(String(value || "")).digest("hex").slice(0, 32);
}

/** Clips text cleanly with a single-character ellipsis (or custom suffix). */
export function clip(text, maxLen = 180, suffix = "…") {
  const s = typeof text === "string" ? text : String(text ?? "");
  if (s.length <= maxLen) return s;
  if (suffix === "\n…(truncated)") return `${s.slice(0, maxLen)}${suffix}`;
  return suffix === "…" && maxLen > 1
    ? `${s.slice(0, maxLen)}${suffix}`
    : `${s.slice(0, Math.max(0, maxLen))}`;
}

/** Compacts text or JSON values into a bounded display snippet. */
export function stringifyCompact(value, maxLen = 1400, suffix = "…") {
  if (value === undefined || value === null) return "";
  if (typeof value === "string") return clip(value, maxLen, suffix);
  try {
    return clip(JSON.stringify(value, null, 2), maxLen, suffix);
  } catch {
    return clip(String(value), maxLen, suffix);
  }
}

export function toIsoFromSeconds(sec) {
  if (typeof sec !== "number" || !Number.isFinite(sec) || sec <= 0) return "";
  return new Date(sec * 1000).toISOString();
}

export function toIsoFromMs(ms) {
  if (typeof ms !== "number" || !Number.isFinite(ms) || ms <= 0) return "";
  return new Date(ms).toISOString();
}

export function countLines(text) {
  if (!text) return 0;
  return String(text).replace(/\r\n/g, "\n").split("\n").length;
}

/** Shared bounded edit-diff formatter across Gemini Desktop and Claude rich history. */
export function buildEditDiffSnippet(
  oldStr,
  newStr,
  { maxOldLines = 28, maxNewLines = 28, spaced = true, ellipsisStyle = "ellipsis" } = {},
) {
  const norm = (s) => (typeof s === "string" ? s.replace(/\r\n/g, "\n").split("\n") : []);
  const oldLines = norm(oldStr);
  const newLines = norm(newStr);
  const prefixDel = spaced ? "- " : "-";
  const prefixAdd = spaced ? "+ " : "+";
  const more = (n, kind) =>
    ellipsisStyle === "dots"
      ? `... (${n} more ${kind} lines)`
      : `${kind === "removed" ? "- " : "+ "}…(${n} more ${kind} lines)`;

  const out = [];
  for (const l of oldLines.slice(0, maxOldLines)) out.push(prefixDel + l);
  if (oldLines.length > maxOldLines) out.push(more(oldLines.length - maxOldLines, "removed"));
  for (const l of newLines.slice(0, maxNewLines)) out.push(prefixAdd + l);
  if (newLines.length > maxNewLines) out.push(more(newLines.length - maxNewLines, "added"));
  return { oldLines, newLines, snippet: out.join("\n") };
}

export function buildWriteDiffSnippet(content, maxLines = 36) {
  const lines = content ? String(content).replace(/\r\n/g, "\n").split("\n") : [];
  const out = lines.slice(0, maxLines).map((l) => "+ " + l);
  if (lines.length > maxLines) out.push(`+ …(${lines.length - maxLines} more lines)`);
  return out.join("\n");
}

/** Normalizes titles while stripping XML system-context envelopes and control chars. */
export function cleanTitle(raw, fallback = "", { maxLen = 0, stripXml = false } = {}) {
  let s = typeof raw === "string" ? raw : String(raw || "");
  if (stripXml) {
    s = s
      .replace(/<environment_context>[\s\S]*?<\/environment_context>/gi, " ")
      .replace(/<user_instructions>[\s\S]*?<\/user_instructions>/gi, " ");
  }
  s = s.replace(/[\x00-\x1f\x7f]+/g, " ").replace(/\s+/g, " ").trim();
  if (!s) return fallback;
  return maxLen > 0 && s.length > maxLen ? `${s.slice(0, maxLen)}…` : s;
}

/** Logs concise scoped diagnostics outside test runner unless BRIDGE_DEBUG=1. */
export function warnOnError(scope, err) {
  if (process.env.NODE_TEST_CONTEXT && process.env.BRIDGE_DEBUG !== "1") return;
  const msg = err && err.message ? err.message : String(err || "unknown error");
  console.warn(`[bridge:${scope}] ${msg}`);
}

/** Builds a normalized turn_completed SSE event payload across providers. */
export function buildTurnOutcomeEvent({
  convId = "",
  status = "completed",
  title = "",
  filesCount = 0,
  addedLines = 0,
  removedLines = 0,
  summary = "",
} = {}) {
  return {
    type: "turn_completed",
    convId: String(convId || ""),
    status: String(status || "completed"),
    title: String(title || "").slice(0, 72),
    filesCount: Number(filesCount || 0),
    addedLines: Number(addedLines || 0),
    removedLines: Number(removedLines || 0),
    summary: String(summary || "").slice(0, 220),
  };
}

/** Infers nominal model context window size consistently across all providers. */
export function inferContextLimit(model, defaultLimit = 524288) {
  const m = String(model || "").toLowerCase();
  if (m.includes("[1m]") || m.includes("1m") || m.includes("argon") || m.includes("3.8") || m.includes("3.7") || m.includes("3.6") || m.includes("3.1")) {
    return 1048576;
  }
  if (m.includes("5.3") || m.includes("5.4")) return 272000;
  if (m.includes("5.2") || m.includes("5.1") || m.includes("codex") || m.includes("gpt-5")) return 258400;
  if (m.includes("o3") || m.includes("o4") || m.includes("claude") || m.includes("opus") || m.includes("sonnet") || m.includes("haiku") || m.includes("fable")) {
    return 200000;
  }
  return defaultLimit;
}

/** Formats multi-question UI answers into a clean follow-up reply string. */
export function formatQuestionReplyText(answers, formattedAnswer = "") {
  const explicit = String(formattedAnswer || "").trim();
  if (explicit) return explicit;
  if (!answers || typeof answers !== "object") return "";
  const entries = Object.entries(answers);
  const lines = [];
  for (const [k, v] of entries) {
    const val = Array.isArray(v)
      ? v.map((x) => String(x ?? "").trim()).filter(Boolean).join(", ")
      : String(v ?? "").trim();
    if (!val) continue;
    lines.push(entries.length > 1 ? `${k}: ${val}` : val);
  }
  return lines.join("\n").trim();
}
