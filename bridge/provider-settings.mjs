import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { warnOnError } from "./shared-utils.mjs";

const DEFAULT_SETTINGS_FILE = path.join(os.homedir(), ".cybr-remote", "provider-settings.json");

const APPROVAL_ALIASES = new Map([
  ["ask", "ask"],
  ["default", "ask"],
  ["on-request", "ask"],
  ["auto", "auto"],
  ["full_auto", "auto"],
  ["full-auto", "auto"],
  ["acceptedits", "auto"],
  ["accept-edits", "auto"],
  ["accept_edits", "auto"],
  ["plan", "plan"],
  ["read_only", "plan"],
  ["read-only", "plan"],
  ["yolo", "yolo"],
  ["danger", "yolo"],
  ["danger-full-access", "yolo"],
  ["bypass", "yolo"],
  ["bypasspermissions", "yolo"],
  ["full_bypass", "yolo"],
]);

const DEFAULT_SETTINGS = {
  gemini: {
    engine: "desktop",
    model: "gemini-4-neon-high",
    effort: "high",
    approvalMode: "ask",
  },
  codex: {
    model: "gpt-5.4",
    effort: "high",
    approvalMode: "ask",
  },
  claude: {
    model: "claude-opus-4-6",
    effort: "high",
    approvalMode: "ask",
  },
};

export function normalizeProviderKey(raw) {
  const p = String(raw || "").trim().toLowerCase();
  if (p === "codex" || p.startsWith("provider:native:codex:") || p.startsWith("provider:codex:")) return "codex";
  if (p === "claude" || p === "claude-code" || p.startsWith("provider:native:claude:") || p.startsWith("provider:claude:")) {
    return "claude";
  }
  return "gemini";
}

export function normalizeApprovalMode(raw, fallback = "") {
  const key = String(raw || "").trim().toLowerCase();
  if (!key) return fallback;
  return APPROVAL_ALIASES.get(key) || fallback;
}

function deriveRuntimeSummary(provider, settings) {
  const mode = normalizeApprovalMode(settings.approvalMode, "ask");
  if (provider === "codex") {
    const map = {
      yolo: { approvalPolicy: "never", sandbox: "danger-full-access" },
      auto: { approvalPolicy: "never", sandbox: "workspace-write" },
      plan: { approvalPolicy: "on-request", sandbox: "read-only" },
      ask: { approvalPolicy: "on-request", sandbox: "workspace-write" },
    };
    return map[mode] || map.ask;
  }
  if (provider === "claude") {
    const map = {
      yolo: { permissionMode: "bypassPermissions", allowDangerouslySkipPermissions: true },
      auto: { permissionMode: "acceptEdits", allowDangerouslySkipPermissions: false },
      plan: { permissionMode: "plan", allowDangerouslySkipPermissions: false },
      ask: { permissionMode: "default", allowDangerouslySkipPermissions: false },
    };
    return map[mode] || map.ask;
  }
  const acpMap = { yolo: "auto", auto: "auto", plan: "plan", ask: "default" };
  return {
    engine: settings.engine === "acp" ? "acp" : "desktop",
    acpMode: acpMap[mode] || "default",
    supportsYoloOnAcp: true,
    desktopNote: "YOLO, Auto, Plan, and remote approvals execute natively in Interactive ACP; Desktop Sync follows your PC IDE settings.",
  };
}

/** Persisted per-provider default configuration store (model, effort, approvalMode/YOLO, Gemini engine). */
export class ProviderSettingsStore {
  #filePath;
  #data = null;

  constructor(filePath = DEFAULT_SETTINGS_FILE) {
    this.#filePath = filePath;
  }

  #defaultCopy() {
    return {
      gemini: { ...DEFAULT_SETTINGS.gemini },
      codex: { ...DEFAULT_SETTINGS.codex },
      claude: { ...DEFAULT_SETTINGS.claude },
    };
  }

  #mergeRow(prov, raw = {}, base = DEFAULT_SETTINGS[prov]) {
    const out = { ...base };
    if (prov === "gemini" && typeof raw.engine === "string") {
      out.engine = raw.engine.trim().toLowerCase() === "acp" ? "acp" : "desktop";
    }
    if (typeof raw.model === "string" && raw.model.trim()) {
      out.model = raw.model.trim().slice(0, 120);
    }
    if (typeof raw.effort === "string") {
      const eff = raw.effort.trim().toLowerCase();
      if (["", "low", "medium", "high", "xhigh", "max"].includes(eff)) {
        out.effort = eff;
      }
    }
    const normMode = normalizeApprovalMode(raw.approvalMode);
    if (normMode) {
      out.approvalMode = normMode;
    } else if (typeof raw.yolo === "boolean") {
      out.approvalMode = raw.yolo ? "yolo" : "ask";
    }
    return out;
  }

  #ensureLoaded() {
    if (this.#data) return this.#data;
    const base = this.#defaultCopy();
    try {
      if (fs.existsSync(this.#filePath)) {
        const parsed = JSON.parse(fs.readFileSync(this.#filePath, "utf8"));
        const rows = parsed?.providers && typeof parsed.providers === "object" ? parsed.providers : parsed;
        if (rows && typeof rows === "object") {
          for (const p of ["gemini", "codex", "claude"]) {
            if (rows[p] && typeof rows[p] === "object") {
              base[p] = this.#mergeRow(p, rows[p], base[p]);
            }
          }
        }
      }
    } catch (e) {
      warnOnError("provider-settings:load", e);
    }
    this.#data = base;
    return this.#data;
  }

  #save() {
    if (!this.#filePath) return;
    try {
      fs.mkdirSync(path.dirname(this.#filePath), { recursive: true });
      const tmp = `${this.#filePath}.${process.pid}.${Date.now()}.tmp`;
      fs.writeFileSync(tmp, JSON.stringify({ version: 1, providers: this.#ensureLoaded() }, null, 2), "utf8");
      fs.renameSync(tmp, this.#filePath);
    } catch (e) {
      warnOnError("provider-settings:save", e);
    }
  }

  getProvider(providerOrConvId) {
    const key = normalizeProviderKey(providerOrConvId);
    const data = this.#ensureLoaded();
    return { ...data[key] };
  }

  resolveApprovalMode(providerOrConvId, explicitMode = "") {
    const norm = normalizeApprovalMode(explicitMode);
    if (norm) return norm;
    return this.getProvider(providerOrConvId).approvalMode || "ask";
  }

  resolveEffort(providerOrConvId, explicitEffort = "") {
    const clean = String(explicitEffort || "").trim();
    if (clean) return clean;
    return this.getProvider(providerOrConvId).effort || "";
  }

  update(payload = {}) {
    const data = this.#ensureLoaded();
    if (typeof payload.yoloAll === "boolean") {
      const nextMode = payload.yoloAll ? "yolo" : "ask";
      for (const p of ["gemini", "codex", "claude"]) {
        data[p].approvalMode = nextMode;
      }
    }
    if (payload.provider && (payload.settings || payload.patch || typeof payload.approvalMode === "string" || typeof payload.yolo === "boolean")) {
      const key = normalizeProviderKey(payload.provider);
      const src = payload.settings || payload.patch || payload;
      data[key] = this.#mergeRow(key, src, data[key]);
    }
    if (payload.providers && typeof payload.providers === "object") {
      for (const [rawKey, row] of Object.entries(payload.providers)) {
        if (!row || typeof row !== "object") continue;
        const key = normalizeProviderKey(rawKey);
        data[key] = this.#mergeRow(key, row, data[key]);
      }
    }
    this.#save();
    return this.getSnapshot();
  }

  getSnapshot(runtimeInfo = {}) {
    const data = this.#ensureLoaded();
    const providers = {};
    for (const p of ["gemini", "codex", "claude"]) {
      const row = { ...data[p] };
      const extra = deriveRuntimeSummary(p, row);
      providers[p] = {
        id: p,
        ...row,
        yoloEnabled: row.approvalMode === "yolo",
        configured: runtimeInfo[p]?.configured ?? true,
        ...(runtimeInfo[p] || {}),
        ...extra,
      };
    }
    return { version: 1, providers };
  }
}
