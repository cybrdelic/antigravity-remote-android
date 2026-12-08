// CLAUDE_RICH_V1
import { ClaudeImagePool, claudeRichItems, safeMarkdown } from "./claude-rich-history.mjs";
import { createHash, randomBytes } from "node:crypto";
import { spawn } from "node:child_process";
import path from "node:path";

const names={codex:"Codex",claude:"Claude Code"};
const clip=(s,n)=>typeof s==="string"?s.slice(0,n):"";
const hash=s=>createHash("sha256").update(s).digest("hex").slice(0,32);
const instant=(n,mult)=>Number.isFinite(n)&&Math.abs(n*mult)<=864e13?new Date(n*mult).toISOString():"";
const own=(o,k)=>Object.hasOwn(o,k);
const idOK=s=>typeof s==="string"&&/^[a-zA-Z0-9_-]{1,120}$/.test(s);
const bound=(n,d,max)=>Number.isInteger(+n)&&+n>0?Math.min(+n,max):d;
const timed=(promise,ms)=>{let timer;return Promise.race([promise,new Promise((_,err)=>{timer=setTimeout(()=>err(Error("provider timeout")),ms);})]).finally(()=>clearTimeout(timer));};
const codexReadOnly=new Set(["thread/list","thread/read","thread/turns/list","thread/items/list"]);

// No shell, model launch, auth request, subscribe, resume, database mutation, or env injection from HTTP.
export function codexStdio(executable,{timeout=6500,spawnProcess=spawn}={}) {
  if (typeof executable!=="string"||!path.isAbsolute(executable)||!path.basename(executable).match(/^codex(?:\.exe)?$/i))
    throw Error("Configure an absolute path to the Codex executable (not a .cmd wrapper).");
  return (method,params)=>new Promise((resolve,reject)=>{
    if (!codexReadOnly.has(method)) return reject(Error("Unsupported read-only method"));
    const child=spawnProcess(executable,["app-server","--listen","stdio://"],{shell:false,windowsHide:true,stdio:["pipe","pipe","ignore"]});
    let buffered=Buffer.alloc(0), total=0, stage=0, closed=false, timeoutTimer;
    const done=(err,result)=>{
      if(closed) return;
      closed=true;
      clearTimeout(timeoutTimer);
      child.stdin.destroy();
      child.kill();
      err?reject(err):resolve(result);
    };
    const send=o=>child.stdin.write(JSON.stringify(o)+"\n");
    child.stdin.on("error",()=>done(Error("Codex unavailable")));
    child.on("error",()=>done(Error("Codex unavailable")));
    child.on("close",()=>done(Error("Codex ended early")));
    timeoutTimer=setTimeout(()=>done(Error("Codex timeout")),timeout);
    child.stdout.on("data",part=>{
      if(closed) return;
      total+=part.length;
      if(total>2*1024*1024) return done(Error("Codex response exceeds 2 MiB"));
      buffered=Buffer.concat([buffered,part]);
      let idx;
      while((idx=buffered.indexOf(10))!==-1&&!closed){
        const line=buffered.subarray(0,idx);
        buffered=buffered.subarray(idx+1);
        if (!line.length) continue;
        let row;
        try { row=JSON.parse(line); } catch { return done(Error("Invalid Codex protocol")); }
        if(row?.method&&row.id!=null) return done(Error("Unexpected Codex request"));
        if (row?.id===1&&stage===0) {
          if(row.error||!row.result) return done(Error("Codex initialize failed"));
          stage=1;
          send({method:"initialized",params:{}});
          send({id:2,method,params});
        } else if(row?.id===2&&stage===1) {
          if(row.error) return done(Object.assign(Error("Codex history request failed"),{providerCode:row.error.code}));
          if(!row.result) return done(Error("Invalid Codex response"));
          return done(null,row.result);
        }
      }
    });
    send({id:1,method:"initialize",params:{clientInfo:{name:"cybrremote_history",title:"CYBR Remote history",version:"1.0.0"},capabilities:{experimentalApi:true}}});
  });
}

export async function loadClaudeDiscovery() {
  const sdk=await import("@anthropic-ai/claude-agent-sdk");
  if(typeof sdk.listSessions!=="function"||typeof sdk.getSessionMessages!=="function") throw Error("Claude SDK history APIs unavailable");
  return {listSessions:sdk.listSessions,getSessionMessages:sdk.getSessionMessages};
}

function alias(provider,cwd,raw) {
  if(!cwd||!(path.isAbsolute(cwd)||path.win32.isAbsolute(cwd))) return "";
  const c=path.win32.isAbsolute(cwd)&&(/^[a-z]:/i.test(cwd)||cwd.startsWith("\\\\"))?path.win32.resolve(cwd).toLowerCase():path.resolve(cwd);
  return "provider:"+provider+":"+hash(c+"\0"+raw);
}
function listRow(provider,r,archived) {
  const raw=provider==="codex"?r?.id:r?.sessionId;
  if(!idOK(raw)||r?.ephemeral===true) return;
  const id="provider:native:"+provider+":"+hash(raw);
  // Don't use preview, prompt, summary, project roots, git origin, or model payload in the feed.
  const preferred=provider==="codex"?r.name:r.customTitle;
  const title=(provider==="claude"?safeMarkdown(preferred,100):clip(preferred,100)).replace(/[\x00-\x1f\x7f]/g," ").trim()||names[provider]+" conversation";
  const created=provider==="codex"?instant(r.createdAt,1000):instant(r.createdAt,1);
  const updated=provider==="codex"?instant(r.updatedAt||r.createdAt,1000):instant(r.lastModified||r.createdAt,1);
  const project=typeof r.cwd==="string"&&r.cwd?hash(r.cwd):"unassigned";
  return {raw,alias:alias(provider,r.cwd,raw),row:{id,provider,providerLabel:names[provider],source:"provider_history",
    metadata:{projectId:"provider-project:"+project,createTime:created},annotations:{title,archived:Boolean(archived)},state:{summary:archived?"Archived history":"Provider history",updateTime:updated,runState:"RUN_STATE_IDLE"},
    telemetry:{statusLabel:"Read-only history",derivedState:"idle"}}};
}

function publicText(text) {
  return clip(text,4096).replace(/[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]/g,"").trim();
}
function messagesCodex(turns){
  const items=[];
  for(const turn of turns) for(const item of turn?.items||[]){
    if(item?.type==="agentMessage") {
      const text=publicText(item.text);
      if(text) items.push({kind:"assistant",text});
    } else if(item?.type==="userMessage"&&Array.isArray(item.content)) {
      const text=publicText(item.content.filter(x=>x?.type==="text").map(x=>clip(x.text,4096)).join("\n"));
      if(text) items.push({kind:"user",text});
    }
  }
  return items;
}

function withCache(map,key,val,cap){
  map.delete(key);map.set(key,val);
  if(map.size>cap)map.delete(map.keys().next().value);
}
function cursorFrom(value) {
  return typeof value==="string"&&value.length>0&&value.length<=8192?value:"";
}
export class NativeProviderHistory {
  #claudeImages = new ClaudeImagePool();
  readClaudeAttachment(id,token){return this.#claudeImages.get(id,token); }
  #codex; #claude; #clock; #entry=new Map(); #cursors=new Map(); #cache=new Map(); #busy=new Map(); #readCache=new Map(); #active=new Map();
  #claudePrefix=0; #claudeIndex=[]; #claudeExpiry=0;
  constructor({codex,claude,clock=Date.now,sdkTimeout=5000,maxClaude=2048}={}) {
    this.#codex=codex;this.#claude=claude;this.#clock=clock;this.sdkTimeout=sdkTimeout;
    this.maxClaude=bound(maxClaude,2048,10000);
  }
  #mint(flavour,owner,upstream){
    const token=randomBytes(18).toString("base64url");
    withCache(this.#cursors,token,{flavour,owner,upstream,expires:this.#clock()+30*60*1000},256);
    return token;
  }
  #open(flavour,owner,token){
    if(!token) return null;
    const c=this.#cursors.get(token);
    if(!c||c.expired||c.expires<=this.#clock()||c.flavour!==flavour||c.owner!==owner)
      throw Object.assign(Error("History cursor expired or invalid; refresh first page"),{statusCode:400});
    return c.upstream;
  }
  #single(key,fn) {
    if(this.#busy.has(key)) return this.#busy.get(key);
    const group=key.split(":")[0], inFlight=this.#active.get(group)||0;
    if(inFlight>=2) throw Object.assign(Error("Provider history is busy; try again shortly"),{statusCode:429});
    this.#active.set(group,inFlight+1);
    const task=Promise.resolve().then(fn).finally(()=>{this.#busy.delete(key);this.#active.set(group,this.#active.get(group)-1);});
    this.#busy.set(key,task);
    return task;
  }
  async list(provider,{cursor="",limit=20,archived=false}={}){
    if (!own(names,provider)) throw Object.assign(Error("Unknown history provider"),{statusCode:400});
    limit=bound(limit,20,40);
    const owner=provider+":"+Boolean(archived)+":"+limit;
    const start=this.#open("list",owner,cursor);
    const key=provider+":list:"+owner+":"+cursor;
    const cached=this.#cache.get(key);
    if(cached?.expires>this.#clock())return cached.result;
    return this.#single(key,async()=>{
      let rows=[],next=null,truncated=false,warn="";
      try{
        if(provider==="codex"&&this.#codex){
          const data=await this.#codex("thread/list",{limit,...(start?{cursor:start}:{}),archived:Boolean(archived),
            sortKey:"updated_at",sourceKinds:["cli","vscode","exec","appServer","unknown"],modelProviders:[],useStateDbOnly:true});
          if(!Array.isArray(data?.data)) throw Error("Invalid Codex list");
          rows=data.data.slice(0,limit);next=cursorFrom(data.nextCursor)||null;
          if(next===start)next=null;
        }else if(provider==="claude"&&this.#claude&&!archived){
          const offset=start??0;
          const target=Math.min(this.maxClaude+1,offset+limit+1);
          if(this.#claudeExpiry<=this.#clock()||this.#claudePrefix<target){
            const index=await timed(this.#claude.listSessions({limit:target}),this.sdkTimeout);
            if(!Array.isArray(index))throw Error("Invalid Claude list");
            this.#claudeIndex=index.slice(0,target);this.#claudePrefix=target;this.#claudeExpiry=this.#clock()+120000;
          }
          rows=this.#claudeIndex.slice(offset,Math.min(this.maxClaude,offset+limit));
          truncated=this.#claudeIndex.length>this.maxClaude&&offset+limit>=this.maxClaude;
          if(!truncated&&this.#claudeIndex.length>offset+limit)next=offset+limit;
        }
      }catch{
        warn=names[provider]+": native history unavailable. Selected snapshots may still be available.";
      }
      const mapped=rows.map(r=>listRow(provider,r,archived)).filter(Boolean);
      for(const row of mapped)withCache(this.#entry,row.row.id,{...row,provider,expires:this.#clock()+1800000},4096);
      const result={rows:mapped.map(x=>x.row),aliases:mapped.map(x=>x.alias).filter(Boolean),nextCursor:next!=null?this.#mint("list",owner,next):"",warning:warn,truncated};
      withCache(this.#cache,key,{result,expires:this.#clock()+(warn?30000:120000)},128);
      return result;
    });
  }
  async read(id,{cursor="",limit=20}={}){
    const entry=this.#entry.get(id);
    if(!entry||entry.expires<=this.#clock())return undefined;
    limit=bound(limit,20,20);
    const owner=id+":"+limit;
    const start=this.#open("read",owner,cursor);
    const key=entry.provider+":read:"+owner+":"+cursor;
    const cached=this.#readCache.get(key);
    if(cached?.expires>this.#clock())return cached.result;
    return this.#single(key,async()=>{
      let raw,next,result,media=[];
      if(entry.provider==="claude"){
        const offset=start?.offset??0;
        raw=await timed(this.#claude.getSessionMessages(entry.raw,{offset,limit:limit+1,includeSystemMessages:false}),this.sdkTimeout);
        if(!Array.isArray(raw)||raw.some(r=>r?.session_id&&r.session_id!==entry.raw))throw Error("Invalid Claude transcript");
        const rich=claudeRichItems(raw.slice(0,limit),id,this.#claudeImages);
        result=rich.items;media=rich.media;
        if(raw.length>limit)next={offset:offset+limit,index:(start?.index??0)+result.length};
      }else{
        const origin=await this.#codex("thread/read",{threadId:entry.raw,includeTurns:false});
        if(origin?.thread?.id!==entry.raw)throw Error("Invalid Codex thread");
        raw=await this.#codex("thread/turns/list",{threadId:entry.raw,limit:Math.min(2,limit),sortDirection:"asc",itemsView:"full",...(start?{cursor:start.upstream}:{})});
        if(!Array.isArray(raw?.data))throw Error("Invalid Codex transcript");
        result=messagesCodex(raw.data.slice(0,limit));
        const candidate=cursorFrom(raw.nextCursor);
        if(candidate&&candidate!==start?.upstream)next={upstream:candidate,index:(start?.index??0)+result.length};
      }
      const items=result.slice(0,160).map((item,i)=>({...item,stepIndex:(start?.index??0)+i}));
      if(next)next.index=(start?.index??0)+items.length;
      const payload={conversation:entry.row,items,media,statusLabel:"Read-only history",statusDetail:next?"More messages available":"",derivedState:"idle",
        totalSteps:(start?.index??0)+items.length,nextCursor:next?this.#mint("read",owner,next):""};
      withCache(this.#readCache,key,{result:payload,expires:this.#clock()+30000},40);
      return payload;
    });
  }
  async mergedFirstPage(legacy){
    const records=await Promise.allSettled([this.list("codex"),this.list("claude"),legacy.list()]);
    const [codex,claude,snapshots]=records.map(r=>r.status==="fulfilled"?r.value:null);
    const aliases=new Set([...(codex?.aliases||[]),...(claude?.aliases||[])]);
    return {rows:[...(codex?.rows||[]),...(claude?.rows||[]),...(snapshots?.rows||[]).filter(x=>!aliases.has(x.id))],
      errors:[codex?.warning,claude?.warning,...(snapshots?.errors||[])].filter(Boolean),
      nextCursors:{codex:codex?.nextCursor||"",claude:claude?.nextCursor||""}};
  }
}
