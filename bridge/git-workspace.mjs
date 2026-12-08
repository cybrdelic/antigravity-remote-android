import fs from "node:fs";
import path from "node:path";
import { execFile } from "node:child_process";
import { promisify } from "node:util";

const execFileAsync = promisify(execFile);

export function validateWorkspaceAndFile(roots = [], workspace = "", filePath = "") {
  const normRoots = (Array.isArray(roots) ? roots : [])
    .filter((r) => typeof r === "string" && r && fs.existsSync(path.join(r, ".git")))
    .map((r) => path.resolve(r));
  if (!normRoots.length) {
    throw Object.assign(new Error("No git repository found for this conversation"), { statusCode: 404 });
  }
  let targetWs = normRoots[0];
  if (workspace) {
    const reqWs = path.resolve(String(workspace));
    const matched = normRoots.find((r) => r.toLowerCase() === reqWs.toLowerCase());
    if (!matched) {
      throw Object.assign(new Error("Workspace is outside this conversation's repositories"), { statusCode: 403 });
    }
    targetWs = matched;
  }

  let relPath = "";
  if (filePath) {
    const raw = String(filePath).trim();
    const resolved = path.isAbsolute(raw) ? path.resolve(raw) : path.resolve(targetWs, raw);
    const rel = path.relative(targetWs, resolved);
    if (!rel || rel.startsWith("..") || path.isAbsolute(rel) || rel === ".git" || rel.startsWith(`.git${path.sep}`)) {
      throw Object.assign(new Error("Invalid file path outside workspace"), { statusCode: 400 });
    }
    relPath = rel.replace(/\\/g, "/");
  }
  return { ws: targetWs, relPath };
}

function parseNumstatMap(stdout) {
  const map = new Map();
  for (const line of String(stdout || "").split(/\r?\n/)) {
    const parts = line.split("\t");
    if (parts.length < 3) continue;
    const key = parts[2].trim();
    const prev = map.get(key) || { added: 0, removed: 0 };
    prev.added += Number(parts[0]) || 0;
    prev.removed += Number(parts[1]) || 0;
    map.set(key, prev);
  }
  return map;
}

export async function inspectGitRepos(roots = []) {
  const results = [];
  for (const rawWs of Array.isArray(roots) ? roots : []) {
    if (!rawWs || !fs.existsSync(path.join(rawWs, ".git"))) continue;
    const ws = path.resolve(rawWs);
    try {
      const [{ stdout: statusOut }, { stdout: branchOut }, { stdout: unstagedStat }, { stdout: stagedStat }] =
        await Promise.all([
          execFileAsync("git", ["-C", ws, "status", "--porcelain=v1", "--untracked-files=all"], { timeout: 6000 }),
          execFileAsync("git", ["-C", ws, "rev-parse", "--abbrev-ref", "HEAD"], { timeout: 5000 }).catch(() => ({ stdout: "HEAD" })),
          execFileAsync("git", ["-C", ws, "diff", "--numstat"], { timeout: 5000 }).catch(() => ({ stdout: "" })),
          execFileAsync("git", ["-C", ws, "diff", "--cached", "--numstat"], { timeout: 5000 }).catch(() => ({ stdout: "" })),
        ]);

      let recentCommits = [];
      let branches = [];
      let ahead = 0;
      let behind = 0;
      let stashCount = 0;
      try {
        const [{ stdout: logOut }, { stdout: brListOut }, { stdout: abOut }, { stdout: stOut }] = await Promise.all([
          execFileAsync("git", ["-C", ws, "log", "-n", "8", "--pretty=format:%h%x09%s%x09%an%x09%ar"], { timeout: 5000 }),
          execFileAsync("git", ["-C", ws, "for-each-ref", "--sort=-committerdate", "--format=%(refname:short)", "refs/heads"], { timeout: 5000 }).catch(() => ({ stdout: "" })),
          execFileAsync("git", ["-C", ws, "rev-list", "--left-right", "--count", "HEAD...@{u}"], { timeout: 4000 }).catch(() => ({ stdout: "" })),
          execFileAsync("git", ["-C", ws, "stash", "list"], { timeout: 4000 }).catch(() => ({ stdout: "" })),
        ]);
        recentCommits = String(logOut || "")
          .split(/\r?\n/)
          .filter(Boolean)
          .map((line) => {
            const [hash = "", message = "", author = "", relativeTime = ""] = line.split("\t");
            return { hash, message, author, relativeTime };
          });
        branches = String(brListOut || "")
          .split(/\r?\n/)
          .map((s) => s.trim())
          .filter(Boolean)
          .slice(0, 25);
        const abParts = String(abOut || "").trim().split(/\s+/);
        if (abParts.length === 2) {
          ahead = Number(abParts[0]) || 0;
          behind = Number(abParts[1]) || 0;
        }
        stashCount = String(stOut || "")
          .split(/\r?\n/)
          .filter((l) => l.trim().length > 0)
          .length;
      } catch {}

      const unstagedMap = parseNumstatMap(unstagedStat);
      const stagedMap = parseNumstatMap(stagedStat);
      const files = [];
      let stagedCount = 0;
      let unstagedCount = 0;

      for (const rawLine of String(statusOut || "").split(/\r?\n/)) {
        if (!rawLine || rawLine.length < 4) continue;
        const x = rawLine[0];
        const y = rawLine[1];
        let fileRel = rawLine.slice(3).trim();
        if (fileRel.includes(" -> ")) fileRel = fileRel.split(" -> ").pop().trim();
        if (fileRel.startsWith("\"") && fileRel.endsWith("\"")) {
          fileRel = fileRel.slice(1, -1);
        }
        const full = path.join(ws, fileRel);
        const staged = x !== " " && x !== "?";
        const unstaged = y !== " " || x === "?";
        if (staged) stagedCount++;
        if (unstaged) unstagedCount++;

        let diff = "";
        try {
          const { stdout: fdiff } = await execFileAsync("git", ["-C", ws, "diff", "HEAD", "--", fileRel], { timeout: 5000 });
          diff = String(fdiff || "");
        } catch {
          try {
            const { stdout: cdiff } = await execFileAsync("git", ["-C", ws, "diff", "--cached", "--", fileRel], { timeout: 5000 });
            diff = String(cdiff || "");
          } catch {}
        }
        if (!diff && (x === "?" || y === "?")) {
          try {
            const st = fs.statSync(full);
            if (st.isFile() && st.size <= 32768) {
              diff = fs.readFileSync(full, "utf8").split(/\r?\n/).slice(0, 60).map((l) => `+${l}`).join("\n");
            }
          } catch {}
        }
        const uSt = unstagedMap.get(fileRel) || { added: 0, removed: 0 };
        const sSt = stagedMap.get(fileRel) || { added: 0, removed: 0 };
        const statusCode = `${x}${y}`.trim() || "M";
        files.push({
          status: statusCode,
          staged,
          unstaged,
          name: path.basename(fileRel),
          path: full,
          relPath: fileRel.replace(/\\/g, "/"),
          added: uSt.added + sSt.added,
          removed: uSt.removed + sSt.removed,
          diff: diff.slice(0, 6000),
        });
      }

      results.push({
        workspace: ws,
        workspaceName: path.basename(ws),
        branch: String(branchOut || "").trim(),
        branches,
        ahead,
        behind,
        stashCount,
        stagedCount,
        unstagedCount,
        files,
        recentCommits,
      });
    } catch {}
  }
  return results;
}

function validateBranchName(branch) {
  const b = String(branch || "").trim();
  if (!b || b.startsWith("-") || b.includes("..") || !/^[A-Za-z0-9._/-]+$/.test(b)) {
    throw Object.assign(new Error("Invalid branch name"), { statusCode: 400 });
  }
  return b;
}

export async function executeGitAction({
  roots = [],
  workspace = "",
  action = "",
  filePath = "",
  message = "",
  stageAll = false,
  branch = "",
  confirm = false,
} = {}) {
  const act = String(action || "").trim().toLowerCase();
  const { ws, relPath } = validateWorkspaceAndFile(roots, workspace, filePath);

  if (act === "stage") {
    if (!relPath) throw Object.assign(new Error("filePath is required for stage"), { statusCode: 400 });
    await execFileAsync("git", ["-C", ws, "add", "--", relPath], { timeout: 8000 });
    return { ok: true, action: act, workspace: ws, relPath };
  }
  if (act === "unstage") {
    if (!relPath) throw Object.assign(new Error("filePath is required for unstage"), { statusCode: 400 });
    try {
      await execFileAsync("git", ["-C", ws, "reset", "HEAD", "--", relPath], { timeout: 8000 });
    } catch {
      await execFileAsync("git", ["-C", ws, "rm", "--cached", "--", relPath], { timeout: 8000 });
    }
    return { ok: true, action: act, workspace: ws, relPath };
  }
  if (act === "stage_all") {
    await execFileAsync("git", ["-C", ws, "add", "-A"], { timeout: 10000 });
    return { ok: true, action: act, workspace: ws };
  }
  if (act === "unstage_all") {
    try {
      await execFileAsync("git", ["-C", ws, "reset", "HEAD"], { timeout: 8000 });
    } catch {
      await execFileAsync("git", ["-C", ws, "rm", "-r", "--cached", "."], { timeout: 8000 }).catch(() => {});
    }
    return { ok: true, action: act, workspace: ws };
  }
  if (act === "commit") {
    const commitMsg = String(message || "").trim();
    if (!commitMsg) throw Object.assign(new Error("Commit message is required"), { statusCode: 400 });
    if (stageAll) {
      await execFileAsync("git", ["-C", ws, "add", "-A"], { timeout: 10000 });
    }
    const { stdout, stderr } = await execFileAsync("git", ["-C", ws, "commit", "-m", commitMsg], { timeout: 15000 });
    return {
      ok: true,
      action: act,
      workspace: ws,
      output: String(stdout || stderr || "").trim(),
    };
  }
  if (act === "checkout") {
    const targetBranch = validateBranchName(branch || message);
    const { stdout, stderr } = await execFileAsync("git", ["-C", ws, "checkout", targetBranch], { timeout: 12000 });
    return {
      ok: true,
      action: act,
      workspace: ws,
      branch: targetBranch,
      output: String(stdout || stderr || "").trim(),
    };
  }
  if (act === "pull") {
    const { stdout, stderr } = await execFileAsync("git", ["-C", ws, "pull", "--ff-only"], { timeout: 20000 });
    return {
      ok: true,
      action: act,
      workspace: ws,
      output: String(stdout || stderr || "").trim(),
    };
  }
  if (act === "stash") {
    const args = ["-C", ws, "stash", "push"];
    if (String(message || "").trim()) args.push("-m", String(message).trim());
    const { stdout, stderr } = await execFileAsync("git", args, { timeout: 12000 });
    return {
      ok: true,
      action: act,
      workspace: ws,
      output: String(stdout || stderr || "").trim(),
    };
  }
  if (act === "stash_pop") {
    const { stdout, stderr } = await execFileAsync("git", ["-C", ws, "stash", "pop"], { timeout: 12000 });
    return {
      ok: true,
      action: act,
      workspace: ws,
      output: String(stdout || stderr || "").trim(),
    };
  }
  if (act === "discard") {
    if (confirm !== true) {
      throw Object.assign(new Error("Explicit confirm: true is required for discard"), { statusCode: 400 });
    }
    if (!relPath) {
      throw Object.assign(new Error("filePath is required for discard"), { statusCode: 400 });
    }
    const { stdout: stOut } = await execFileAsync("git", ["-C", ws, "status", "--porcelain=v1", "--", relPath], { timeout: 5000 });
    const statusLine = String(stOut || "").trim();
    if (statusLine.startsWith("??")) {
      const targetFile = path.resolve(ws, relPath);
      fs.rmSync(targetFile, { recursive: true, force: true });
    } else {
      await execFileAsync("git", ["-C", ws, "checkout", "HEAD", "--", relPath], { timeout: 8000 });
    }
    return { ok: true, action: act, workspace: ws, relPath };
  }
  throw Object.assign(new Error(`Unsupported git action: ${action}`), { statusCode: 400 });
}
