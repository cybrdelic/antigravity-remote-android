import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { pathToFileURL } from "node:url";

async function startTempBridge(t) {
  const tmp = await fs.mkdtemp(path.join(os.tmpdir(), "cybr-upload-files-"));
  const bridgeDir = path.resolve(path.dirname(new URL(import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, "$1")), "..");
  const files = (await fs.readdir(bridgeDir)).filter((x) => x.endsWith(".mjs") && !x.endsWith(".test.mjs"));
  for (const f of files) {
    await fs.copyFile(path.join(bridgeDir, f), path.join(tmp, f));
  }
  const wsDir = path.join(tmp, ".gemini", "antigravity", "scratch", "demo-workspace");
  await fs.mkdir(path.join(wsDir, "src"), { recursive: true });
  await fs.writeFile(path.join(wsDir, "README.md"), "# Demo\n", "utf8");
  await fs.writeFile(path.join(wsDir, "src", "index.js"), "console.log('hi');\n", "utf8");

  await fs.writeFile(
    path.join(tmp, "bridge-config.json"),
    JSON.stringify({ token: "fixture", port: 0, providerHistory: { transcripts: [] } }),
    "utf8"
  );

  const bootstrap = `
    import http from "node:http";
    const listen = http.Server.prototype.listen;
    http.Server.prototype.listen = function(port, host, callback) {
      this.once("listening", () => console.log("HTTP_TEST_PORT=" + this.address().port));
      return listen.call(this, port, "127.0.0.1", callback);
    };
    await import(${JSON.stringify(pathToFileURL(path.join(tmp, "server.mjs")).href)});
  `;

  const proc = spawn(process.execPath, ["--input-type=module", "--eval", bootstrap], {
    cwd: tmp,
    env: {
      ...process.env,
      HOME: tmp,
      USERPROFILE: tmp,
      ANTIGRAVITY_LS_ADDRESS: "",
      ANTIGRAVITY_CSRF_TOKEN: "",
    },
    stdio: ["ignore", "pipe", "pipe"],
  });

  t.after(async () => {
    if (proc.exitCode === null && proc.signalCode === null) {
      const exited = once(proc, "exit");
      proc.kill();
      await exited;
    }
    await fs.rm(tmp, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
  });

  let out = "";
  const port = await Promise.race([
    (async () => {
      for await (const chunk of proc.stdout) {
        out += chunk;
        const m = /HTTP_TEST_PORT=(\d+)/.exec(out);
        if (m) return Number(m[1]);
      }
      throw new Error("Bridge exited before listen");
    })(),
    once(proc, "exit").then(() => {
      throw new Error("Bridge exited cleanly early");
    }),
  ]);

  return { base: `http://127.0.0.1:${port}`, tmp, wsDir, headers: { Authorization: "Bearer fixture" } };
}

test("streaming binary uploads, base64 compat, files upload-first listing, subdir nav, and safe delete", async (t) => {
  const { base, wsDir, headers } = await startTempBridge(t);

  // 1. Streaming binary PNG upload to global _mobile_uploads
  const pngBytes = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10, 1, 2, 3, 4]);
  const streamResp = await fetch(`${base}/api/uploads?filename=${encodeURIComponent("screenshot test.png")}&mimeType=image%2Fpng`, {
    method: "POST",
    headers: { ...headers, "Content-Type": "application/octet-stream" },
    body: pngBytes,
  });
  assert.equal(streamResp.status, 200);
  const streamMeta = await streamResp.json();
  assert.equal(streamMeta.name, "screenshot_test.png");
  assert.equal(streamMeta.sizeBytes, pngBytes.length);
  assert.equal(streamMeta.isImage, true);
  assert.ok(streamMeta.thumbUrlPath.includes("thumb=1"));
  const written = await fs.readFile(streamMeta.path);
  assert.deepEqual(written, pngBytes);

  // 2. Empty streaming upload fails with 400
  const emptyResp = await fetch(`${base}/api/uploads?filename=empty.txt`, {
    method: "POST",
    headers: { ...headers, "Content-Type": "application/octet-stream" },
    body: Buffer.alloc(0),
  });
  assert.equal(emptyResp.status, 400);

  // 3. Base64 JSON upload compatibility for session uploads
  const convId = "conv-upload-123";
  const txtPayload = "hello bridge file";
  const b64Resp = await fetch(`${base}/api/conversations/${encodeURIComponent(convId)}/upload`, {
    method: "POST",
    headers: { ...headers, "Content-Type": "application/json" },
    body: JSON.stringify({
      filename: "notes.txt",
      mimeType: "text/plain",
      base64Data: Buffer.from(txtPayload, "utf8").toString("base64"),
    }),
  });
  assert.equal(b64Resp.status, 200);
  const b64Meta = await b64Resp.json();
  assert.equal(b64Meta.name, "notes.txt");
  assert.equal(b64Meta.sizeBytes, txtPayload.length);
  assert.equal(await fs.readFile(b64Meta.path, "utf8"), txtPayload);

  // 4. Listing files returns session uploads + mobile uploads + workspace files & subdirectories
  const filesResp = await fetch(`${base}/api/conversations/${encodeURIComponent(convId)}/files?cwd=${encodeURIComponent(wsDir)}`, {
    headers,
  });
  assert.equal(filesResp.status, 200);
  const listing = await filesResp.json();
  assert.ok(listing.files.length >= 4);
  assert.equal(listing.files[0].isUpload, true);
  assert.ok(listing.directories.some((d) => d.relPath === "src"));

  // 5. Subdirectory browsing on /api/files finds src/index.js cleanly
  const dirResp = await fetch(`${base}/api/files?cwd=${encodeURIComponent(wsDir)}&dir=src&scope=workspace`, { headers });
  assert.equal(dirResp.status, 200);
  const dirListing = await dirResp.json();
  assert.ok(dirListing.files.some((f) => f.name === "index.js"));
  assert.ok(!dirListing.files.some((f) => f.isUpload));

  // 5b. Relative workspace file serving resolves relative paths against cwd cleanly
  const relGetResp = await fetch(
    `${base}/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent("src/index.js")}&cwd=${encodeURIComponent(wsDir)}&raw=1`,
    { headers }
  );
  assert.equal(relGetResp.status, 200);
  assert.match(await relGetResp.text(), /console\.log\(/);

  // 6. Deleting an uploaded file works, while deleting a workspace source file is forbidden (403)
  const delUpload = await fetch(
    `${base}/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(b64Meta.path)}`,
    { method: "DELETE", headers }
  );
  assert.equal(delUpload.status, 200);
  await assert.rejects(fs.access(b64Meta.path));

  const delWs = await fetch(
    `${base}/api/conversations/${encodeURIComponent(convId)}/file?path=${encodeURIComponent(path.join(wsDir, "README.md"))}&cwd=${encodeURIComponent(wsDir)}`,
    { method: "DELETE", headers }
  );
  assert.equal(delWs.status, 403);

  // 7. SSE stream responds 200 with initial connected event
  const ac = new AbortController();
  const sseResp = await fetch(`${base}/api/events`, { headers, signal: ac.signal });
  assert.equal(sseResp.status, 200);
  const reader = sseResp.body.getReader();
  const { value } = await reader.read();
  const firstChunk = Buffer.from(value).toString("utf8");
  assert.match(firstChunk, /event: connected/);
  ac.abort();
});
