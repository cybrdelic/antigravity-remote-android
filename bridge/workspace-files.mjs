import { execFile } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { promisify } from "node:util";
import {
  AUDIO_EXTS,
  BLOCKED_BASENAMES,
  IMAGE_EXTS,
  MIME_BY_EXT,
  PREVIEWABLE_DOC_EXTS,
  TEXT_EXTS,
  VIDEO_EXTS,
  fileUriToLocalPath,
  inferWorkspaceRoots,
} from "./desktop-transcript.mjs";
import { inspectGitRepos } from "./git-workspace.mjs";

const execFileAsync = promisify(execFile);
export const MAX_UPLOAD_BYTES = 48 * 1024 * 1024;
export const MAX_JSON_BODY_BYTES = 72 * 1024 * 1024;
const CODEX_IMAGE_EXTS = new Set([".png", ".jpg", ".jpeg", ".webp", ".gif"]);
const CLAUDE_IMAGE_EXTS = new Set([".png", ".jpg", ".jpeg", ".webp"]);
const THUMB_CACHE_DIR = path.join(os.tmpdir(), "antigravity-video-thumbs");
const thumbInFlight = new Map();

export function safeConvDirName(convId) {
  return String(convId || "_mobile_uploads").replace(/[^a-zA-Z0-9._-]/g, "_");
}

export function isStaticSnapshotProviderId(id) {
  return id.startsWith("provider:") && !id.startsWith("provider:native:");
}

export function isNativeCodexId(id) {
  return id.startsWith("provider:native:codex:");
}

export function isNativeClaudeId(id) {
  return id.startsWith("provider:native:claude:");
}

export function getProviderKind(id) {
  if (isNativeCodexId(id)) return "codex";
  if (isNativeClaudeId(id)) return "claude";
  if (String(id || "").startsWith("acp:")) return "acp";
  return "gemini";
}

function makeConversationFileUrls(convId, resolvedPath, { raw = true, thumb = false } = {}) {
  const scopeConv = encodeURIComponent(convId || "_mobile_uploads");
  const encPath = encodeURIComponent(resolvedPath);
  const urlPath = raw ? `/api/conversations/${scopeConv}/file?path=${encPath}&raw=1` : "";
  const thumbUrlPath = thumb ? `/api/conversations/${scopeConv}/file?path=${encPath}&thumb=1` : "";
  return { urlPath, thumbUrlPath };
}

async function getOrCreateVideoThumb(resolvedPath, st) {
  const key = crypto.createHash("sha1")
    .update(`${resolvedPath}|${Math.round(st.mtimeMs)}|${st.size}`)
    .digest("hex")
    .slice(0, 24);
  const target = path.join(THUMB_CACHE_DIR, `${key}.jpg`);
  try {
    if (fs.existsSync(target) && fs.statSync(target).size > 0) return target;
  } catch {}
  if (thumbInFlight.has(key)) return thumbInFlight.get(key);
  const job = (async () => {
    try {
      fs.mkdirSync(THUMB_CACHE_DIR, { recursive: true });
      const runFfmpeg = (seekSec) => execFileAsync(
        "ffmpeg",
        ["-y", "-ss", seekSec, "-i", resolvedPath, "-frames:v", "1", "-vf", "scale='min(640,iw)':-2", "-q:v", "5", target],
        { timeout: 9000, windowsHide: true },
      );
      try { await runFfmpeg("00:00:00.5"); } catch {}
      if (!fs.existsSync(target) || fs.statSync(target).size === 0) {
        try { await runFfmpeg("00:00:00.0"); } catch {}
      }
      if (fs.existsSync(target) && fs.statSync(target).size > 0) return target;
    } catch {}
    return "";
  })().finally(() => thumbInFlight.delete(key));
  thumbInFlight.set(key, job);
  return job;
}

export function splitAttachmentInputs(attachments) {
  const allPaths = [], codexImages = [], codexPromptFiles = [], claudeImages = [], claudePromptFiles = [];
  if (!Array.isArray(attachments)) {
    return { allPaths, codexImages, codexPromptFiles, claudeImages, claudePromptFiles };
  }
  for (const a of attachments) {
    const rawPath = typeof a === "string" ? a : a?.path;
    if (typeof rawPath !== "string" || !rawPath || !fs.existsSync(rawPath)) continue;
    allPaths.push(rawPath);
    const ext = path.extname(rawPath).toLowerCase();
    const item = typeof a === "string" ? { name: path.basename(rawPath), path: rawPath } : a;
    if (CODEX_IMAGE_EXTS.has(ext)) codexImages.push(rawPath);
    else codexPromptFiles.push(item);

    let sizeBytes = 0;
    try { sizeBytes = fs.statSync(rawPath).size; } catch {}
    if (CLAUDE_IMAGE_EXTS.has(ext) && sizeBytes > 0 && sizeBytes <= 4 * 1024 * 1024) {
      claudeImages.push(rawPath);
    } else {
      claudePromptFiles.push(item);
    }
  }
  return { allPaths, codexImages, codexPromptFiles, claudeImages, claudePromptFiles };
}

export function formatAttachmentsPrompt(attachments) {
  if (!Array.isArray(attachments) || !attachments.length) return "";
  const lines = ["Attached files from mobile:"];
  for (const a of attachments) {
    if (a?.path) lines.push(`- ${a.name || path.basename(a.path)}: ${a.path}`);
  }
  lines.push("(Use read_file on attached paths if you need to inspect images or files.)");
  return "\n\n" + lines.join("\n");
}

function sanitizeUploadFilename(name) {
  return path.basename(String(name || "attachment.bin")).replace(/[^a-zA-Z0-9._-]/g, "_") || "attachment.bin";
}

/**
 * Factory encapsulating workspace scoping, file listing, uploads, git info, and /file serving.
 */
export function createWorkspaceFileTools({
  homeDir,
  brainRoot,
  scratchRoot,
  codexManager,
  claudeManager,
  acpManager,
  parseDesktopTranscriptFull,
  readJsonBody,
  sendJson,
}) {
  function buildWorkspacesDirectory() {
    const map = new Map();
    const addWs = (wsPath, provider, sessionCount = 0, branch = "") => {
      if (!wsPath || typeof wsPath !== "string") return;
      let resolved;
      try { resolved = path.resolve(wsPath); } catch { return; }
      if (!fs.existsSync(resolved)) return;
      const key = process.platform === "win32" ? resolved.toLowerCase() : resolved;
      const cur = map.get(key) || {
        path: resolved, name: path.basename(resolved) || resolved,
        providers: [], sessionCount: 0, branch: "",
      };
      if (provider && !cur.providers.includes(provider)) cur.providers.push(provider);
      cur.sessionCount += sessionCount;
      if (!cur.branch && branch) cur.branch = branch;
      map.set(key, cur);
    };

    if (fs.existsSync(scratchRoot)) {
      try {
        for (const d of fs.readdirSync(scratchRoot, { withFileTypes: true })) {
          if (d.isDirectory() && !d.name.startsWith(".")) addWs(path.join(scratchRoot, d.name), "gemini", 0);
        }
      } catch {}
    }
    for (const w of codexManager.listKnownWorkspaces()) addWs(w.path, "codex", w.sessionCount, w.branch);
    for (const w of claudeManager.listKnownWorkspaces()) addWs(w.path, "claude", w.sessionCount, w.branch);
    return {
      defaultWorkspace: fs.existsSync(scratchRoot) ? scratchRoot : homeDir,
      workspaces: Array.from(map.values()).sort((a, b) => (b.sessionCount - a.sessionCount) || a.name.localeCompare(b.name)),
    };
  }

  function resolveWorkspaceCwd(body) {
    if (body?.cwd && typeof body.cwd === "string") {
      const trimmed = body.cwd.trim();
      if (trimmed && fs.existsSync(trimmed) && fs.statSync(trimmed).isDirectory()) return path.resolve(trimmed);
    }
    if (body?.projectId && body.projectId !== "outside-of-project") {
      const cand = path.join(scratchRoot, String(body.projectId));
      if (fs.existsSync(cand) && fs.statSync(cand).isDirectory()) return cand;
    }
    return fs.existsSync(scratchRoot) ? scratchRoot : homeDir;
  }

  function isPathAllowedForConv(convId, targetPath, allowedConvPaths = [], explicitRoots = []) {
    const norm = path.resolve(targetPath);
    const cmpNorm = process.platform === "win32" ? norm.toLowerCase() : norm;
    const low = norm.toLowerCase();
    if (BLOCKED_BASENAMES.has(path.basename(low))) return false;
    if (low.includes(`${path.sep}.ssh${path.sep}`) || low.includes(`${path.sep}.gemini${path.sep}config${path.sep}`)) return false;

    const checkPrefix = (rootDir) => {
      const resRoot = path.resolve(rootDir);
      const cmpRoot = process.platform === "win32" ? resRoot.toLowerCase() : resRoot;
      return cmpNorm === cmpRoot || cmpNorm.startsWith(cmpRoot + path.sep);
    };

    if (convId && convId !== "_workspace" && convId !== "_mobile_uploads" && checkPrefix(path.join(brainRoot, safeConvDirName(convId)))) {
      return true;
    }
    if (checkPrefix(path.join(brainRoot, "_mobile_uploads"))) return true;

    for (const rp of allowedConvPaths) {
      const rpRes = path.resolve(rp);
      const cmpRp = process.platform === "win32" ? rpRes.toLowerCase() : rpRes;
      if (cmpRp === cmpNorm) return true;
    }
    for (const ws of (explicitRoots.length ? explicitRoots : inferWorkspaceRoots(convId, allowedConvPaths))) {
      if (checkPrefix(ws)) return true;
    }
    for (const known of buildWorkspacesDirectory().workspaces) {
      if (checkPrefix(known.path)) return true;
    }
    return fs.existsSync(scratchRoot) && checkPrefix(scratchRoot);
  }

  function appendVerifiedCwdRoot(roots, explicitCwd) {
    const reqCwd = explicitCwd ? path.resolve(explicitCwd) : "";
    if (!reqCwd || !fs.existsSync(reqCwd) || !fs.statSync(reqCwd).isDirectory()) return roots;
    if (!isPathAllowedForConv("_workspace", reqCwd, [], [])) return roots;
    const cmpReq = process.platform === "win32" ? reqCwd.toLowerCase() : reqCwd;
    if (!roots.some((r) => (process.platform === "win32" ? path.resolve(r).toLowerCase() : path.resolve(r)) === cmpReq)) {
      roots.push(reqCwd);
    }
    return roots;
  }

  async function getConvWorkspaceInfo(convId, explicitCwd = "") {
    if (!convId || convId === "_mobile_uploads" || convId === "_workspace") {
      const roots = appendVerifiedCwdRoot([], explicitCwd);
      if (!roots.length && fs.existsSync(scratchRoot) && fs.statSync(scratchRoot).isDirectory()) roots.push(path.resolve(scratchRoot));
      return { roots, referencedPaths: [], artifacts: [] };
    }
    if (isNativeCodexId(convId) && codexManager.isConfigured()) {
      const cwd = await codexManager.getWorkspaceRoot(convId).catch(() => "");
      let refs = [];
      try { refs = (await codexManager.getTranscriptPayload(convId, { limit: 15 })).referencedPaths || []; } catch {}
      const roots = cwd && fs.existsSync(cwd) ? [path.resolve(cwd)] : [];
      for (const r of inferWorkspaceRoots(convId, refs)) {
        const rr = path.resolve(r);
        if (!roots.includes(rr)) roots.push(rr);
      }
      return { roots: appendVerifiedCwdRoot(roots, explicitCwd), referencedPaths: refs, artifacts: [] };
    }
    if (isNativeClaudeId(convId) && claudeManager.isConfigured()) {
      const cwd = await claudeManager.getWorkspaceRoot(convId).catch(() => "");
      let refs = [];
      try { refs = (await claudeManager.getTranscriptPayload(convId, { limit: 40 })).referencedPaths || []; } catch {}
      const roots = cwd && fs.existsSync(cwd) ? [path.resolve(cwd)] : [];
      for (const r of inferWorkspaceRoots(convId, refs)) {
        const rr = path.resolve(r);
        if (!roots.includes(rr)) roots.push(rr);
      }
      return { roots: appendVerifiedCwdRoot(roots, explicitCwd), referencedPaths: refs, artifacts: [] };
    }
    if (convId.startsWith("acp:")) {
      const sess = acpManager.sessions.get(convId);
      const roots = sess?.cwd && fs.existsSync(sess.cwd) ? [path.resolve(sess.cwd)] : [];
      const refs = [
        ...(Array.isArray(sess?.referencedPaths) ? sess.referencedPaths : []),
        ...(Array.isArray(sess?.filesChanged) ? sess.filesChanged.map((f) => f.path).filter(Boolean) : []),
      ];
      for (const r of inferWorkspaceRoots(convId, refs)) {
        const rr = path.resolve(r);
        if (!roots.includes(rr)) roots.push(rr);
      }
      return { roots: appendVerifiedCwdRoot(roots, explicitCwd), referencedPaths: refs, artifacts: [] };
    }
    const parsed = parseDesktopTranscriptFull(convId, -1, "RUN_STATE_IDLE", { recentFullOnly: true });
    const roots = inferWorkspaceRoots(convId, parsed.referencedPaths);
    appendVerifiedCwdRoot(roots, explicitCwd);
    return { roots, referencedPaths: parsed.referencedPaths || [], artifacts: parsed.artifacts || [] };
  }

  function getMobileUploadsDirsForConv(convId) {
    const dirs = [];
    if (convId && convId !== "_mobile_uploads" && convId !== "_workspace") {
      dirs.push({
        dir: path.resolve(path.join(brainRoot, safeConvDirName(convId), "scratch", "uploads")),
        label: "Session Uploads",
        scopeConvId: convId,
      });
    }
    dirs.push({
      dir: path.resolve(path.join(brainRoot, "_mobile_uploads")),
      label: "Mobile Uploads",
      scopeConvId: convId && convId !== "_workspace" ? convId : "_mobile_uploads",
    });
    return dirs;
  }

  function buildFileEntry(convId, fullPath, relPath, rootName, st, { isUpload = false, isArtifact = false } = {}) {
    const ext = path.extname(fullPath).toLowerCase();
    const isImage = IMAGE_EXTS.has(ext) || ext === ".svg";
    const isVideo = VIDEO_EXTS.has(ext);
    const isAudio = AUDIO_EXTS.has(ext);
    const isPdf = ext === ".pdf";
    const fKind = isImage ? "image" : (isVideo ? "video" : (isAudio ? "audio" : (isPdf ? "pdf" : "file")));
    const routeConv = convId || "_mobile_uploads";
    const { urlPath, thumbUrlPath } = makeConversationFileUrls(routeConv, fullPath, {
      raw: isImage || isVideo || isAudio || isPdf,
      thumb: isVideo || isImage,
    });
    return {
      name: path.basename(fullPath), relPath, path: fullPath, root: rootName, kind: fKind,
      mimeType: MIME_BY_EXT[ext] || "application/octet-stream",
      sizeBytes: st?.size || 0, mtimeMs: Math.round(st?.mtimeMs || 0),
      isUpload: Boolean(isUpload), isArtifact: Boolean(isArtifact), canDelete: Boolean(isUpload),
      urlPath, thumbUrlPath,
    };
  }

  async function listWorkspaceFiles(convId, query = "", opts = {}) {
    const explicitCwd = String(opts.cwd || "").trim();
    const subDir = String(opts.dir || "").replace(/\\/g, "/").replace(/^\/+|\/+$/g, "");
    const scopeFilter = String(opts.scope || "all").toLowerCase();
    const routeConv = convId || "_mobile_uploads";
    const { roots: workspaces, artifacts } = await getConvWorkspaceInfo(routeConv, explicitCwd);
    const out = [], seen = new Set(), directories = [], dirSeen = new Set();
    const q = query.trim().toLowerCase();
    const seenKey = (p) => (process.platform === "win32" ? path.resolve(p).toLowerCase() : path.resolve(p));

    const pushUploadDir = (dirPath, rootLabel) => {
      if (!fs.existsSync(dirPath)) return;
      let entries = [];
      try { entries = fs.readdirSync(dirPath, { withFileTypes: true }); } catch { return; }
      entries.sort((a, b) => b.name.localeCompare(a.name));
      for (const e of entries) {
        if (!e.isFile() || BLOCKED_BASENAMES.has(e.name.toLowerCase())) continue;
        const full = path.resolve(path.join(dirPath, e.name));
        const key = seenKey(full);
        if (seen.has(key)) continue;
        const displayName = e.name.replace(/^\d{10,15}_/, "") || e.name;
        if (q && !displayName.toLowerCase().includes(q) && !e.name.toLowerCase().includes(q)) continue;
        seen.add(key);
        try {
          const item = buildFileEntry(routeConv, full, displayName, rootLabel, fs.statSync(full), { isUpload: true });
          item.name = displayName;
          out.push(item);
        } catch {}
      }
    };

    if (scopeFilter === "all" || scopeFilter === "uploads") {
      for (const u of getMobileUploadsDirsForConv(routeConv)) pushUploadDir(u.dir, u.label);
      for (const a of artifacts) {
        if (q && !a.name.toLowerCase().includes(q) && !a.title.toLowerCase().includes(q)) continue;
        const key = seenKey(a.path);
        if (seen.has(key)) continue;
        seen.add(key);
        try {
          const st = fs.existsSync(a.path) ? fs.statSync(a.path) : { size: a.sizeBytes, mtimeMs: a.updatedMs || 0 };
          out.push(buildFileEntry(routeConv, path.resolve(a.path), a.name, a.location || "Artifact", st, { isArtifact: true }));
        } catch {}
      }
    }

    if (scopeFilter !== "uploads") {
      const skipDirs = new Set(["node_modules", ".git", "dist", "build", ".gradle", "__pycache__", ".venv", "venv"]);
      const walk = (rootDir, rootName, curDir, depth, maxDepth) => {
        if (depth > maxDepth || out.length >= 220) return;
        let entries;
        try { entries = fs.readdirSync(curDir, { withFileTypes: true }); } catch { return; }
        entries.sort((a, b) => (a.isDirectory() !== b.isDirectory() ? (a.isDirectory() ? -1 : 1) : a.name.localeCompare(b.name)));
        for (const e of entries) {
          if (out.length >= 220) return;
          if (e.name.startsWith(".") && e.name !== ".agents") continue;
          const childFull = path.resolve(path.join(curDir, e.name));
          if (e.isDirectory()) {
            if (skipDirs.has(e.name)) continue;
            const relDir = path.relative(rootDir, childFull).replace(/\\/g, "/");
            if (depth === 0 && !q) {
              const dKey = rootName + "/" + relDir;
              if (!dirSeen.has(dKey)) { dirSeen.add(dKey); directories.push({ name: e.name, relPath: relDir, root: rootName, path: childFull }); }
            }
            if (depth < maxDepth) walk(rootDir, rootName, childFull, depth + 1, maxDepth);
          } else if (e.isFile()) {
            const key = seenKey(childFull);
            if (seen.has(key)) continue;
            const ext = path.extname(e.name).toLowerCase();
            if (!IMAGE_EXTS.has(ext) && !VIDEO_EXTS.has(ext) && !AUDIO_EXTS.has(ext) && !PREVIEWABLE_DOC_EXTS.has(ext) && !TEXT_EXTS.has(ext)) continue;
            const rel = path.relative(rootDir, childFull).replace(/\\/g, "/");
            if (q && !rel.toLowerCase().includes(q) && !e.name.toLowerCase().includes(q)) continue;
            seen.add(key);
            try { out.push(buildFileEntry(routeConv, childFull, rel, rootName, fs.statSync(childFull))); } catch {}
          }
        }
      };
      for (const ws of workspaces) {
        const wsRes = path.resolve(ws);
        let startDir = wsRes;
        if (subDir && !q) {
          const cand = path.resolve(path.join(wsRes, subDir));
          const cmpWs = process.platform === "win32" ? wsRes.toLowerCase() : wsRes;
          const cmpCand = process.platform === "win32" ? cand.toLowerCase() : cand;
          if ((cmpCand === cmpWs || cmpCand.startsWith(cmpWs + path.sep)) && fs.existsSync(cand) && fs.statSync(cand).isDirectory()) startDir = cand;
          else continue;
        }
        walk(wsRes, path.basename(wsRes) || wsRes, startDir, 0, q ? 5 : (subDir ? 2 : 3));
      }
    }
    return { workspaces, dir: subDir, directories, files: out };
  }

  function resolveUploadTargetDir(convId, workspaceDir = "") {
    const ws = String(workspaceDir || "").trim();
    if (ws) {
      const resolvedWs = path.resolve(ws);
      if (fs.existsSync(resolvedWs) && fs.statSync(resolvedWs).isDirectory() && isPathAllowedForConv(convId || "_workspace", resolvedWs, [], [resolvedWs])) {
        return path.join(resolvedWs, ".cybr-uploads");
      }
    }
    return convId && convId !== "_mobile_uploads" && convId !== "_workspace"
      ? path.join(brainRoot, safeConvDirName(convId), "scratch", "uploads")
      : path.join(brainRoot, "_mobile_uploads");
  }

  function buildUploadResponse(convId, rawName, finalName, fullPath, mimeType, sizeBytes) {
    const ext = path.extname(finalName).toLowerCase();
    const resolvedMime = String(mimeType || MIME_BY_EXT[ext] || "application/octet-stream");
    const isImage = IMAGE_EXTS.has(ext) || ext === ".svg" || resolvedMime.startsWith("image/");
    const isVideo = VIDEO_EXTS.has(ext) || resolvedMime.startsWith("video/");
    const isAudio = AUDIO_EXTS.has(ext) || resolvedMime.startsWith("audio/");
    const isPdf = ext === ".pdf" || resolvedMime === "application/pdf";
    const { urlPath, thumbUrlPath } = makeConversationFileUrls(convId, fullPath, {
      raw: true,
      thumb: isImage || isVideo,
    });
    return {
      name: rawName, savedName: finalName, path: fullPath, mimeType: resolvedMime, sizeBytes,
      isImage, isVideo, isAudio, isPdf, urlPath, thumbUrlPath,
    };
  }

  function handleUpload(convId, body) {
    const rawName = sanitizeUploadFilename(body.filename || "attachment.png");
    const b64 = String(body.base64Data || "").replace(/^data:[^;]+;base64,/, "");
    if (!b64) throw Object.assign(new Error("base64Data is required"), { statusCode: 400 });
    const buf = Buffer.from(b64, "base64");
    if (buf.length > MAX_UPLOAD_BYTES) throw Object.assign(new Error("File too large (max 48 MB)"), { statusCode: 413 });
    const dir = resolveUploadTargetDir(convId, body.workspace || "");
    fs.mkdirSync(dir, { recursive: true });
    const finalName = `${Date.now()}_${rawName}`;
    const fullPath = path.join(dir, finalName);
    fs.writeFileSync(fullPath, buf);
    return buildUploadResponse(convId, rawName, finalName, fullPath, body.mimeType, buf.length);
  }

  function handleStreamUpload(req, convId, { filename = "upload.bin", mimeType = "", workspace = "" } = {}) {
    return new Promise((resolve, reject) => {
      const rawName = sanitizeUploadFilename(filename);
      const dir = resolveUploadTargetDir(convId, workspace);
      fs.mkdirSync(dir, { recursive: true });
      const finalName = `${Date.now()}_${rawName}`;
      const fullPath = path.join(dir, finalName);
      const tmpPath = `${fullPath}.part-${crypto.randomBytes(4).toString("hex")}`;
      const ws = fs.createWriteStream(tmpPath);
      let sizeBytes = 0, settled = false;
      const fail = (err) => {
        if (settled) return;
        settled = true;
        try { ws.destroy(); } catch {}
        try { if (fs.existsSync(tmpPath)) fs.unlinkSync(tmpPath); } catch {}
        reject(err);
      };
      req.on("data", (chunk) => {
        if (settled) return;
        sizeBytes += chunk.length;
        if (sizeBytes > MAX_UPLOAD_BYTES) {
          req.destroy();
          return fail(Object.assign(new Error("File too large (max 48 MB)"), { statusCode: 413 }));
        }
        if (!ws.write(chunk)) { req.pause(); ws.once("drain", () => { if (!settled) req.resume(); }); }
      });
      req.on("aborted", () => fail(Object.assign(new Error("Upload aborted"), { statusCode: 499 })));
      req.on("error", fail);
      ws.on("error", fail);
      req.on("end", () => {
        if (settled) return;
        ws.end(() => {
          if (settled) return;
          try {
            if (sizeBytes === 0) {
              try { if (fs.existsSync(tmpPath)) fs.unlinkSync(tmpPath); } catch {}
              return fail(Object.assign(new Error("Empty upload payload"), { statusCode: 400 }));
            }
            fs.renameSync(tmpPath, fullPath);
            settled = true;
            resolve(buildUploadResponse(convId, rawName, finalName, fullPath, mimeType, sizeBytes));
          } catch (e) { fail(e); }
        });
      });
    });
  }

  async function processUploadHttp(req, url, convId) {
    const ctype = String(req.headers["content-type"] || "").toLowerCase();
    if (ctype.includes("application/json")) return handleUpload(convId, await readJsonBody(req));
    return handleStreamUpload(req, convId, {
      filename: url.searchParams.get("filename") || req.headers["x-filename"] || "upload.bin",
      mimeType: url.searchParams.get("mimeType") || req.headers["x-mime-type"] || ctype || "",
      workspace: url.searchParams.get("workspace") || req.headers["x-workspace"] || "",
    });
  }

  async function inspectGitWorkspace(convId) {
    const { roots: workspaces } = await getConvWorkspaceInfo(convId);
    return inspectGitRepos(workspaces);
  }

  async function serveConversationFile(req, res, url, id) {
    const reqPath = url.searchParams.get("path") || "";
    const explicitCwd = url.searchParams.get("cwd") || "";
    const rawMode = url.searchParams.get("raw") === "1";
    const thumbMode = url.searchParams.get("thumb") === "1";
    if (!reqPath) return sendJson(res, 400, { error: "path query parameter is required" });

    let candidate = fileUriToLocalPath(reqPath);
    const wsInfo = await getConvWorkspaceInfo(id, explicitCwd);
    if (!path.isAbsolute(candidate)) {
      const searchDirs = [
        path.join(brainRoot, safeConvDirName(id)),
        ...(wsInfo.roots || []),
        scratchRoot,
      ].filter(Boolean);
      let matched = "";
      for (const dir of searchDirs) {
        const cand = path.resolve(dir, candidate);
        if (fs.existsSync(cand) && fs.statSync(cand).isFile()) {
          matched = cand;
          break;
        }
      }
      candidate = matched || path.join(brainRoot, safeConvDirName(id), candidate);
    }
    if (!isPathAllowedForConv(id, candidate, wsInfo.referencedPaths, wsInfo.roots)) {
      return sendJson(res, 403, { error: "Access denied for path outside conversation scope" });
    }
    const resolved = path.resolve(candidate);
    if (!fs.existsSync(resolved) || !fs.statSync(resolved).isFile()) {
      return sendJson(res, 404, { error: "File not found" });
    }
    if (req.method === "DELETE") {
      const cmpRes = process.platform === "win32" ? resolved.toLowerCase() : resolved;
      const uploadDirs = [
        ...getMobileUploadsDirsForConv(id).map((u) => path.resolve(u.dir)),
        ...(wsInfo.roots || []).map((r) => path.resolve(path.join(r, ".cybr-uploads"))),
      ];
      const inUploadDir = uploadDirs.some((uDir) => {
        const cmpDir = process.platform === "win32" ? uDir.toLowerCase() : uDir;
        return cmpRes.startsWith(cmpDir + path.sep);
      });
      if (!inUploadDir) return sendJson(res, 403, { error: "Only uploaded mobile files may be deleted" });
      fs.unlinkSync(resolved);
      return sendJson(res, 200, { ok: true, deleted: resolved });
    }

    const st = fs.statSync(resolved);
    const ext = path.extname(resolved).toLowerCase();
    const mimeType = MIME_BY_EXT[ext] || "application/octet-stream";

    if (thumbMode && VIDEO_EXTS.has(ext)) {
      const thumbPath = await getOrCreateVideoThumb(resolved, st);
      if (thumbPath && fs.existsSync(thumbPath)) {
        const tst = fs.statSync(thumbPath);
        res.writeHead(200, { "Content-Type": "image/jpeg", "Content-Length": tst.size, "Cache-Control": "private, max-age=300" });
        if (req.method === "HEAD") return res.end();
        const stream = fs.createReadStream(thumbPath);
        stream.on("error", () => { try { res.destroy(); } catch {} });
        res.on("close", () => stream.destroy());
        return stream.pipe(res);
      }
      return sendJson(res, 404, { error: "Thumbnail unavailable" });
    }

    if (rawMode || thumbMode) {
      const rangeHeader = req.headers.range;
      if (rangeHeader && st.size > 0) {
        const m = /^bytes=(\d*)-(\d*)$/.exec(String(rangeHeader).trim());
        if (!m) { res.writeHead(416, { "Content-Range": `bytes */${st.size}` }); return res.end(); }
        let start = m[1] ? parseInt(m[1], 10) : 0;
        let end = m[2] ? parseInt(m[2], 10) : st.size - 1;
        if (!m[1] && m[2]) { start = Math.max(0, st.size - parseInt(m[2], 10)); end = st.size - 1; }
        if (Number.isNaN(start) || Number.isNaN(end) || start > end || start >= st.size) {
          res.writeHead(416, { "Content-Range": `bytes */${st.size}` });
          return res.end();
        }
        end = Math.min(end, st.size - 1);
        res.writeHead(206, {
          "Content-Type": mimeType, "Accept-Ranges": "bytes",
          "Content-Range": `bytes ${start}-${end}/${st.size}`,
          "Content-Length": end - start + 1, "Cache-Control": "private, max-age=120",
        });
        if (req.method === "HEAD") return res.end();
        const stream = fs.createReadStream(resolved, { start, end });
        stream.on("error", () => { try { res.destroy(); } catch {} });
        res.on("close", () => stream.destroy());
        return stream.pipe(res);
      }
      res.writeHead(200, {
        "Content-Type": mimeType, "Accept-Ranges": "bytes", "Content-Length": st.size, "Cache-Control": "private, max-age=120",
      });
      if (req.method === "HEAD") return res.end();
      const stream = fs.createReadStream(resolved);
      stream.on("error", () => { try { res.destroy(); } catch {} });
      res.on("close", () => stream.destroy());
      return stream.pipe(res);
    }

    const isImage = IMAGE_EXTS.has(ext) || ext === ".svg";
    const isPdf = ext === ".pdf";
    const isVideo = VIDEO_EXTS.has(ext);
    const isAudio = AUDIO_EXTS.has(ext);
    if (isImage || isPdf || isVideo || isAudio) {
      const { urlPath } = makeConversationFileUrls(id, resolved, { raw: true });
      const thumbUrlPath = isVideo
        ? makeConversationFileUrls(id, resolved, { raw: false, thumb: true }).thumbUrlPath
        : (isImage ? urlPath : "");
      return sendJson(res, 200, {
        name: path.basename(resolved), path: resolved, mimeType, sizeBytes: st.size,
        isImage, isPdf, isVideo, isAudio, isBinary: true, urlPath, thumbUrlPath, content: "",
      });
    }

    const maxBytes = 512 * 1024;
    const fd = fs.openSync(resolved, "r");
    const toRead = Math.min(st.size, maxBytes);
    const buf = Buffer.alloc(toRead);
    fs.readSync(fd, buf, 0, toRead, 0);
    fs.closeSync(fd);
    return sendJson(res, 200, {
      name: path.basename(resolved), path: resolved, mimeType, sizeBytes: st.size,
      isImage: false, isPdf: false, isVideo: false, isAudio: false, isBinary: false,
      truncated: st.size > maxBytes, thumbUrlPath: "", content: buf.toString("utf8"),
    });
  }

  return {
    appendVerifiedCwdRoot,
    buildWorkspacesDirectory,
    getConvWorkspaceInfo,
    inspectGitWorkspace,
    isPathAllowedForConv,
    listWorkspaceFiles,
    processUploadHttp,
    resolveWorkspaceCwd,
    serveConversationFile,
  };
}
