import fs from "node:fs";
import path from "node:path";
import os from "node:os";

const DEFAULT_DIR = path.join(os.homedir(), ".cybr-remote");

export class ProviderAnnotations {
  #filePath;
  #data = null;

  constructor(filePath = path.join(DEFAULT_DIR, "annotations.json")) {
    this.#filePath = filePath;
  }

  #ensureLoaded() {
    if (this.#data) return this.#data;
    try {
      if (fs.existsSync(this.#filePath)) {
        const parsed = JSON.parse(fs.readFileSync(this.#filePath, "utf8"));
        if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
          this.#data = parsed;
          return this.#data;
        }
      }
    } catch {}
    this.#data = {};
    return this.#data;
  }

  #save() {
    try {
      fs.mkdirSync(path.dirname(this.#filePath), { recursive: true });
      fs.writeFileSync(this.#filePath, JSON.stringify(this.#data || {}, null, 2), "utf8");
    } catch {}
  }

  get(id) {
    const store = this.#ensureLoaded();
    const row = store[id];
    return row && typeof row === "object" ? { ...row } : {};
  }

  update(id, patch = {}) {
    if (!id) return {};
    const store = this.#ensureLoaded();
    const prev = this.get(id);
    const next = { ...prev };
    if (typeof patch.title === "string") {
      const t = patch.title.trim();
      if (t) next.title = t.slice(0, 140);
      else delete next.title;
    }
    if (typeof patch.pinned === "boolean") next.pinned = patch.pinned;
    if (typeof patch.starred === "boolean") next.starred = patch.starred;
    if (typeof patch.archived === "boolean") next.archived = patch.archived;
    if (typeof patch.model === "string" && patch.model.trim()) next.model = patch.model.trim();
    if (typeof patch.effort === "string" && patch.effort.trim()) next.effort = patch.effort.trim();
    if (typeof patch.approvalMode === "string" && patch.approvalMode.trim()) next.approvalMode = patch.approvalMode.trim();
    next.updatedAt = new Date().toISOString();
    store[id] = next;
    this.#save();
    return { ...next };
  }

  remove(id) {
    const store = this.#ensureLoaded();
    if (Object.hasOwn(store, id)) {
      delete store[id];
      this.#save();
    }
  }
}
