import test from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { PassThrough } from 'node:stream';
import { codexModels, claudeModels, readCodexModels, readClaudeModels,
  createProviderModelService, validateModelPreference } from '../provider-models.mjs';

const m = (model,label) => ({model, id:'different-catalog-key', displayName:label, hidden:false,
  supportedReasoningEfforts:[{reasoningEffort:'low'},{reasoningEffort:'high'}],defaultReasoningEffort:'low'});
function transport(callback) {
  const requests=[];
  let killed=0;
  function spawnProcess() {
    const p=new EventEmitter();
    p.stdin=new PassThrough();
    p.stdout=new PassThrough();
    p.kill=()=>{killed++;return true;};
    p.stdin.on('data',b=>{
      const request=JSON.parse(String(b));
      requests.push(request);
      queueMicrotask(()=>callback(request,(result,id=request.id)=>p.stdout.write(
        JSON.stringify({jsonrpc:'2.0',id,...result})+'\n')));
    });
    return p;
  }
  return {requests,spawnProcess,get killed(){return killed;}};
}
test('normalizes exact IDs and provider-advertised effort only; filters hidden/ambiguous',()=>{
  const rows=[m('case/A','A'), {...m('hide','B'),hidden:true},
    m('conflict','One'),m('conflict','Two'),m('bad id','Bad'), {id:'example'}];
  assert.deepEqual(codexModels(rows),[{id:'case/A',label:'A',isDefault:false,
    efforts:[{id:'low',label:'low'},{id:'high',label:'high'}],defaultEffort:'low'}]);
  assert.deepEqual(claudeModels([{value:'default',displayName:'Default'},{value:'bad\nvalue'}]),
    [{id:'default',label:'Default',isDefault:false,efforts:[],defaultEffort:null}]);
});
test('Codex discovery paginates; only availability RPCs, no turns, closes process',async()=>{
  const t=transport((req,reply)=>{
    if(req.method==='initialize') reply({result:{}});
    if(req.method==='model/list') {
      if(!req.params.cursor) reply({result:{data:[m('case/A','A')],nextCursor:'fixture-page-2'}});
      else reply({result:{data:[m('case/B','B')],nextCursor:null}});
    }
  });
  const result=await readCodexModels(t);
  assert.equal(result.status,'ok');
  assert.deepEqual(result.models.map(x=>x.id),['case/A','case/B']);
  assert.equal(result.launchEnabled,false);assert.equal(t.killed,1);
  assert.deepEqual(t.requests.map(x=>x.method),['initialize','initialized','model/list','model/list']);
  assert.equal(t.requests[2].params.includeHidden,false);
  assert.equal(t.requests[3].params.cursor,'fixture-page-2');
});
test('repeat cursor, bad capacity, and auth errors fail closed without spilling provider data',async()=>{
  for (const [page,expected] of [
    [{result:{data:[m('case/A','A')],nextCursor:'again'}},'unavailable'],
    [{result:{data:Array(33).fill(m('case/B','B'))}},'unavailable'],
    [{error:{code:401,message:'secret text'}},'auth_required'],
    [{error:{code:-32601,message:'trace'}},'unsupported'],
  ]) {
    const t=transport((req,reply)=>{
      if(req.method==='initialize') reply({result:{}});
      if(req.method==='model/list') reply(page);
    });
    const data=await readCodexModels(t);
    assert.equal(data.status,expected);
    assert.deepEqual(data.models,[]);
    assert.ok(!JSON.stringify(data).includes('secret'));
    assert.equal(t.killed,1);
  }
});
test('timeout has a short bound and no speculative launch',async()=>{
  const t=transport(()=>{});
  const result=await readCodexModels({...t,timeoutMs:50});
  assert.equal(result.status,'offline');assert.equal(t.killed,1);
  assert.deepEqual(t.requests.map(x=>x.method),['initialize']);
});
test('Claude discovery reads only supplied SDK Query; no requirement for any session to exist',async()=>{
  assert.equal((await readClaudeModels()).status,'needs-managed-session');
  let calls=0;
  const result=await readClaudeModels({supportedModels:async()=>{
    calls++;return [{value:'fixture-sdk-value',displayName:'Example SDK model'}];
  },setModel:()=>assert.fail('No live changes'),streamInput:()=>assert.fail('No prompts')});
  assert.equal(calls,1);
  assert.equal(result.models[0].id,'fixture-sdk-value');
  assert.equal(result.launchEnabled,false);
});
test('one on-demand fetch for concurrent views; fail-safe absence for unwired providers',async()=>{
  let reads=0, time=100;
  const svc=createProviderModelService({now:()=>time,ttlMs:50,
    codex:async()=>{reads++;return{id:'codex',status:'ok',models:[]};}});
  const a=await Promise.all([svc(),svc(),svc()]);
  assert.equal(reads,1);assert.equal(a[0],a[2]);
  assert.equal(a[0].providers[1].status,'needs-managed-session');
  assert.deepEqual(a[0].providers.slice(2).map(x=>[x.id,x.launchEnabled,x.models]),
    [['gemini',false,[]],['antigravity',false,[]]]);
  time+=51;await svc();assert.equal(reads,2);
});
test('selection uses exact provider/effort and catalogue revision, never starts a turn',async()=>{
  const t=transport((request,reply)=>{
    if(request.method==='initialize')reply({result:{}});
    if(request.method==='model/list')reply({result:{data:[m('case/A','A')],nextCursor:null}});
  });
  const p=await readCodexModels(t);
  const data={version:1,providers:[p]};
  assert.equal(validateModelPreference(data,'codex','case/A','high',p.revision).appliesTo,'local-preference');
  assert.equal(validateModelPreference(data,'codex','case/a',null,p.revision).reason,'model-not-offered');
  assert.equal(validateModelPreference(data,'codex','case/A','max',p.revision).reason,'effort-not-offered');
  assert.equal(validateModelPreference(data,'codex','case/A',null,'wrong').reason,'catalog-changed');
  assert.equal(validateModelPreference(data,'claude-code','case/A',null,p.revision).reason,'catalog-unavailable');
});
