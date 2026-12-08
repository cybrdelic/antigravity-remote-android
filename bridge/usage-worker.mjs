import fs from "node:fs";
import zlib from "node:zlib";
import { parentPort } from "node:worker_threads";
import { aggregateAllProvidersUsage } from "./usage-aggregator.mjs";

const usageCache = new Map();
let cacheLoaded = false;

function loadDiskCache(cacheFile) {
  if (cacheLoaded || !cacheFile) return;
  cacheLoaded = true;
  try {
    if (!fs.existsSync(cacheFile)) return;
    const rows = JSON.parse(fs.readFileSync(cacheFile, "utf8"));
    if (Array.isArray(rows)) {
      for (const item of rows) {
        if (Array.isArray(item) && typeof item[0] === "string" && item[1] && typeof item[1] === "object") {
          usageCache.set(item[0], item[1]);
        }
      }
    }
  } catch {}
}

function saveDiskCache(cacheFile) {
  if (!cacheFile) return;
  try {
    const tmp = `${cacheFile}.tmp`;
    const entries = Array.from(usageCache.entries()).slice(-2000);
    fs.writeFileSync(tmp, JSON.stringify(entries), "utf8");
    fs.renameSync(tmp, cacheFile);
  } catch {}
}

if (parentPort) {
  parentPort.on("message", (msg) => {
    try {
      const { reqId, sig, cacheFile, ...opts } = msg || {};
      loadDiskCache(cacheFile);
      const data = aggregateAllProvidersUsage({ ...opts, usageCache });
      const rawBuf = Buffer.from(JSON.stringify(data), "utf8");
      const gzBuf = rawBuf.length >= 1024 ? zlib.gzipSync(rawBuf, { level: 1 }) : null;
      saveDiskCache(cacheFile);
      parentPort.postMessage({ reqId, sig, data, rawBuf, gzBuf });
    } catch (err) {
      parentPort.postMessage({ reqId, error: err?.message || String(err) });
    }
  });
}
