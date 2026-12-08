import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';

const META = {
  codex: ['codex-app-server', 'needs-managed-session'],
  'claude-code': ['claude-agent-sdk', 'needs-managed-session'],
  gemini: ['none', 'catalog-not-wired'],
  antigravity: ['antigravity-acp', 'catalog-is-session-scoped'],
};
const exactId = value => typeof value === 'string' && /^[a-zA-Z0-9][a-zA-Z0-9_.:/\[\]-]{0,191}$/.test(value)
  ? value : '';
const cleanLabel = value => typeof value === 'string'
  ? value.replace(/[\p{Cc}\p{Cf}]/gu, '').trim().slice(0, 90) : '';
const statuses = new Set(['ok','partial','unavailable','offline','unsupported','auth_required','needs-managed-session']);
function output(id, status, models = []) {
  const [source, reason] = META[id];
  const revision = models.length ? createHash('sha256').update(JSON.stringify(models)).digest('hex').slice(0, 24) : '';
  return { id, status: statuses.has(status) ? status : 'unavailable', source, reason,
    launchEnabled: false, selectionMode: models.length ? 'preference_only' : 'none', revision, models };
}
function efforts(rows) {
  if (!Array.isArray(rows)) return [];
  const values=new Map();
  for (const r of rows.slice(0, 16)) {
    const id=exactId(r?.reasoningEffort);
    if (id) values.set(id, {id,label:id});
  }
  return [...values.values()];
}
function claudeEfforts(row) {
  if (row?.supportsEffort === false || !Array.isArray(row?.supportedEffortLevels)) return [];
  const values = new Map();
  for (const level of row.supportedEffortLevels.slice(0, 16)) {
    const id = exactId(level);
    if (id) values.set(id, { id, label: id });
  }
  return [...values.values()];
}
function dedupe(rows) {
  const byId = new Map(), conflicts = new Set();
  for (const row of rows) {
    if (byId.has(row.id) && JSON.stringify(byId.get(row.id)) !== JSON.stringify(row)) conflicts.add(row.id);
    else byId.set(row.id,row);
  }
  return [...byId.values()].filter(row=>!conflicts.has(row.id));
}
export function codexModels(rows) {
  const accepted = [];
  for (const r of Array.isArray(rows) ? rows.slice(0, 128) : []) {
    const id=exactId(r?.model); // Launch identifier; catalog id can differ.
    if (!id || r?.hidden !== false && r?.hidden !== undefined) continue;
    const options=efforts(r.supportedReasoningEfforts);
    const entry = {id,label:cleanLabel(r.displayName)||id,isDefault:r.isDefault===true,efforts:options,
      defaultEffort:options.some(x=>x.id===r.defaultReasoningEffort)?r.defaultReasoningEffort:null};
    const description = cleanLabel(r?.description);
    if (description) entry.description = description;
    accepted.push(entry);
  }
  return dedupe(accepted);
}
export function claudeModels(rows) {
  const accepted = [];
  for (const r of Array.isArray(rows) ? rows.slice(0, 96) : []) {
    const id = exactId(r?.value); // Agent SDK ModelInfo selector value.
    if (!id) continue;
    const options = claudeEfforts(r);
    const defaultEffort = options.length
      ? (exactId(r?.defaultEffort) && options.some(x => x.id === r.defaultEffort)
        ? r.defaultEffort
        : (options.some(x => x.id === 'high') ? 'high' : options[0].id))
      : null;
    const entry = {
      id,
      label: cleanLabel(r.displayName) || id,
      isDefault: r.isDefault === true,
      efforts: options,
      defaultEffort,
    };
    const description = cleanLabel(r?.description);
    if (description) entry.description = description;
    accepted.push(entry);
  }
  return dedupe(accepted);
}

/** No sessions, no inputs and no prompts. Only initialize and model/list. */
export function readCodexModels({ spawnProcess = spawn, exe = process.env.CYBR_CODEX_EXE ||
  (process.platform==='win32'?'codex.exe':'codex'), timeoutMs = 2400 } = {}) {
  return new Promise(resolve=>{
    const rows=[], cursors=new Set(); let child, finished=false, state=0, buffer='', received=0;
    const timeout=setTimeout(()=>finish('offline'),Math.max(50,Math.min(8000,timeoutMs)));
    function finish(status) {
      if(finished)return;
      finished=true;
      clearTimeout(timeout);
      try {child?.kill();} catch {}
      const models=(status==='ok'||status==='partial')?codexModels(rows):[];
      resolve(output('codex',models.length?status:status==='ok'||status==='partial'?'unavailable':status,models));
    }
    const send=value=>{
      try { child.stdin.write(JSON.stringify(value)+'\n'); }
      catch { finish('offline'); }
    };
    const page=cursor=>{
      state++;
      send({jsonrpc:'2.0',id:state,method:'model/list',params:{limit:32,includeHidden:false,...(cursor?{cursor}:{})}});
    };
    try {child=spawnProcess(exe,['app-server'],{stdio:['pipe','pipe','ignore'],shell:false,windowsHide:true});}
    catch {finish('unavailable');return;}
    child.on('error',e=>finish(e.code==='ENOENT'?'unsupported':'offline'));
    child.on('close',()=>finish('offline'));
    child.stdin.on('error',()=>finish('offline'));
    child.stdout.setEncoding('utf8');
    child.stdout.on('data',chunk=>{
      received+=Buffer.byteLength(chunk);buffer+=chunk;
      if(received>262144){finish('unavailable');return;}
      let eol;
      while(!finished&&(eol=buffer.indexOf('\n'))>=0) {
        const line=buffer.slice(0,eol);buffer=buffer.slice(eol+1);
        let msg;try{msg=JSON.parse(line);}catch{continue;}
        if(msg?.id!==state || msg?.method) continue; // Do not act on requests from app-server.
        if(msg.error) {
          const code=msg.error.code, message=String(msg.error.message||'');
          finish(code===401 || /not logged in|authentication required|sign in/i.test(message)?'auth_required'
            :code===-32601?'unsupported':'unavailable');
          return;
        }
        if(!msg.result || typeof msg.result!=='object'){finish('unavailable');return;}
        if(state===1) {
          send({jsonrpc:'2.0',method:'initialized'});
          page();
          continue;
        }
        const part=msg.result.data;
        if(!Array.isArray(part) || part.length>32){finish('unavailable');return;}
        rows.push(...part);
        const cursor=msg.result.nextCursor;
        if(cursor==null){finish('ok');return;}
        if(typeof cursor!=='string'||!cursor.length||cursor.length>256||cursors.has(cursor)) {
          finish('unavailable');return;
        }
        if(state===5){finish('partial');return;} // At most four list requests.
        cursors.add(cursor);page(cursor);
      }
    });
    state=1;
    send({jsonrpc:'2.0',id:1,method:'initialize',params:{clientInfo:{name:'cybr-remote',version:'1.0.0'}}});
  });
}

/** Receives an SDK Query only from an existing app-owned, opted-in session.
 * It cannot start a CLI, write settings, change a model, or submit any prompts. */
export async function readClaudeModels(query, {timeoutMs=2400}={}) {
  if(typeof query?.supportedModels!=='function') return output('claude-code','needs-managed-session');
  let timer;
  try{
    const timeout=new Promise((_,reject)=>{timer=setTimeout(reject,Math.max(50,Math.min(timeoutMs,8000)));});
    const models=claudeModels(await Promise.race([Promise.resolve().then(()=>query.supportedModels()),timeout]));
    return output('claude-code',models.length?'ok':'unavailable',models);
  }catch{return output('claude-code','unavailable');}
  finally{clearTimeout(timer);}
}

// Wait for the existing CLI to describe available models. The input iterator never yields.
export async function readLocalClaudeModelCatalogue(executable, cwd, timeoutMs=5000) {
  if (typeof executable!=="string" || !/^(?:[a-z]:[\\/]|\/).+(?:[\\/])claude(?:\.exe)?$/i.test(executable))
    return readClaudeModels(undefined);
  const ac = new AbortController(); let release,q;
  const stopped = new Promise(resolve=>{release=resolve});
  async function* noMessages(){ await stopped; }
  try {
    const {query}=await import("@anthropic-ai/claude-agent-sdk");
    q=query({prompt:noMessages(),options:{cwd,pathToClaudeCodeExecutable:executable,abortController:ac,settingSources:[],tools:[],mcpServers:{},strictMcpConfig:true,persistSession:false,permissionMode:"plan"}});
    return await readClaudeModels(q,{timeoutMs});
  } catch {return output("claude-code","unavailable");}
  finally {release();ac.abort();try{q?.close();}catch{}}
}

function applyLaunchCapability(entry, canLaunch) {
  if (!canLaunch || !entry) return entry;
  const ready = entry.status === 'ok' || entry.status === 'partial';
  return {
    ...entry,
    launchEnabled: true,
    selectionMode: ready && entry.models?.length ? 'live_launch' : 'preference_only',
    reason: ready ? 'ready' : entry.reason,
  };
}

export function createProviderModelService({
  codex = readCodexModels,
  claude = () => readClaudeModels(),
  gemini,
  antigravity,
  launchEnabled = {},
  now = Date.now,
  ttlMs = 45_000,
} = {}) {
  const resolveProvider = async (id, fn, fallbackStatus = 'offline') => {
    try {
      const val = await Promise.resolve().then(fn);
      return applyLaunchCapability(val?.id === id ? val : output(id, fallbackStatus), Boolean(launchEnabled[id]));
    } catch {
      return applyLaunchCapability(output(id, fallbackStatus), Boolean(launchEnabled[id]));
    }
  };
  let pending, last, at;
  const service = async function modelCatalog() {
    if (pending) return pending;
    if (last && now() - at >= 0 && now() - at < ttlMs) return last;
    pending = (async () => {
      const [a, b, g, ag] = await Promise.all([
        resolveProvider('codex', codex, 'offline'),
        resolveProvider('claude-code', claude, 'offline'),
        gemini
          ? resolveProvider('gemini', gemini, 'unsupported')
          : Promise.resolve(applyLaunchCapability(output('gemini', 'unsupported'), Boolean(launchEnabled.gemini))),
        antigravity
          ? resolveProvider('antigravity', antigravity, 'unsupported')
          : Promise.resolve(applyLaunchCapability(output('antigravity', 'unsupported'), Boolean(launchEnabled.antigravity))),
      ]);
      last = { version: 1, providers: [a, b, g, ag] };
      at = now();
      return last;
    })();
    try { return await pending; } finally { pending = undefined; }
  };
  service.invalidate = () => { last = undefined; at = 0; };
  return service;
}

/** Local picker preference validation. No side effect or authorization to launch. */
export function validateModelPreference(snapshot, provider, model, effort=null, revision) {
  const p=snapshot?.providers?.find(row=>row.id===provider);
  if(!p||!['ok','partial'].includes(p.status)||!p.revision) return {ok:false,reason:'catalog-unavailable'};
  if(p.revision!==revision) return {ok:false,reason:'catalog-changed'};
  const m=p.models.find(row=>row.id===model);
  if(!m) return {ok:false,reason:'model-not-offered'};
  if(effort!==null&&!m.efforts.some(e=>e.id===effort)) return {ok:false,reason:'effort-not-offered'};
  return {ok:true,provider,model:m.id,effort,revision,appliesTo:'local-preference',launchEnabled:false};
}
