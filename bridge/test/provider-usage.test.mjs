import test from 'node:test';
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {codexRead,codexUsage,claudeUsage,geminiUsage,createUsageService} from '../provider-usage.mjs';
const now=1_800_000_000_000;
const resetAt=now/1000+200;
const fixture={rateLimits:{limitId:'codex',primary:{usedPercent:1}},
  rateLimitsByLimitId:{codex:{primary:{usedPercent:0,resetsAt:resetAt,windowDurationMins:300},
    secondary:{usedPercent:83,resetsAt:resetAt+600,windowDurationMins:10080}},other:{primary:{usedPercent:10}}}};
test('Codex honors account buckets, preserves true zero, separates windows, never doubles legacy bucket',()=>{
  const row=codexUsage(fixture,now);
  assert.equal(row.windows.length,3);
  assert.equal(row.windows[0].usedPercent,0);
  assert.equal(row.windows[0].remainingPercent,100);
  assert.equal(row.windows[1].windowMinutes,10080);
  assert.equal(row.status,'partial');
});
test('Claude ignores context counters, NaNs and strings and preserves a legitimate single quota window',()=>{
  assert.equal(claudeUsage({context_window:{used_percentage:67}},now).status,'unavailable');
  const usage=claudeUsage({rate_limits:{five_hour:{used_percentage:39.5,resets_at:resetAt},
    seven_day:{used_percentage:'44',resets_at:resetAt}}},now);
  assert.equal(usage.status,'partial');assert.equal(usage.windows.length,1);
  assert.equal(usage.windows[0].remainingPercent,60.5);
});
test('Gemini keeps only manually observed percentage and resets, never infers request count',()=>{
  const usage=geminiUsage({quota:[{bucket:'gemini-2.5-pro',remainingPercent:25,
      resetAt:new Date(resetAt*1000).toISOString()},{bucket:'wrong',remainingPercent:101}]},now);
  assert.equal(usage.source,'gemini-stats-manual');assert.equal(usage.windows.length,1);
  assert.equal(usage.windows[0].usedPercent,75);assert.equal(usage.windows[0].windowMinutes,null);
});
test('requests coalesce, never round unknown to zero, stale is labeled, auth/expired/future data is unavailable',async()=>{
  let t=now, calls=0, phase='ok';
  const unknown=id=>({id,status:'unsupported',observedAt:null,source:null,windows:[]});
  const service=createUsageService({now:()=>t,intervalMs:60_000,loaders:{'claude-code':()=>unknown('claude-code'),
    gemini:()=>unknown('gemini'),codex:async()=>{calls++;
      return phase==='ok'?codexUsage(fixture,now):{...unknown('codex'),status:phase};}}});
  const rows=await Promise.all(Array.from({length:100},()=>service()));
  assert.equal(calls,1);assert.equal(rows[0].providers[0].windows.length,3);
  assert.deepEqual(rows[0].providers[2].windows,[]);
  await service();assert.equal(calls,1);
  phase='offline';t+=80_000;
  assert.equal((await service()).providers[0].status,'stale');
  t+=200_000;
  assert.equal((await service()).providers[0].windows.length,2);
  t=now+901_000;
  assert.equal((await service()).providers[0].windows.length,0);
  phase='auth_required';t+=65_000;
  const auth=(await service()).providers[0];
  assert.equal(auth.status,'auth_required');assert.equal(auth.windows.length,0);
});
test('exact local Codex read-only protocol and auth-required errors',async ()=>{
  async function simulate(authError) {
    const program=`
      const r=require('node:readline').createInterface({input:process.stdin}); let step=0;
      r.on('line',line=>{const m=JSON.parse(line);const expected=['initialize','initialized','account/rateLimits/read'];
        if(m.method!==expected[step++] || m.params?.threadId) process.exit(2);
        if(m.id===1) console.log(JSON.stringify({id:1,result:{}}));
        if(m.id===2) console.log(JSON.stringify({id:2,...${JSON.stringify(authError
          ? {error:{code:401,message:'secret mock auth detail'}}
          : {result:fixture})}}));
      });`;
    return await codexRead({spawnProcess:(exe,args,opts)=>{assert.deepEqual(args,['app-server']);assert.equal(opts.shell,false);
      return spawn(process.execPath,['-e',program],opts);}});
  }
  // Fixture reset dates here are future relative to common test clocks; normalizer does not use system time for resets.
  assert.equal((await simulate(false)).windows.length,3);
  const auth=await simulate(true);
  assert.equal(auth.status,'auth_required');assert.ok(!JSON.stringify(auth).includes('secret'));
});
test('silent Codex runtime times out and never retries inside the same read',async()=>{
  let spawned=0;
  const row=await codexRead({timeoutMs:100,spawnProcess:(_exe,_args,options)=>{
    spawned++;return spawn(process.execPath,['-e','setInterval(()=>{},10000)'],options);
  }});
  assert.equal(spawned,1);assert.equal(row.status,'offline');assert.deepEqual(row.windows,[]);
});
