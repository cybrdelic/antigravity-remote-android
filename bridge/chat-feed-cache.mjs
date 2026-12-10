// Request-driven cache. One in-flight read per source and bounded memory; no timer polling.
export function createChatFeedCache({ freshMs = 4500, staleMs = 120000, retryMs = 8000,
  budgetMs = 1000, staleWaitMs = null, limit = 16, now = () => performance.now(), onRefresh = null } = {}) {
  const slots = new Map();
  async function read(key, load) {
    let slot = slots.get(key);
    const t = now();
    if (!slot) {
      if (slots.size >= limit) {
        const evict = [...slots].find(([, item]) => !item.pending);
        if (!evict) return { available: false, delayed: true };
        slots.delete(evict[0]);
      }
      slot = { saved: null, savedAt: -Infinity, retryAt: -Infinity, dirty: false, pending: null };
      slots.set(key, slot);
    }
    const cached = (delayed = true) => now() - slot.savedAt < staleMs
      ? { available: true, delayed, data: slot.saved }
      : { available: false, delayed };
    if (!slot.dirty && t - slot.savedAt < freshMs) return { available: true, delayed: false, data: slot.saved };
    if (!slot.pending && (slot.dirty || t >= slot.retryAt)) {
      slot.dirty = false;
      const hadSaved = slot.saved !== null && (t - slot.savedAt < staleMs);
      slot.pending = Promise.resolve().then(load).then(data => {
        slot.saved = data;
        slot.savedAt = now();
        slot.dirty = false;
        if (hadSaved && typeof onRefresh === "function") {
          try { onRefresh(key, data); } catch {}
        }
        return { available: true, delayed: false, data };
      }, () => {
        slot.retryAt = now() + retryMs;
        return cached(false);
      }).finally(() => { slot.pending = null; });
    }
    if (!slot.pending) return cached(false);
    const hasSaved = slot.saved !== null && (t - slot.savedAt < staleMs);
    const waitMs = hasSaved ? Math.min(budgetMs, staleWaitMs ?? 350) : budgetMs;
    if (hasSaved && waitMs <= 0) {
      return cached(true);
    }
    let timer;
    try {
      return await Promise.race([
        slot.pending,
        new Promise(resolve => { timer = setTimeout(() => resolve(cached(true)), waitMs); }),
      ]);
    } finally {
      clearTimeout(timer);
    }
  }
  read.peek = (key) => {
    const slot = slots.get(key);
    if (!slot || slot.saved === null) return { available: false };
    const stale = now() - slot.savedAt >= staleMs;
    return stale ? { available: false } : { available: true, delayed: Boolean(slot.dirty), data: slot.saved };
  };
  read.invalidate = (prefix = "") => {
    for (const [k, slot] of slots) {
      if (!prefix || k.startsWith(prefix)) {
        slot.dirty = true;
        slot.retryAt = -Infinity;
      }
    }
  };
  return read;
}
