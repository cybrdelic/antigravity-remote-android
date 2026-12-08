// Request-driven cache. One in-flight read per source and bounded memory; no timer polling.
export function createChatFeedCache({ freshMs = 4500, staleMs = 120000, retryMs = 8000,
  budgetMs = 1000, limit = 16, now = () => performance.now() } = {}) {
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
      slot = { saved: null, savedAt: -Infinity, retryAt: -Infinity, pending: null };
      slots.set(key, slot);
    }
    const cached = (delayed = true) => now() - slot.savedAt < staleMs
      ? { available: true, delayed, data: slot.saved }
      : { available: false, delayed };
    if (t - slot.savedAt < freshMs) return { available: true, delayed: false, data: slot.saved };
    if (!slot.pending && t >= slot.retryAt) {
      slot.pending = Promise.resolve().then(load).then(data => {
        slot.saved = data;
        slot.savedAt = now();
        return { available: true, delayed: false, data };
      }, () => {
        slot.retryAt = now() + retryMs;
        return cached(false);
      }).finally(() => { slot.pending = null; });
    }
    if (!slot.pending || t - slot.savedAt < staleMs) return cached(!slot.pending ? false : true);
    let timer;
    try {
      return await Promise.race([
        slot.pending,
        new Promise(resolve => { timer = setTimeout(() => resolve(cached()), budgetMs); }),
      ]);
    } finally {
      clearTimeout(timer);
    }
  }
  read.invalidate = (prefix = "") => {
    for (const [k, slot] of slots) {
      if (!prefix || k.startsWith(prefix)) {
        slot.savedAt = -Infinity;
        slot.retryAt = -Infinity;
      }
    }
  };
  return read;
}
