import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { ProviderHistory } from "./provider-history.mjs";

const sessionId = "12345678-1234-1234-1234-123456789abc";
const projectHash = "a".repeat(64);
const ts = "2026-12-07T00:00:00Z";
const fixtures = {
  codex: (cwd) => [
    {type:"session_meta",timestamp:ts,payload:{cwd,id:sessionId}},
    {type:"response_item",timestamp:ts,payload:{type:"message",role:"user",content:[{type:"input_text",text:"Describe it"}]}},
    {type:"response_item",timestamp:ts,payload:{type:"reasoning",summary:"NEVER EXPORT"}},
    {type:"response_item",timestamp:ts,payload:{type:"message",role:"assistant",content:[{type:"output_text",text:"Codex answer"}]}},
  ],
  claude: (cwd) => [
    {type:"user",timestamp:ts,cwd,sessionId,message:{role:"user",content:"Describe it"}},
    {type:"assistant",timestamp:ts,cwd,sessionId,message:{role:"assistant",content:[{type:"thinking",text:"NEVER EXPORT"},{type:"text",text:"Claude answer"}]}},
    {type:"assistant",timestamp:ts,cwd,sessionId,isSidechain:true,message:{role:"assistant",content:"NEVER EXPORT"}},
  ],
  gemini: () => ({sessionId,projectHash,startTime:ts,lastUpdated:ts,messages:[
    {type:"user",content:[{text:"Describe it"}],timestamp:ts},
    {type:"gemini",content:"Gemini answer",thoughts:["NEVER EXPORT"],timestamp:ts},
    {type:"info",content:"NEVER EXPORT"},
  ]}),
};
const names = {codex:"rollout-test.jsonl",claude:sessionId + ".jsonl",gemini:"session-test.json"};
async function setup(t) {
  const dir = await fs.realpath(await fs.mkdtemp(path.join(os.tmpdir(),"cybr-history-fixture-")));
  t.after(()=>fs.rm(dir,{recursive:true,force:true}));
  const project = path.join(dir,"testproject"), transcriptRoot = path.join(dir,"selected");
  await fs.mkdir(project); await fs.mkdir(transcriptRoot);
  const transcripts = [];
  for (const provider of Object.keys(fixtures)) {
    const transcript = path.join(transcriptRoot, names[provider]), data = fixtures[provider](project);
    await fs.writeFile(transcript, Array.isArray(data) ? data.map(x=>JSON.stringify(x)).join("\n") : JSON.stringify(data));
    transcripts.push({provider,project,transcriptRoot,transcript,projectHash});
  }
  return {project, transcripts};
}
test("unconfigured means no transcript access", async () => {
  assert.deepEqual(await new ProviderHistory().list(),{rows:[],errors:[]});
});
test("all three providers in a shared chat contract, bound to a canonical project, plain messages only", async (t) => {
  const {transcripts} = await setup(t);
  const history = new ProviderHistory({transcripts});
  const {rows,errors} = await history.list();
  assert.deepEqual(errors,[]);
  assert.deepEqual(rows.map(x=>x.provider),["codex","claude","gemini"]);
  assert.equal(new Set(rows.map(x=>x.id)).size,3);
  assert.equal(new Set(rows.map(x=>x.metadata.projectId)).size,1);
  for (const row of rows) {
    const payload = await history.read(row.id);
    assert.equal(payload.items.length,2);
    assert.deepEqual(payload.items.map(x=>x.kind),["user","assistant"]);
    assert.match(payload.items[1].text,/ answer$/);
    assert.equal(JSON.stringify(payload).includes("NEVER EXPORT"),false);
    assert.equal(JSON.stringify(payload).includes(transcripts[0].project),false);
  }
  assert.equal(await history.read(sessionId),undefined);
});
test("wrong project, wrong Gemini hash and unselected outside data do not appear", async(t)=>{
  const {transcripts} = await setup(t);
  const wrongProject = path.dirname(transcripts[0].project);
  transcripts[0].project = wrongProject;
  transcripts[1].transcriptRoot = transcripts[1].project;
  transcripts[2].projectHash = "b".repeat(64);
  const result = await new ProviderHistory({transcripts}).list();
  assert.deepEqual(result.rows,[]);
  assert.equal(result.errors.length,3);
  assert.equal(JSON.stringify(result).includes(wrongProject),false);
});
test("explicit file selection never follows symlinks and large files are reported", async(t)=>{
  const {transcripts} = await setup(t);
  const file = transcripts[0].transcript;
  await fs.rename(file, file + ".original");
  if (process.platform === "win32") await fs.symlink(path.dirname(file), file, "junction");
  else await fs.symlink(file + ".original", file);
  await fs.writeFile(transcripts[1].transcript, "a".repeat(512*1024 + 1));
  const result = await new ProviderHistory({transcripts}).list();
  assert.deepEqual(result.rows.map(x=>x.provider),["gemini"]);
  assert.match(result.errors[0], /not a selected transcript/);
  assert.match(result.errors[1], /512 KiB/);
});

test("actual bridge HTTP auth, unified list/transcript, and read-only boundary", async(t)=>{
  const {spawn} = await import("node:child_process");
  const {once} = await import("node:events");
  const {pathToFileURL} = await import("node:url");
  const {transcripts} = await setup(t);
  const tmp = await fs.mkdtemp(path.join(os.tmpdir(),"cybr-bridge-http-"));

  for (const filename of (await fs.readdir(new URL(".",import.meta.url))).filter(x => x.endsWith(".mjs") && !x.endsWith(".test.mjs"))) {
    await fs.copyFile(new URL(filename,import.meta.url),path.join(tmp,filename));
  }
  await fs.writeFile(path.join(tmp,"bridge-config.json"),JSON.stringify({token:"fixture",port:0,providerHistory:{transcripts}}));
  const bootstrap = `
    import http from "node:http";
    const listen = http.Server.prototype.listen;
    http.Server.prototype.listen = function(port, host, callback) {
      this.once("listening", () => console.log("HTTP_FIXTURE_PORT=" + this.address().port));
      return listen.call(this, port, "127.0.0.1", callback);
    };
    await import(${JSON.stringify(pathToFileURL(path.join(tmp,"server.mjs")).href)});
  `;
  const now = Date.now();
  const quotaDir = path.join(tmp, ".cybr-remote", "provider-usage-v1");
  await fs.mkdir(quotaDir, {recursive: true});
  await fs.writeFile(path.join(quotaDir, "claude-code.json"), JSON.stringify({
    capturedAt: now, data:{rate_limits:{five_hour:{used_percentage:23,resets_at:(now+3600000)/1000}}}
  }));
  await fs.writeFile(path.join(quotaDir, "gemini.json"), JSON.stringify({
    capturedAt: now, data:{quota:[{bucket:"fixture-gemini",remainingPercent:75,resetAt:new Date(now+3600000).toISOString()}]}
  }));
  const win = process.platform === "win32";
  const stub = win ? process.execPath : path.join(tmp, "fixture-codex");
  const invocationLog = path.join(tmp, "provider-invocations.jsonl");
  await fs.writeFile(win ? path.join(tmp, "app-server") : stub, `#!${process.execPath}
const fs=require("node:fs"), readline=require("node:readline");
const log=${JSON.stringify(invocationLog)};
const rl=readline.createInterface({input:process.stdin});
rl.on("line",line=>{
  const x=JSON.parse(line);fs.appendFileSync(log, JSON.stringify(x.method)+String.fromCharCode(10));
  if(x.id===1) console.log(JSON.stringify({id:1,result:{}}));
  if(x.id===2) console.log(JSON.stringify({id:2,result:{rateLimits:{limitId:"fixture-codex",primary:{usedPercent:18,windowDurationMins:300,resetsAt:Date.now()/1000+3600}}}}));
});
`, {mode:0o700});
  const proc = spawn(process.execPath, ["--input-type=module","--eval",bootstrap], {
    cwd:tmp, env:{...process.env,HOME:tmp,USERPROFILE:tmp,CYBR_CODEX_EXE:stub,ANTIGRAVITY_LS_ADDRESS:"",ANTIGRAVITY_CSRF_TOKEN:""}, stdio:["ignore","pipe","pipe"],
  });
  t.after(async()=>{ if(proc.exitCode===null && proc.signalCode===null){const exited=once(proc,"exit");proc.kill();await exited;} await fs.rm(tmp,{force:true,recursive:true,maxRetries:4,retryDelay:100}); });
  let output = "";
  const port = await Promise.race([
    (async()=> {
      for await (const bytes of proc.stdout) {
        output+=bytes;
        const match = /HTTP_FIXTURE_PORT=(\d+)/.exec(output);
        if (match) return Number(match[1]);
      }
      throw Error("Bridge fixture exited before listen");
    })(),
    once(proc,"exit").then(()=>{throw Error("Bridge fixture exited");}),
  ]);
  const base = "http://127.0.0.1:" + port;
  const headers = {Authorization:"Bearer fixture"};
  assert.equal((await fetch(base + "/api/conversations")).status,401);
  assert.equal((await fetch(base + "/api/usage/providers")).status,401);
  await assert.rejects(fs.access(invocationLog));
  assert.equal((await (await fetch(base + "/health")).json()).authenticated,false);
  assert.equal((await (await fetch(base + "/health",{headers})).json()).authenticated,true);
  const fetchLimits = async() => {
    const resp = await fetch(base + "/api/usage/providers",{headers});
    assert.equal(resp.status,200);
    return resp.json();
  };
  const [limits, cached] = await Promise.all([fetchLimits(),fetchLimits()]);
  assert.equal(limits.version,1);
  assert.deepEqual(limits,cached);
  assert.deepEqual(limits.providers.map(p=>[p.id,p.status,p.windows[0]?.usedPercent]),[
    ["codex","ok",18],["claude-code","partial",23],["gemini","ok",25]
  ]);
  assert.deepEqual((await fs.readFile(invocationLog,"utf8")).trim().split("\n").map(JSON.parse),
    ["initialize","initialized","account/rateLimits/read"]);

  const listResponse = await fetch(base + "/api/conversations",{headers});
  const etag = listResponse.headers.get("etag");
  assert.ok(etag);
  const list = await listResponse.json();
  assert.equal((await fetch(base + "/api/conversations",{headers:{...headers,"If-None-Match":etag}})).status,304);
  assert.equal((await fetch(base + "/api/conversations",{headers:{"If-None-Match":etag}})).status,401);
  assert.deepEqual(list.providerHistoryErrors,["Antigravity history unavailable"]);
  assert.deepEqual(list.conversations.map(x=>x.provider),["codex","claude","gemini"]);
  for (const {id} of list.conversations) {
    const url = base + "/api/conversations/" + encodeURIComponent(id);
    assert.equal((await fetch(url + "/transcript")).status,401);
    const result = await (await fetch(url + "/transcript",{headers})).json();
    assert.equal(result.conversation.id,id);
    assert.equal(result.items.length,2);
    assert.equal((await fetch(url + "/message",{headers,method:"POST"})).status,405);
    assert.equal((await fetch(url,{headers,method:"DELETE"})).status,405);
    assert.equal((await fetch(url + "/file?path=anything",{headers})).status,405);
  }
  const hits = await (await fetch(base + "/api/search?q=gemini",{headers})).json();
  assert.deepEqual(hits.results.map(x=>x.provider),["gemini"]);
});
