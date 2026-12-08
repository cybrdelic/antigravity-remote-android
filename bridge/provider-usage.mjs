import { spawn } from 'node:child_process';
import { mkdir, open, rename, writeFile } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { existsSync } from 'node:fs';
import os from 'node:os';

export const usageDir = join(os.homedir(), '.cybr-remote', 'provider-usage-v1');
const sources = {codex:'codex-app-server', 'claude-code':'claude-statusline', gemini:'gemini-stats-manual'};
const keys = Object.keys(sources);
const safeId = s => typeof s === 'string' && /^[\w.-]{1,72}$/.test(s) ? s : null;
const pct = n => typeof n === 'number' && Number.isFinite(n) && n >= 0 && n <= 100 ? n : null;
const iso = n => Number.isFinite(n) && n > 0 && n < 8.64e15 ? new Date(n).toISOString() : null;
const mins = n => Number.isSafeInteger(n) && n > 0 ? n : null;
const empty = (id, status) => ({id,status,observedAt:null,source:null,windows:[]});
const snap = (id, windows, now, partial=false, sourceOverride=null) => windows.length
  ? {id,status:partial || windows.some(w=>w.resetAt === null) ? 'partial':'ok',observedAt:iso(now),source:sourceOverride||sources[id],windows}
  : empty(id, 'unavailable');

function sdkUtilizationPercent(info) {
  if (!info || typeof info !== 'object') return null;
  if (typeof info.utilization === 'number' && Number.isFinite(info.utilization)) {
    const u = info.utilization;
    if (u >= 0 && u <= 1) return Math.round(u * 1000) / 10;
    if (u > 1 && u <= 100) return Math.round(u * 10) / 10;
  }
  if (info.status === 'rejected') return 100;
  return null;
}

const CLAUDE_SDK_WINDOW_META = {
  five_hour: ['5-hour limit', 300],
  seven_day: ['7-day limit', 10080],
  seven_day_opus: ['7-day Opus limit', 10080],
  seven_day_sonnet: ['7-day Sonnet limit', 10080],
  seven_day_overage_included: ['7-day limit', 10080],
  overage: ['Overage limit', null],
};

function windowOf({id,label,scope,used,remaining,resetAt,windowMinutes}) {
  if (!safeId(id) || (pct(used) === null && pct(remaining) === null)) return null;
  return {id,label,scope,unit:'percent',usedPercent:pct(used) ?? (100-remaining),
    remainingPercent:pct(remaining) ?? (100-used),resetAt:iso(resetAt),windowMinutes:mins(windowMinutes)};
}

export function codexUsage(data, now=Date.now()) {
  const map = data?.rateLimitsByLimitId;
  const rows = Object.entries(map ?? {}).slice(0,32);
  // The legacy snapshot duplicates the selected entry when the map is present.
  if (!rows.length && data?.rateLimits) rows.push([data.rateLimits.limitId ?? 'subscription',data.rateLimits]);
  const windows=[];
  for (const [bucket,row] of rows) {
    if (!safeId(bucket) || bucket.length > 60) continue;
    for (const slot of ['primary','secondary']) {
      const w = row?.[slot];
      if (!w) continue;
      const duration = mins(w.windowDurationMins);
      const label = duration === 300 ? '5-hour limit' : duration === 10080 ? '7-day limit' : slot === 'primary' ? 'Primary limit' : 'Secondary limit';
      const result=windowOf({id:bucket+'.'+slot,label,scope:bucket,used:w.usedPercent,
        resetAt:typeof w.resetsAt === 'number' ? w.resetsAt * 1000 : NaN,windowMinutes:duration});
      if (result) windows.push(result);
    }
  }
  return snap('codex',windows,now);
}
function normalizeSdkRateLimitEntry(byId, rawType, info, preferred = false) {
  if (!info || typeof info !== 'object') return false;
  const safeType = typeof rawType === 'string' && safeId(rawType) ? rawType : 'five_hour';
  const [label, windowMinutes] = CLAUDE_SDK_WINDOW_META[safeType] ?? [safeType.replace(/_/g, ' '), null];
  const used = sdkUtilizationPercent(info);
  const resetAt = typeof info?.resetsAt === 'number' ? info.resetsAt * 1000 : NaN;
  const row = windowOf({
    id: safeType,
    label,
    scope: 'subscription',
    used,
    resetAt,
    windowMinutes,
  });
  if (!row) return false;
  if (!byId.has(row.id) || preferred) {
    byId.set(row.id, row);
  }
  return true;
}

export function claudeUsage(data, now=Date.now()) {
  const byId = new Map();
  for (const [id, label, windowMinutes] of [['five_hour','5-hour limit',300],['seven_day','7-day limit',10080]]) {
    const w = data?.rate_limits?.[id];
    const row = windowOf({
      id,
      label,
      scope: 'subscription',
      used: w?.used_percentage,
      resetAt: typeof w?.resets_at === 'number' ? w.resets_at * 1000 : NaN,
      windowMinutes,
    });
    if (row) byId.set(id, row);
  }
  const sdkList = Array.isArray(data?.sdk_rate_limits)
    ? data.sdk_rate_limits
    : data?.sdk_rate_limits && typeof data.sdk_rate_limits === 'object'
      ? Object.values(data.sdk_rate_limits)
      : [];
  let usedSdk = false;
  for (const info of sdkList.slice(0, 16)) {
    const hasRateLimits = Boolean(data?.rate_limits);
    if (info?.unifiedWindows && typeof info.unifiedWindows === 'object') {
      for (const [winKey, winInfo] of Object.entries(info.unifiedWindows).slice(0, 12)) {
        if (normalizeSdkRateLimitEntry(byId, winKey, winInfo, !hasRateLimits)) {
          usedSdk = true;
        }
      }
    }
    const rawType = typeof info?.rateLimitType === 'string' && safeId(info.rateLimitType)
      ? info.rateLimitType
      : 'five_hour';
    if (normalizeSdkRateLimitEntry(byId, rawType, info, false)) {
      usedSdk = true;
    }
  }
  const windows = [...byId.values()];
  const hasPrimary = byId.has('five_hour') && (byId.has('seven_day') || byId.has('seven_day_sonnet') || byId.has('seven_day_opus'));
  return snap('claude-code', windows, now, !hasPrimary, usedSdk && !data?.rate_limits ? 'claude-agent-sdk' : null);
}

export async function writeUsageCapture(id, data, dir = usageDir) {
  if (!safeId(id)) throw new Error('Invalid provider id');
  await mkdir(dir, { recursive: true });
  const target = join(dir, `${id}.json`);
  const tmp = `${target}.${process.pid}.${Date.now()}.tmp`;
  await writeFile(tmp, JSON.stringify({ capturedAt: Date.now(), data }, null, 2), 'utf8');
  await rename(tmp, target);
}

export async function readUsageCapture(id, dir = usageDir) {
  if (id === 'claude-code') return await readCapture(id, claudeUsage, dir);
  if (id === 'gemini') return await readCapture(id, geminiUsage, dir);
  throw Object.assign(new Error('Unsupported capture provider'), { code: 'ENOENT' });
}

export async function readClaudeAccountMeta(credPath = join(os.homedir(), '.claude', '.credentials.json')) {
  try {
    const f = await open(credPath, 'r');
    try {
      const buf = Buffer.alloc(16_385);
      const { bytesRead } = await f.read(buf, 0, buf.length, 0);
      if (bytesRead <= 0 || bytesRead >= buf.length) return { plan: '', tier: '' };
      const raw = JSON.parse(buf.subarray(0, bytesRead).toString('utf8'));
      const oauth = raw?.claudeAiOauth && typeof raw.claudeAiOauth === 'object' ? raw.claudeAiOauth : raw;
      const sub = typeof oauth?.subscriptionType === 'string' ? oauth.subscriptionType.trim() : '';
      const tier = typeof oauth?.rateLimitTier === 'string' ? oauth.rateLimitTier.trim() : '';
      const plan = sub
        ? (sub.toLowerCase() === 'pro' ? 'Claude Pro'
          : sub.toLowerCase().includes('max') ? 'Claude Max'
          : sub.toLowerCase().includes('team') ? 'Claude Team'
          : sub.toLowerCase().includes('enterprise') ? 'Claude Enterprise'
          : `Claude ${sub}`)
        : '';
      return { plan, tier };
    } finally { await f.close(); }
  } catch {
    return { plan: '', tier: '' };
  }
}
export function geminiUsage(data,now=Date.now()) {
  const windows=[];
  const seen=new Set();
  for (const row of Array.isArray(data?.quota) ? data.quota.slice(0,32) : []) {
    if (!safeId(row?.bucket) || seen.has(row.bucket)) continue;
    const w=windowOf({id:row.bucket,label:'Model quota',scope:row.bucket,remaining:row.remainingPercent,
      resetAt:typeof row.resetAt==='string' && /^\d{4}-\d{2}-\d{2}T.*Z$/.test(row.resetAt) ? Date.parse(row.resetAt):NaN});
    if (w) {seen.add(w.id); windows.push(w);}
  }
  return snap('gemini',windows,now);
}

export function antigravityUsage(payload, now=Date.now()) {
  const userStatus = payload?.userStatus || payload;
  const configs = Array.isArray(userStatus?.cascadeModelConfigData?.clientModelConfigs)
    ? userStatus.cascadeModelConfigData.clientModelConfigs
    : [];
  const planName = typeof userStatus?.planStatus?.planInfo?.planName === 'string'
    ? userStatus.planStatus.planInfo.planName.trim()
    : '';
  const promptCredits = userStatus?.planStatus?.availablePromptCredits;
  const flowCredits = userStatus?.planStatus?.availableFlowCredits;

  const pools = new Map();
  for (const cfg of configs.slice(0, 64)) {
    const q = cfg?.quotaInfo;
    if (!q || typeof q.remainingFraction !== 'number' || !Number.isFinite(q.remainingFraction)) continue;
    const lbl = String(cfg?.label || '');
    const isClaude = /claude|opus|sonnet|haiku|fable/i.test(lbl);
    const poolKey = isClaude ? 'antigravity_claude_pool' : 'antigravity_gemini_pool';
    const poolLabel = isClaude ? 'Antigravity Claude Pool' : 'Gemini 4 Pool';
    const remainingPct = Math.round(Math.max(0, Math.min(1, q.remainingFraction)) * 1000) / 10;
    const resetMs = typeof q.resetTime === 'string' ? Date.parse(q.resetTime) : NaN;
    const existing = pools.get(poolKey);
    // Keep lowest remaining fraction per pool so limits reflect the tightest active headroom.
    if (!existing || remainingPct < existing.remainingPercent) {
      const w = windowOf({
        id: poolKey,
        label: poolLabel,
        scope: poolKey,
        remaining: remainingPct,
        resetAt: resetMs,
      });
      if (w) pools.set(poolKey, w);
    }
  }

  const windows = [...pools.values()];
  if (!windows.length) return empty('gemini', 'unavailable');
  const res = snap('gemini', windows, now, false, 'antigravity-ls');
  if (planName) res.plan = planName.toLowerCase().startsWith('antigravity') ? planName : `Antigravity ${planName}`;
  const creditParts = [];
  if (typeof promptCredits === 'number' && Number.isFinite(promptCredits)) creditParts.push(`${promptCredits} prompt`);
  if (typeof flowCredits === 'number' && Number.isFinite(flowCredits)) creditParts.push(`${flowCredits} flow credits`);
  if (creditParts.length) res.note = `Live Antigravity quotas \u00b7 ${creditParts.join(' / ')}`;
  return res;
}

export async function antigravityRead({ lsAddress = '', csrfToken = '', resolveEnv = null, fetchFn = fetch, timeoutMs = 2500 } = {}) {
  let addr = lsAddress;
  let token = csrfToken;
  if ((!addr || !token) && typeof resolveEnv === 'function') {
    try {
      const env = resolveEnv();
      addr = env?.lsAddress || addr;
      token = env?.csrfToken || token;
    } catch {}
  }
  if (!addr || !token) return empty('gemini', 'unsupported');
  const normAddr = String(addr).replace(/^localhost:/i, '127.0.0.1:');
  const ac = new AbortController();
  const timer = setTimeout(() => ac.abort(), Math.max(400, Math.min(8000, timeoutMs)));
  try {
    const res = await fetchFn(`http://${normAddr}/exa.language_server_pb.LanguageServerService/GetUserStatus`, {
      method: 'POST',
      signal: ac.signal,
      headers: {
        'Content-Type': 'application/json',
        'Connect-Protocol-Version': '1',
        'x-antigravity-csrf-token': token,
      },
      body: '{}',
    });
    if (!res.ok) return empty('gemini', res.status === 401 ? 'auth_required' : 'offline');
    const data = await res.json();
    return antigravityUsage(data, Date.now());
  } catch {
    return empty('gemini', 'offline');
  } finally {
    clearTimeout(timer);
  }
}

async function readCapture(id,normalize,dir) {
  const f=await open(join(dir,id+'.json'),'r');
  try {
    const buf=Buffer.alloc(16_385);
    const {bytesRead}=await f.read(buf,0,buf.length,0);
    if (bytesRead>=buf.length) throw new Error('capture too large');
    const {capturedAt,data}=JSON.parse(buf.subarray(0,bytesRead).toString());
    if (!iso(capturedAt)) throw new Error('bad capture');
    return normalize(data,capturedAt);
  } finally {await f.close();}
}

export function resolveCodexExecutable(env=process.env, platform=process.platform, arch=process.arch, execPath=process.execPath) {
  if (env.CYBR_CODEX_EXE) return env.CYBR_CODEX_EXE;
  if (platform !== 'win32') return 'codex';
  const machine = arch === 'arm64' ? 'aarch64' : arch === 'x64' ? 'x86_64' : null;
  if (machine) {
    const vendor = ['@openai','codex-win32-'+arch,'vendor',machine+'-pc-windows-msvc','codex','codex.exe'];
    const npm = join(dirname(execPath),'node_modules');
    const candidates = [join(npm,'@openai','codex','node_modules',...vendor),join(npm,...vendor)];
    for (const candidate of candidates) if (existsSync(candidate)) return candidate;
  }
  return 'codex.exe';
}

export function codexRead({spawnProcess=spawn,exe=resolveCodexExecutable(),timeoutMs=3500}={}) {
  return new Promise(resolve=>{
    let child, buffer='', finished=false, initialized=false;
    const timer=setTimeout(()=>finish('offline'),timeoutMs);
    function finish(status,data) {
      if(finished)return;
      finished=true;
      clearTimeout(timer);
      child?.kill();
      resolve(status==='ok'?codexUsage(data):empty('codex',status));
    }
    try {child=spawnProcess(exe,['app-server'],{stdio:['pipe','pipe','ignore'],shell:false,windowsHide:true});}
    catch {finish('unavailable');return;}
    const send=value=>child.stdin.write(JSON.stringify(value)+'\n');
    child.on('error',e=>finish(e.code==='ENOENT'?'unsupported':'offline'));
    child.stdin.on('error',()=>finish('offline'));
    child.on('close',()=>finish('offline'));
    child.stdout.setEncoding('utf8');
    child.stdout.on('data',chunk=>{
      buffer+=chunk;
      if(buffer.length>262144){finish('unavailable');return;}
      let end;
      while(!finished && (end=buffer.indexOf('\n'))>=0) {
        let msg;
        try {msg=JSON.parse(buffer.slice(0,end));} catch {/* Ignore non-JSON stdout lines. */}
        buffer=buffer.slice(end+1);
        if(msg?.id===1 && !initialized) {
          if(msg.error){finish('unsupported');return;}
          initialized=true;
          send({jsonrpc:'2.0',method:'initialized'});
          send({jsonrpc:'2.0',id:2,method:'account/rateLimits/read'});
        } else if(msg?.id===2 && initialized) {
          if(msg.error) {
            const reason=msg.error?.data?.reason;
            const message=typeof msg.error?.message==='string' ? msg.error.message : '';
            finish(msg.error.code===401 || /^(?:not logged in|authentication required)|requires (?:chatgpt )?authentication|sign in/i.test(message)
              ? 'auth_required' : msg.error.code===-32601 || reason==='usageUnavailable' ? 'unsupported' : 'unavailable');
          } else {finish('ok',msg.result);}
        }
      }
    });
    send({jsonrpc:'2.0',id:1,method:'initialize',params:{clientInfo:{name:'cybr-remote',version:'1.0.0'}}});
  });
}

export function createUsageService({now=Date.now,dir=usageDir,loaders,intervalMs=60_000}={}) {
  const providers=loaders ?? {
    codex:()=>codexRead(),
    'claude-code':()=>readCapture('claude-code',claudeUsage,dir),
    gemini:()=>readCapture('gemini',geminiUsage,dir),
  };
  let inflight, snapshots, next=-Infinity;
  return async function usage() {
    if (!inflight && now()>=next) {
      inflight=Promise.all(keys.map(async(id,i)=>{
        let value;
        try{value=await providers[id]();}catch(e){value=empty(id,e?.code==='ENOENT'?(id==='gemini'?'unsupported':'unavailable'):'offline');}
        const previous=snapshots?.[i];
        if (value.status==='offline' && previous?.windows?.length) return {...previous,status:'stale'};
        return value;
      })).then(nextSnapshots=>{snapshots=nextSnapshots;next=now()+intervalMs;}).finally(()=>{inflight=null;});
    }
    if (inflight) await inflight;
    return {version:1,providers:snapshots.map(p=>{
      if (!p.observedAt) return p;
      const age=now()-Date.parse(p.observedAt);
      if (age < -30_000 || age > 900_000) return empty(p.id,'unavailable');
      const windows=p.windows.filter(w=>!w.resetAt || Date.parse(w.resetAt)>now());
      if (!windows.length) return empty(p.id,'unavailable');
      return {...p,status:p.status==='stale' || age>120_000?'stale':windows.length<p.windows.length?'partial':p.status,windows};
    })};
  };
}
