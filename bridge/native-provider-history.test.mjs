import test from "node:test";
import assert from "node:assert/strict";
import { NativeProviderHistory, codexStdio } from "./native-provider-history.mjs";
import { EventEmitter } from "node:events";
import { PassThrough } from "node:stream";

test("Codex lists metadata across desktop/CLI, follows cursor, and opens only issued rows",async()=>{
  const calls=[];
  const codex=async(method,args)=>{
    calls.push([method,args]);
    if(method==="thread/list") return args.cursor?{data:[{id:"thread_b"}]}:{data:[{id:"thread_a",cwd:"C:\\Secrets\\repo",preview:"PRIVATE PROMPT",path:"LOCAL FILE"}],nextCursor:"native-next"};
    if(method==="thread/read")return {thread:{id:args.threadId}};
    if(method==="thread/turns/list")return {data:[{items:[{type:"commandExecution",command:"private"},{type:"agentMessage",text:"Visible"},{type:"userMessage",content:[{type:"text",text:"Visible user"},{type:"image",url:"private:image"}]}]}]};
  };
  const h=new NativeProviderHistory({codex});
  assert.equal(await h.read("provider:native:codex:guessed"),undefined);
  const a=await h.list("codex");
  assert.equal(calls.length,1);
  assert.ok(calls[0][1].sourceKinds.includes("appServer"));
  assert.equal(calls[0][1].useStateDbOnly,true);
  assert.ok(a.nextCursor&&!JSON.stringify(a).includes("native-next"));
  assert.ok(!JSON.stringify(a).includes("Secrets")&&!JSON.stringify(a).includes("PRIVATE PROMPT"));
  await assert.rejects(h.list("codex",{cursor:a.nextCursor,archived:true}),{statusCode:400});
  const b=await h.list("codex",{cursor:a.nextCursor});
  assert.notEqual(b.rows[0].id,a.rows[0].id);
  const result=await h.read(a.rows[0].id);
  assert.deepEqual(result.items.map(x=>x.text),["Visible","Visible user"]);
  assert.deepEqual(calls.map(x=>x[0]),["thread/list","thread/list","thread/read","thread/turns/list"]);
});

test("Claude all-project prefix paging and clicked transcript paging never exposes transcript on list",async()=>{
  const sessions=Array.from({length:5},(_,i)=>({sessionId:"id"+i,summary:"secret prompt",customTitle:"My title "+i,cwd:"/home/private/project"}));
  const calls=[];
  const h=new NativeProviderHistory({claude:{
    async listSessions(options){calls.push(options);return sessions.slice(0,options.limit);},
    async getSessionMessages(id,options){calls.push({id,...options});return ["msg one","msg two","msg three"].slice(options.offset,options.offset+options.limit).map(content=>({type:"user",session_id:id,message:{content}}));}
  }});
  const a=await h.list("claude",{limit:2});
  assert.deepEqual(calls,[{limit:3}]);
  const b=await h.list("claude",{limit:2,cursor:a.nextCursor});
  assert.equal(b.rows[0].annotations.title,"My title 2");
  assert.deepEqual(calls,[{limit:3},{limit:5}]);
  assert.ok(!JSON.stringify(a).includes("secret prompt"));
  const first=await h.read(a.rows[0].id,{limit:2});
  assert.deepEqual(first.items.map(x=>x.text),["msg one","msg two"]);
  const next=await h.read(a.rows[0].id,{limit:2,cursor:first.nextCursor});
  assert.equal(next.items[0].stepIndex,2);
  assert.equal(next.items[0].text,"msg three");
});

test("simultaneous lists reuse one read; native failures preserve snapshot and redact exception text",async()=>{
  let callCount=0;
  const h=new NativeProviderHistory({codex:async()=>{callCount++;throw Error("secret C:\\paths and details");}});
  const fallback={list:async()=>({rows:[{id:"provider:codex:local"}],errors:[]})};
  const results=await Promise.all([h.mergedFirstPage(fallback),h.mergedFirstPage(fallback)]);
  assert.equal(callCount,1);
  assert.equal(results[0].rows[0].id,"provider:codex:local");
  assert.ok(!JSON.stringify(results).includes("secret"));
});

test("stdio protocol sends initialize, initialized, query; write methods rejected",async()=>{
  const messages=[];
  const rpc=codexStdio("/opt/codex",{spawnProcess:(cmd,args,opts)=>{
    assert.equal(opts.shell,false);
    assert.equal(cmd,"/opt/codex");
    assert.deepEqual(args,["app-server","--listen","stdio://"]);
    const child=new EventEmitter();
    child.stdin=new PassThrough();child.stdout=new PassThrough();child.kill=()=>{};
    child.stdin.on("data",d=>{
      const x=JSON.parse(d.toString());messages.push(x.method);
      if(!x.id)return;
      queueMicrotask(()=>child.stdout.write(JSON.stringify({id:x.id,result:x.id===1?{agent:"mock"}:{data:[]}})+"\n"));
    });
    return child;
  }});
  await assert.rejects(rpc("thread/resume",{}),/read-only/);
  assert.deepEqual(await rpc("thread/list",{}),{data:[]});
  assert.deepEqual(messages,["initialize","initialized","thread/list"]);
});
