import fs from "node:fs";
import path from "node:path";
const uuid=/^[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}$/i;
const readOnly=Object.fromEntries(["Send","Stop","Fork","Rename","Archive","Delete","Approve","Upload","BrowseFiles","Git"].map(k=>["can"+k,false]));
function titleFrom(text){
 const hit=/(?:^|\s)title\s*:\s*("(?:\\.|[^"\\])*")/.exec(text);
 if(!hit)return "";
 try{return JSON.parse(hit[1]).trim().slice(0,240);}catch{return "";}
}
function boundedFile(p,max=Infinity){
 try{const s=fs.lstatSync(p);return s.isFile()&&s.size>0&&s.size<=max?s:null;}catch{return null;}
}
export function createLocalGeminiFeed({annotationsRoot,conversationsRoot,brainRoot,now=Date.now}){
 let at=-Infinity, cached=[];
 function list(){
  const t=now();if(t-at<8000)return cached;at=t;
  const out=[];
  let names;try{names=fs.readdirSync(annotationsRoot,{withFileTypes:true});}catch{return cached=[];}
  for(const item of names.slice(0,512)){
   const id=item.name.slice(0,-6);
   if(!item.isFile()||!item.name.endsWith(".pbtxt")||!uuid.test(id))continue;
   const ann=path.join(annotationsRoot,item.name);
   const db=boundedFile(path.join(conversationsRoot,id+".db"));
   const log=boundedFile(path.join(brainRoot,id,".system_generated","logs","transcript.jsonl"));
   const sig=boundedFile(ann,32768);
   if(!db||!log||!sig)continue;
   let text;try{text=fs.readFileSync(ann,"utf8");}catch{continue;}
   const title=titleFrom(text);
   if(!title||/(?:^|\s)(?:is_archived|archived)\s*:\s*true\b/.test(text))continue;
   const updated=new Date(Math.max(db.mtimeMs,log.mtimeMs,sig.mtimeMs)).toISOString();
   out.push({id,provider:"gemini",providerLabel:"Gemini (local history)",source:"desktop",
      annotations:{title,pinned:/(?:^|\s)pinned\s*:\s*true\b/.test(text),starred:/(?:^|\s)starred\s*:\s*true\b/.test(text)},
      state:{updateTime:updated,summary:"Local history · live sync unavailable"},
      capabilities:readOnly,historyFallback:true});
  }
  out.sort((a,b)=>b.state.updateTime.localeCompare(a.state.updateTime)||a.id.localeCompare(b.id));
  return cached=out;
 }
 return {list,find(id){return uuid.test(id)?list().find(row=>row.id===id):undefined;}};
}
