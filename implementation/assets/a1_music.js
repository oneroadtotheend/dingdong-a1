"use strict";
let sourceRevision=0, sourceItems=[], libraryOffset=0, libraryTotal=0, musicTimer=null, scanBusy=false;
const musicMessage = text => { el("music-message").textContent=text;message(text); };
const make = (tag,text) => { const node=document.createElement(tag); if(text!==undefined)node.textContent=text;return node; };
const button = (text,action) => { const node=make("button",text);node.type="button";node.className="secondary";node.onclick=()=>Promise.resolve().then(action).catch(e=>musicMessage(e.message));return node; };
function sourceType(){const type=el("source-type").value;el("source-path-group").hidden=type!=="local";el("source-network-group").hidden=type!=="m3u"&&type!=="json"&&type!=="qqmusic";el("source-netease-note").hidden=type!=="netease";}
function editSource(source){
 el("source-form").hidden=false;el("source-id").value=source ? source.id : "";el("source-name").value=source ? source.name : "";el("source-type").value=source ? source.type : "local";el("source-type").disabled=!!source;el("source-priority").value=source ? source.priority : 10;el("source-enabled").checked=source ? source.enabled : true;el("source-path").value=source ? source.path : "/mnt/sdcard/Music";el("source-url").value="";el("source-token").value="";el("source-clear-token").checked=false;el("source-current-url").textContent=source ? source.url+(source.url_has_query?"（查询参数已隐藏，留空保留）":"") : "";el("source-token-state").textContent=source && source.token_configured ? "已配置，不回显" : "";sourceType();el("source-form").scrollIntoView({block:"center"});
}
let orderDraft=null,orderSaving=false;
function drawSourceOrder(note=""){
 const list=el("source-order-list"),rows=document.createDocumentFragment();
 const items=orderDraft?orderDraft.map(id=>sourceItems.find(s=>s.id===id)):sourceItems;
 let preferred="";
 items.forEach((source,i)=>{
  const row=make("li"),info=make("div");
  const empty=["local","m3u","json","qqmusic"].includes(source.type)&&source.track_count===0;
  const first=source.enabled&&!empty&&!preferred;
  if(first)preferred=source.name;
  const state=make("span",!source.enabled?"停用":empty?"空库":first?"首选":"备用");
  state.className="order-state"+(first?" preferred":"");
  const rank=orderDraft?"保存后 "+(i+1)*10:"优先级 "+source.priority;
  info.append(make("strong",source.name),make("small",rank+(empty?" · 暂无歌曲，请扫描":"")));
  row.append(state,info);
  for(const step of [-1,1]){
   const dest=i+step,label=step<0?"上移":"下移";
   const move=button(label,()=>{
    if(orderSaving)return;
    const ids=items.map(s=>s.id);
    ids.splice(dest,0,ids.splice(i,1)[0]);
    orderDraft=ids.some((id,n)=>sourceItems[n].id!==id)?ids:null;
    drawSourceOrder();
    const controls=list.children[dest].querySelectorAll("button");
    const next=controls[step<0?0:1];
    (next.disabled?controls[step<0?1:0]:next).focus();
   });
   move.disabled=orderSaving||dest<0||dest>=items.length;
   move.setAttribute("aria-label",label+" "+source.name);row.append(move);
  }
  rows.append(row);
 });
 list.replaceChildren(rows);
 el("save-source-order").disabled=el("reset-source-order").disabled=orderSaving||!orderDraft;
 el("source-order-status").textContent=note||(orderDraft?"顺序尚未保存。":preferred?"":"暂无可用音乐源，请启用音乐源或扫描曲库。");
 return preferred;
}
el("reset-source-order").onclick=()=>{orderDraft=null;drawSourceOrder("已恢复上次保存的顺序。");};
el("save-source-order").onclick=async()=>{
 if(!orderDraft||orderSaving)return;
 const epoch=musicEpoch;
 orderSaving=true;drawSourceOrder("正在保存顺序…");
 let note="";
 try{
  const result=await api("/api/music/order",{revision:sourceRevision,ids:orderDraft});
  if(epoch!==musicEpoch)return;
  // Only sync priorities that the user has not edited. Leave credentials and all other fields untouched.
  let edited=false;
  for(const source of result.sources){
   const provider=Object.keys(providerIds).find(k=>providerIds[k]===source.id);
   const input=provider?el(provider+"-priority"):!el("source-form").hidden&&el("source-id").value===source.id?el("source-priority"):null;
   if(!input)continue;
   if(input.valueAsNumber===sourceItems.find(s=>s.id===source.id)?.priority)input.value=source.priority;
   else if(input.valueAsNumber!==source.priority)edited=true;
  }
  orderDraft=null;
  const first=showSources(result);
  note="顺序已保存。"+(first?"首选 "+first+"。":"暂无可用音乐源。")+(edited?"已保留单独编辑的优先级，尚未提交。":"");
 }catch(e){note="顺序保存失败，"+e.message;}
 finally{if(epoch===musicEpoch){orderSaving=false;drawSourceOrder(note);message(note);}}
};
async function sourceRefresh(){
 const epoch=musicEpoch,result=await api("/api/music/sources");
 if(epoch===musicEpoch&&result.revision>=sourceRevision)showSources(result);
}
function showSources(result){
 sourceRevision=result.revision;sourceItems=result.sources.slice().sort((a,b)=>a.priority-b.priority);
 if(orderDraft){
  const ids=sourceItems.map(s=>s.id);
  orderDraft=orderDraft.filter(id=>ids.includes(id)).concat(ids.filter(id=>!orderDraft.includes(id)));
  if(orderDraft.every((id,i)=>ids[i]===id))orderDraft=null;
 }
 const selected=el("library-source").value;el("library-source").replaceChildren(make("option","全部已启用音乐源"));el("library-source").firstChild.value="";el("source-list").replaceChildren();
 for(const source of sourceItems){
  {const option=make("option",source.name+(source.enabled?"":"（已停用）"));option.value=source.id;option.disabled=!source.enabled;el("library-source").append(option);}
  const provider=Object.keys(providerIds).find(k=>providerIds[k]===source.id);
  if(provider){
   const row=make("div");row.className="source-row";const info=make("div");
   info.append(make("strong",source.name),make("p",(source.enabled?"已启用":"已停用")+" · 优先级 "+source.priority),make("small",source.url));
   const actions=make("div");actions.className="actions";
   if(source.enabled)actions.append(button("搜索",()=>el(provider+"-browse").click()));
   actions.append(button("编辑",()=>{selectProvider(provider);el("music-sources").scrollIntoView();}));
   actions.append(button("移除源",async()=>{
    if(!confirm("要从音箱移除 "+source.name+" 的连接配置吗？"))return;
    await api("/api/music/sources",{action:"delete",revision:sourceRevision,id:source.id});await sourceRefresh();fillProviders(provider);await libraryRefresh();
   }));
   row.append(info,actions);el("source-list").append(row);continue;
  }
  const row=make("div");row.className="source-row";const detail=make("div");detail.append(make("strong",source.name),make("p",`${source.enabled?"已启用":"已停用"} · ${source.type} · ${source.track_count} 首 · 优先级 ${source.priority}`),make("small",source.path||source.url||"使用上方网易云连接设置"));const actions=make("div");actions.className="actions";if(source.enabled)actions.append(button("浏览",async()=>{el("library-source").value=source.id;el("library-query").value="";libraryOffset=0;await libraryRefresh();el("library-query").scrollIntoView({block:"center"});}));actions.append(button("编辑",()=>editSource(source)));
  if(source.type!=="netease")actions.append(button("扫描",async()=>{await api("/api/music/scan",{source_id:source.id});scanBusy=true;musicMessage("已开始扫描，原有曲库在完成前保持可用。");}));
  if(source.type!=="netease")actions.append(button("移除源",async()=>{if(!confirm("移除该音乐源？音频文件会保留。"))return;await api("/api/music/sources",{action:"delete",revision:sourceRevision,id:source.id});await sourceRefresh();await libraryRefresh();musicMessage("已移除音乐源，音频文件保留。");}));row.append(detail,actions);el("source-list").append(row);
 }
 sourceLinks();
 if(sourceItems.some(s=>s.id===selected&&s.enabled))el("library-source").value=selected;
 else if(selected)resetPreview("原音乐源已停用或移除，请重新选歌。");
 return drawSourceOrder();
}
let libraryRequest=0,results=null,playBusy=false,mixing=false,queueRead=0;
let queueRev=null,queuePending=false,queueTracks=[],playerSeq=0,musicEpoch=0;
let currentTrack="",musicClock=null,playTime=null,lyricLines=[],lyricIndex=-1,infoSeq=0;
function sourceLinks(){
 const picker=el("library-source"),links=el("provider-links");
 links.replaceChildren();
 for(const key of providerTabs){
  const id=key==="netease"?"netease":providerIds[key];
  const source=sourceItems.find(s=>s.id===id);
  if(source?.enabled)continue;
  const name=key==="netease"?"网易云音乐":providerNames[key];
  if(!source){
   const option=make("option",name+"（未配置）");
   option.value=id;option.disabled=true;picker.append(option);
  }
  links.append(button((source?"启用":"配置")+name,()=>{
   selectProvider(key);el("music-sources").scrollIntoView({block:"start"});
   if(key==="netease"&&source)el("net-order").click();
  }));
 }
}
function markPlaying(){
 for(const row of document.querySelectorAll("#music-library .track-row")){
  if(row.dataset.track===currentTrack)row.setAttribute("aria-current","true");
  else row.removeAttribute("aria-current");
 }
}
function musicRows(target,tracks,queued=false){
 const rows=document.createDocumentFragment();
 tracks.forEach((track,i)=>{
  const row=make("div");row.className="track-row";row.dataset.track=track.id;
  const detail=make("div");
  detail.append(make("strong",track.title||"未知曲目"),make("p",[track.artist,track.source_name].filter(Boolean).join(" · ")));
  const start=button("播放",()=>playMusicItem(track,queued));
  start.setAttribute("aria-label","播放 "+track.title);
  row.onclick=e=>{if(!e.target.closest("button"))start.click();};
  row.append(make("span",String(i+1).padStart(2,"0")),detail,start);
  row.firstChild.className="track-number";
  rows.append(row);
 });
 target.replaceChildren(rows);target.scrollTop=0;markPlaying();
}
function drawList(note=""){
 const rows=results===null?queueTracks:results;
 musicRows(el("queue-tracks"),rows,results===null);
 el("playlist-heading").textContent=results===null?"播放歌单":"选歌结果";
 el("queue-count").textContent=rows.length+" 首";
 el("play-all").disabled=!rows.length||mixing;
 el("play-all").textContent=results!==null&&libraryTotal>50?"播放本页":"播放全部";
 el("back-queue").hidden=results===null;
 el("library-pager").hidden=results===null||libraryTotal<=50;
 el("previous-page").disabled=libraryOffset===0;
 el("next-page").disabled=libraryOffset+50>=libraryTotal;
 el("library-count").textContent=note||(results===null?(rows.length?"点击歌名即可播放，换一批不打断当前歌曲。":"点击换一批生成歌单，或搜索歌曲。"):(rows.length?"共 "+libraryTotal+" 首 · 点击歌曲更新播放歌单":"没有找到歌曲，试试其他关键词。"));
}
function setMixing(on){
 mixing=on;
 for(const id of ["mix-library","browse-library","search-library","library-source","library-query","back-queue","next-page","previous-page"])el(id).disabled=on;
 el("play-all").disabled=on||!(results??queueTracks).length;
 if(!on){el("previous-page").disabled=libraryOffset===0;el("next-page").disabled=libraryOffset+50>=libraryTotal;}
}
async function playMusicItem(track,queued){
 if(playBusy||mixing||!track)return;
 playBusy=true;
 const epoch=musicEpoch,seq=++libraryRequest;
 try{
  const body=queued?{id:track.id,from_queue:true}:{id:track.id,queue:results.map(t=>t.id)};
  const p=await api("/api/music/play",body);
  if(epoch!==musicEpoch)return;
  if(!queued&&seq===libraryRequest){
   queueRead++;queuePending=false;queueTracks=results;results=null;queueRev=p.queue_revision;
   el("library-query").value="";libraryOffset=0;drawList();
  }
  musicMessage("已提交播放 · "+track.title);await playerRefresh();
 }catch(e){if(epoch===musicEpoch)musicMessage(e.message);}finally{playBusy=false;}
}
function resetPreview(text){
 libraryRequest++;libraryTotal=0;results=null;libraryOffset=0;
 setMixing(false);drawList(text);
}
async function libraryRefresh(mix=false){
 if(mixing||playBusy)return;
 const source=el("library-source").value,query=el("library-query").value.trim();
 if(source&&!sourceItems.some(s=>s.id===source&&s.enabled)){
  resetPreview("请先配置并启用这个音乐源。");return;
 }
 const seq=++libraryRequest;
 if(mix)setMixing(true);
 el("library-count").textContent=mix?"正在换一批…":"正在查询…";
 try{
  if(mix){
   if(queueRev===null)await refreshQueue(musicEpoch);
   if(seq!==libraryRequest)return;
   if(queueRev===null)throw new Error("无法读取播放歌单，请重试。");
   const r=await api("/api/music/mix",{source_id:source,exclude:queueTracks.slice(0,50).map(t=>t.id),replace_queue:true,revision:queueRev});
   if(seq!==libraryRequest)return;
   if(!r.tracks?.length){el("library-count").textContent=r.notice||"未找到新歌曲，原歌单已保留。";return;}
   queueRead++;queuePending=false;queueRev=r.revision;queueTracks=r.tracks;results=null;
   libraryOffset=0;el("library-query").value="";
   drawList("已换一批，共 "+r.tracks.length+" 首。"+(r.notice||""));return;
  }
  const r=await api("/api/music/library",{source_id:source,query,offset:libraryOffset,limit:50});
  if(seq!==libraryRequest)return;
  results=r.tracks.slice(0,50);libraryTotal=r.total||results.length;
  drawList(libraryTotal>50?"共 "+libraryTotal+" 首，当前 "+(libraryOffset+1)+"–"+(libraryOffset+results.length):"");
 }catch(e){
  if(seq===libraryRequest){el("library-count").textContent=e.message;musicMessage(e.message);}
 }finally{if(seq===libraryRequest)setMixing(false);}
}
const clock=ms=>{const seconds=Math.floor((ms||0)/1000);return Math.floor(seconds/60)+":"+String(seconds%60).padStart(2,"0");};
function renderLyrics(text){
 const box=el("player-lyrics");
 box.replaceChildren();box.scrollTop=0;lyricLines=[];lyricIndex=-1;
 const plain=[],offset=Number((text.match(/\[offset:([+-]?\d+)\]/i)||[])[1]||0);
 const stamp=/\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]/g;
 for(const line of text.split(/\r?\n/).slice(0,1200)){
  const content=line.replace(stamp,"").replace(/^\[[a-z]+:[^\]]*\]/i,"").trim();
  if(!content)continue;
  plain.push(content);
  for(const m of line.matchAll(stamp)){
   if(lyricLines.length>=2000)break;
   const ms=(Number(m[1])*60+Number(m[2]))*1000+Number((m[3]||"").padEnd(3,"0"))-offset;
   lyricLines.push({ms,content});
  }
 }
 const timed=lyricLines.length>0;box.classList.toggle("synced",timed);
 el("lyric-mode").textContent=timed?"跟随播放":"";
 if(timed){
  lyricLines.sort((a,b)=>a.ms-b.ms);
  for(const line of lyricLines){line.node=make("div",line.content);box.append(line.node);}
 }else if(plain.length)for(const line of plain)box.append(make("div",line));
 else box.textContent="这首歌暂无歌词";
 renderClock();
}
function renderClock(){
 if(!playTime||document.hidden)return;
 let pos=playTime.ms+(playTime.live?Math.min(3500,performance.now()-playTime.at):0);
 if(playTime.total>0)pos=Math.min(pos,playTime.total);
 el("player-elapsed").textContent=clock(pos);
 el("player-duration").textContent=playTime.total?clock(playTime.total):"–:––";
 const bar=el("player-progress");bar.max=playTime.total||1;bar.value=playTime.total?pos:0;
 let next=-1;
 while(next+1<lyricLines.length&&lyricLines[next+1].ms<=pos)next++;
 if(next===lyricIndex)return;
 if(lyricIndex>=0)lyricLines[lyricIndex].node.removeAttribute("aria-current");
 lyricIndex=next;
 if(next>=0){
  const box=el("player-lyrics"),node=lyricLines[next].node;
  node.setAttribute("aria-current","true");
  box.scrollTop=node.offsetTop-(box.clientHeight-node.offsetHeight)/2;
 }
}
async function musicInfo(id){
 const seq=++infoSeq,cover=el("player-cover"),lyrics=el("player-lyrics");
 cover.hidden=true;cover.removeAttribute("src");el("player-album").textContent="";
 el("lyric-mode").textContent="";el("lyric-retry").hidden=true;
 lyricLines=[];lyricIndex=-1;lyrics.classList.remove("synced");
 lyrics.textContent=id?"正在读取歌曲信息…":"选一首歌开始播放";
 if(!id)return;
 try{
  const data=await api("/api/music/info",{id});
  if(seq!==infoSeq||currentTrack!==id)return;
  if(data.id!==id)throw new Error("歌曲已切换");
  if(/^data:image\/(png|jpe?g|webp|gif);base64,/i.test(data.cover||"")){
   cover.onerror=()=>{cover.hidden=true;};cover.src=data.cover;cover.hidden=false;
  }
  el("player-album").textContent=data.album||"";
  renderLyrics(data.lyrics||"");
 }catch(e){if(seq===infoSeq){lyrics.textContent=e.message;el("lyric-retry").hidden=false;}}
}
el("lyric-retry").onclick=()=>musicInfo(currentTrack);
async function refreshQueue(epoch){
 const read=++queueRead;queuePending=true;
 try{
  const q=await api("/api/music/queue");
  if(epoch!==musicEpoch||read!==queueRead)return;
  queueTracks=q.tracks;queueRev=q.revision;
  if(results===null&&!mixing)drawList();
 }catch(e){if(epoch===musicEpoch&&read===queueRead)el("library-count").textContent="暂时无法读取歌单。";}
 finally{if(epoch===musicEpoch&&read===queueRead)queuePending=false;}
}
async function playerRefresh(){
 const seq=++playerSeq,p=await api("/api/music/status");
 if(seq!==playerSeq||!token)return;
 const t=p.track||{},id=t.id||"";
 el("player-title").textContent=t.title||p.title||"尚未播放";
 el("player-artist").textContent=[t.artist,t.source_name||(p.source==="cast"?"手机投送":"")].filter(Boolean).join(" · ");
 el("player-state").textContent=({idle:"待机",loading:"正在加载",playing:"播放中",paused:"已暂停",error:"播放失败，请检查音乐源或格式"})[p.state]||p.state;
 el("player-note").textContent=[p.source==="cast"?p.format+" · 缓冲 "+(p.buffer_ms/1000).toFixed(1)+" 秒 · 断流 "+p.underruns+" 次":"",p.music_note].filter(Boolean).join(" · ");
 const playing=p.state==="playing"||p.state==="loading";
 document.querySelector('[data-command="PAUSE"]').hidden=!playing;
 document.querySelector('[data-command="RESUME"]').hidden=playing;
 if(document.activeElement!==el("player-repeat"))el("player-repeat").value=p.repeat;
 if(document.activeElement!==el("player-volume")){el("player-volume").value=p.volume;el("volume-label").textContent=p.volume+" / 16";}
 playTime={ms:p.position_ms||0,total:p.duration_ms||0,at:performance.now(),live:p.state==="playing"};
 if(currentTrack!==id){currentTrack=id;markPlaying();musicInfo(id);}
 renderClock();
 if(!queuePending&&!mixing&&queueRev!==p.queue_revision)await refreshQueue(musicEpoch);
}
function stopMusicRefresh(){
 clearInterval(musicTimer);clearInterval(musicClock);musicTimer=musicClock=null;
 musicEpoch++;playerSeq++;currentTrack="";playTime=null;musicInfo("");
 queueRev=null;queuePending=false;queueTracks=[];el("queue-tracks").replaceChildren();el("queue-count").textContent="0 首";
 resetPreview("");el("library-query").value="";libraryOffset=0;
}
let musicPolling=false;
async function musicTick(){
 if(!token||musicPolling||document.hidden)return;
 const epoch=musicEpoch;
 musicPolling=true;
 try{
  await playerRefresh();
  if(epoch!==musicEpoch)return;
  const job=await api("/api/music/jobs");
  if(epoch!==musicEpoch)return;
  el("scan-state").textContent=job.state==="running"?"扫描中…":job.state==="done"?"上次扫描完成 "+job.count+" 首":job.state==="error"?job.error:"";
  if(scanBusy&&job.state!=="running"){scanBusy=false;musicMessage(el("scan-state").textContent);await sourceRefresh();if(results!==null)await libraryRefresh();}
 }catch(e){if(epoch===musicEpoch)el("player-state").textContent=e.message;}finally{musicPolling=false;}
}
async function loadMusic(){
 stopMusicRefresh();const epoch=musicEpoch;
 try{await sourceRefresh();if(epoch!==musicEpoch)return;fillProviders();await playerRefresh();}
 catch(e){if(epoch===musicEpoch)musicMessage(e.message);}
 if(epoch===musicEpoch){musicTimer=setInterval(musicTick,2500);musicClock=setInterval(renderClock,250);}
}
document.addEventListener("visibilitychange",()=>{if(token&&musicTimer&&!document.hidden)musicTick();});
el("source-type").onchange=sourceType;el("new-source").onclick=()=>editSource(null);el("cancel-source").onclick=()=>{el("source-form").hidden=true;};
el("source-form").onsubmit=async event=>{event.preventDefault();el("save-source").disabled=true;try{await api("/api/music/sources",{action:"save",revision:sourceRevision,source:{id:el("source-id").value,name:el("source-name").value,type:el("source-type").value,priority:Number(el("source-priority").value),enabled:el("source-enabled").checked,path:el("source-path").value,url:el("source-url").value,token:el("source-token").value,clear_token:el("source-clear-token").checked}});el("source-token").value="";el("source-form").hidden=true;await sourceRefresh();await libraryRefresh();musicMessage("音乐源已保存。新目录或歌单请点击扫描。");}catch(e){musicMessage(e.message);}finally{el("save-source").disabled=false;}};
for(const node of document.querySelectorAll("[data-command]"))node.onclick=async()=>{
 node.disabled=true;
 try{const state=await api("/api/music/action",{action:node.dataset.command});
 await playerRefresh();musicMessage(({paused:"已暂停",playing:"正在播放",loading:"正在加载",idle:"已停止"})[state.state]||"请检查播放状态");}
 catch(e){musicMessage(e.message);}finally{node.disabled=false;}
};
el("library-query").onkeydown=e=>{if(e.key==="Enter"){e.preventDefault();el("search-library").click();}};
el("player-volume").oninput=()=>{el("volume-label").textContent=el("player-volume").value+" / 16";};
el("player-volume").onchange=async()=>{try{await api("/api/music/action",{action:"SET_VOLUME",volume:Number(el("player-volume").value)});await playerRefresh();}catch(e){musicMessage(e.message);}};
el("play-all").onclick=()=>playMusicItem((results??queueTracks)[0],results===null);
el("back-queue").onclick=()=>{el("library-query").value="";resetPreview("");};
el("mix-library").onclick=()=>libraryRefresh(true);
el("search-library").onclick=()=>{libraryOffset=0;libraryRefresh();};
el("browse-library").onclick=()=>{el("library-query").value="";libraryOffset=0;libraryRefresh();};
el("library-source").onchange=()=>{libraryOffset=0;if(el("library-query").value.trim())libraryRefresh();else resetPreview("已选音乐源，点击换一批或搜索歌曲。");};
el("previous-page").onclick=()=>{libraryOffset=Math.max(0,libraryOffset-50);libraryRefresh();};
el("next-page").onclick=()=>{libraryOffset+=50;libraryRefresh();};
el("upload-music").onclick=async()=>{const files=Array.from(el("music-files").files||[]);if(!files.length){musicMessage("请先选择音频文件。");return;}el("upload-music").disabled=true;let source="";try{for(const file of files){if(file.size>60000000)throw new Error("单个文件不能超过60MB");musicMessage(`正在上传 ${file.name}…`);const response=await fetch("/api/music/upload",{method:"POST",headers:{Authorization:"Bearer "+token,"Content-Type":"application/octet-stream","X-Filename":encodeURIComponent(file.name)},body:file});const result=await response.json();if(!response.ok)throw new Error(result.error||"上传失败");source=result.source_id;}await sourceRefresh();await api("/api/music/scan",{source_id:source});scanBusy=true;el("music-files").value="";musicMessage("上传完成，正在扫描新文件。");}catch(e){musicMessage(e.message);}finally{el("upload-music").disabled=false;}};

el("player-repeat").onchange=async()=>{try{await api("/api/music/action",{action:"SET_REPEAT",repeat:el("player-repeat").value});await playerRefresh();}catch(e){musicMessage(e.message);}};

const providerIds = {qq:"qq-online",kugou:"kugou-online",nas:"nas-library"};
const providerNames = {qq:"QQ 音乐",kugou:"酷狗音乐",nas:"本地 NAS"};
const providerTypes = {qq:"qqapi",kugou:"kugouapi",nas:"navidrome"};
const onlineProviders = ["qq","kugou"];
const providerTabs = ["netease",...Object.keys(providerIds)];
const providerErrors = {};
function selectProvider(key){
 for(const tab of providerTabs){
  const active=key===tab, button=el("tab-"+tab);
  button.setAttribute("aria-selected",String(active));
  button.tabIndex=active?0:-1;
  el("panel-"+tab).hidden=!active;
 }
}
providerTabs.forEach((key,i)=>{
 const tab=el("tab-"+key);
 tab.onclick=()=>selectProvider(key);
 tab.onkeydown=e=>{
  const count=providerTabs.length;
  const n={ArrowLeft:(i+count-1)%count,ArrowRight:(i+1)%count,Home:0,End:count-1}[e.key];
  if(n===undefined)return;
  e.preventDefault();selectProvider(providerTabs[n]);el("tab-"+providerTabs[n]).focus();
 };
});
function resetProviders(){
 netPrevious("");
 orderDraft=null;orderSaving=false;sourceRevision=0;el("source-order-list").replaceChildren();el("source-order-status").textContent="";
 el("save-source-order").disabled=el("reset-source-order").disabled=true;
 for(const key of providerTabs){el("panel-"+key).reset();el(key+"-msg").textContent="";delete providerErrors[key];}
 el("source-form").reset();el("source-form").hidden=true;sourceItems=[];selectProvider("netease");
}
function qqLoginState(configured){
 el("qq-login-state").textContent=configured?"已保存扫码登录状态":"未保存扫码登录状态";
 el("qq-clear-login-row").hidden=!configured;
 el("qq-clear-login").checked=false;
}
function fillProviders(which){
 for(const key of Object.keys(providerIds)){
  if(which&&key!==which)continue;
  const entry=sourceItems.find(s=>s.id===providerIds[key]);
  el("panel-"+key).reset();
  el(key+"-state").textContent=entry?(entry.enabled?"已启用":"已停用"):"未配置";
  el(key+"-browse").hidden=!entry||!entry.enabled;
  el(key+"-msg").textContent="";
  delete providerErrors[key];
  keyState(key+"-key-state",entry&&(key==="nas"?entry.password_configured:entry.token_configured));
  if(key==="qq")qqLoginState(entry?.login_configured);
  if(key==="kugou"){
   el("kugou-binding").textContent=entry?.kg2lx_url?"已绑定 "+entry.kg2lx_url:"未绑定";
   el("kugou-unbind-row").hidden=!entry?.kg2lx_url;
  }
  if(!entry)continue;
  el(key+"-url").value=entry.url;
  el(key+"-enabled").checked=entry.enabled;
  el(key+"-priority").value=entry.priority;
  if(key==="nas"){el("nas-user").value=entry.username;el("nas-rate").value=entry.bitrate;}
 }
}
el("net-order").onclick=()=>{
 const src=sourceItems.find(s=>s.id==="netease");
 if(src){editSource(src);el("source-form").scrollIntoView({block:"center"});}
};
function netRoot(value){
 const raw=value.trim().replace(/\/+$/,"");
 const ip=raw.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?::\d{1,5})?(?:\/[^?#]*)?$/);
 if(!ip)return raw;
 const [a,b,c,d]=ip.slice(1).map(Number);
 const local=a===10||a===192&&b===168||a===172&&b>=16&&b<=31||a===100&&b>=64&&b<=127;
 return local&&[a,b,c,d].every(n=>n<=255)?"http://"+raw:raw;
}
let netBackup="",netSaveError="";
function netPrevious(url){
 netBackup=url||"";
 el("net-previous").hidden=!netBackup;
 el("net-previous").textContent=netBackup?"备用登录仅限 "+netBackup+"，填回原地址后可勾选恢复。":"";
 el("net-restore").checked=false;
 el("net-restore-row").hidden=!netBackup||netBackup!==savedMusicUrl;
 el("music-clear").checked=false;
 netSaveError="";el("netease-msg").textContent="";
}
el("panel-netease").addEventListener("input",e=>{
 netSaveError="";el("netease-msg").textContent="";
 if(e.target.id==="music-url"){
  el("net-restore").checked=false;
  el("net-restore-row").hidden=!netBackup||netRoot(e.target.value)!==netBackup;
 }
});
el("panel-netease").onsubmit=async e=>{
 e.preventDefault();
 const controls=e.currentTarget.querySelectorAll("input,button,textarea"),msg=el("netease-msg");
 const url=netRoot(el("music-url").value);
 netSaveError="";msg.textContent="正在保存网易云配置…";
 controls.forEach(c=>c.disabled=true);
 try{
  if(!/^https?:\/\/[^/]/.test(url))throw new Error("请填写局域网 IP 和端口，或带 https:// 的完整地址。");
  const saved=await api("/api/config",{revision,music:{api_url:url,cookie:el("music-cookie").value,clear_cookie:el("music-clear").checked,keep_previous:true,restore_previous:el("net-restore").checked}});
  revision=saved.revision;el("music-cookie").value="";el("music-clear").checked=false;
  el("music-url").value=savedMusicUrl=saved.music.api_url;keyState("music-key-state",saved.music.cookie_configured);
  netPrevious(saved.music.previous_url);
  msg.textContent="已保存 "+savedMusicUrl+"。"+(saved.music.cookie_configured?"已保存登录信息。":"现在可以扫码登录。");
  message(msg.textContent);
 }catch(err){netSaveError="保存失败，"+err.message;msg.textContent=netSaveError;message(netSaveError);}
 finally{controls.forEach(c=>c.disabled=false);}
};
function providerInput(key){
 const raw=el(key+"-url").value.trim();
 if(key==="nas")return {url:raw,username:el("nas-user").value.trim(),password:el("nas-password").value,bitrate:Number(el("nas-rate").value)};
 const fields={url:netRoot(raw),token:el(key+"-token").value.trim(),clear_token:el(key+"-clear").checked};
 if(key==="kugou"){
  fields.kg2lx_script=el("kugou-script").value.trim();
  fields.clear_kg2lx=el("kugou-unbind").checked;
 }
 if(key==="qq")fields.clear_login=el("qq-clear-login").checked;
 return fields;
}
function checkGateway(key,fields,test){
 if(!/^https?:\/\/[^/]/.test(fields.url))throw new Error("请填写局域网 IP 和端口，或带 https:// 的完整地址。");
 if(fields.token&&fields.clear_token)throw new Error("填写新口令时请取消勾选清除口令。");
 const old=sourceItems.find(s=>s.id===providerIds[key]);
 if(!old||old.url===fields.url)return;
 if(old.token_configured&&!fields.token&&!fields.clear_token)throw new Error("更换网关时请重新填写口令，或勾选清除已保存的口令。");
 if(!test&&key==="qq"&&old.login_configured&&!fields.clear_login)
  throw new Error("更换网关时，请勾选清除 QQ 音乐的扫码登录状态。保存后可重新扫码。");
}
async function updateProvider(key,test){
 const form=el("panel-"+key),msg=el(key+"-msg");
 if(!form.reportValidity())return;
 const fields=providerInput(key);
 const source={...fields,id:providerIds[key],type:providerTypes[key],name:providerNames[key],
  enabled:el(key+"-enabled").checked,priority:Number(el(key+"-priority").value)};
 const controls=form.querySelectorAll("button,input,select");
 controls.forEach(c=>c.disabled=true);
 try{
  if(key!=="nas")checkGateway(key,fields,test);
  msg.textContent=test?"正在从音箱测试连接…":"正在保存…";
  if(test){
   const result=await api("/api/music/"+key+"-test",fields);
   msg.textContent=result.kg2lx_verified?"搜索返回 "+result.count+" 首，kg2lx 播放授权验证通过。":key==="nas"?"NAS 连接和账号验证通过，尚未保存本次编辑。":"搜索接口可用，测试返回 "+result.count+" 首。播放权限请在点歌时验证。";
  }else{
   await api("/api/music/sources",{action:"save",revision:sourceRevision,source});
   await sourceRefresh();fillProviders(key);
   msg.textContent=providerNames[key]+(source.enabled?" 已保存并启用。":" 已保存，当前停用。")+el(key+"-url").value;
   if(!el("library-source").value||el("library-source").value===source.id)resetPreview("配置已更新，请重新选歌。");
  }
  message(msg.textContent);
 }catch(err){
  msg.textContent=(test?"测试失败，":"保存失败，")+err.message;
  if(!test)providerErrors[key]=msg.textContent;
  message(msg.textContent);
 }finally{controls.forEach(c=>c.disabled=false);}
}
for(const key of Object.keys(providerIds)){
 el("panel-"+key).addEventListener("input",()=>{delete providerErrors[key];el(key+"-msg").textContent="";});
 el("panel-"+key).onsubmit=e=>{e.preventDefault();updateProvider(key,false);};
 el(key+"-test").onclick=()=>updateProvider(key,true);
 el(key+"-browse").onclick=()=>{
  el("library-source").value=providerIds[key];el("library-query").value="";libraryOffset=0;libraryRequest++;
  el("previous-page").disabled=el("next-page").disabled=true;
  resetPreview("请输入歌名或歌手搜索，也可以点击换一批。");
  el("library-query").scrollIntoView({block:"center"});el("library-query").focus();
 };
}
selectProvider("netease");

// The speaker holds the QR credentials. Only a short-lived session ID is polled.
const qrDialog=el("music-qr-dialog"),qrImage=el("music-qr-image");
const qrStatus=el("music-qr-status"),qrTime=el("music-qr-time"),qrRefresh=el("music-qr-refresh");
const qrApps={netease:"网易云音乐",qq:"QQ",wechat:"微信"};
let musicQr=null;
function cancelMusicQr(session){
 if(session&&token)api("/api/music/qr",{action:"cancel",session}).catch(()=>{});
}
function finishMusicQr(text,cancel){
 const flow=musicQr;
 musicQr=null;
 if(flow){
  clearTimeout(flow.poll);clearInterval(flow.ticker);
  if(cancel)cancelMusicQr(flow.session);
 }
 qrImage.onerror=null;qrImage.hidden=true;qrImage.removeAttribute("src");
 qrStatus.textContent=text;qrTime.textContent="";qrRefresh.disabled=false;
}
function closeMusicQr(){
 finishMusicQr("",true);
 if(qrDialog.open)qrDialog.close();
}
function updateMusicQr(flow,result){
 if(flow!==musicQr)return;
 const state=result.state,net=flow.provider==="netease";
 if(state==="success"){
  if(net){
   if(result.revision!=null)revision=result.revision;
   if(netBackup===savedMusicUrl)netPrevious("");
   keyState("music-key-state",true);
  }else{
   if(result.revision!=null)sourceRevision=result.revision;
   const entry=sourceItems.find(s=>s.id===providerIds.qq);
   if(entry)entry.login_configured=true;
   qqLoginState(true);
  }
  const text=net?"网易云音乐登录成功，音箱已保存登录状态。":"QQ 音乐登录成功，音箱已保存登录状态。";
  finishMusicQr(text,false);
  el(net?"netease-msg":"qq-msg").textContent=text;
  qrRefresh.hidden=true;
  el("music-qr-close").focus();
  return;
 }
 if(state==="expired"||state==="cancelled"){
  finishMusicQr(state==="expired"?"二维码已过期，请刷新二维码。":"登录已取消，可刷新二维码重试。",false);
  return;
 }
 if(state!=="waiting"&&state!=="scanned"){
  finishMusicQr(result.message||"登录状态异常，请刷新二维码。",true);
  return;
 }
 const remaining=Number(result.expires_in);
 if(Number.isFinite(remaining))flow.deadline=Math.min(flow.deadline,Date.now()+remaining*1000);
 const text=state==="scanned"?"已扫码，请在手机上确认登录。":"请打开"+qrApps[flow.provider]+"扫一扫。";
 if(qrStatus.textContent!==text)qrStatus.textContent=text;
 if(state==="scanned")qrImage.hidden=true;
 function tick(){
  if(flow!==musicQr)return;
  const seconds=Math.ceil((flow.deadline-Date.now())/1000);
  if(seconds<=0){finishMusicQr("二维码已过期，请刷新二维码。",true);return;}
  qrTime.textContent=seconds+" 秒后过期";
 }
 if(!flow.ticker)flow.ticker=setInterval(tick,1000);
 tick();
 if(flow!==musicQr)return;
 flow.poll=setTimeout(async()=>{
  if(flow!==musicQr)return;
  try{updateMusicQr(flow,await api("/api/music/qr",{action:"check",session:flow.session}));}
  catch(err){if(flow===musicQr)finishMusicQr(err.message,true);}
 },2000);
}
async function openMusicQr(provider){
 const net=provider==="netease",msg=el(net?"netease-msg":"qq-msg");
 const input=el(net?"music-url":"qq-url"),url=netRoot(input.value);
 const saveError=net?netSaveError:providerErrors.qq;
 if(saveError){msg.textContent=saveError;message(saveError);return;}
 const saved=net?savedMusicUrl:sourceItems.find(s=>s.id===providerIds.qq)?.url;
 const dirty=net?el("music-cookie").value||el("music-clear").checked||el("net-restore").checked:el("qq-token").value||el("qq-clear").checked||el("qq-clear-login").checked;
 if(!url||!saved||url!==saved||dirty){
  msg.textContent=net?"请先保存网易云配置，再扫码登录。":"请先保存 QQ 音乐配置，再扫码登录。";
  message(msg.textContent);
  if(!url)input.focus();
  return;
 }
 finishMusicQr("正在获取二维码…",true);
 const flow={provider};
 musicQr=flow;
 msg.textContent="";
 el("music-qr-title").textContent=net?"网易云音乐扫码登录":"用"+qrApps[provider]+"登录 QQ 音乐";
 qrRefresh.onclick=()=>openMusicQr(provider);qrRefresh.hidden=false;qrRefresh.disabled=true;
 if(!qrDialog.open)qrDialog.showModal();
 try{
  const result=await api("/api/music/qr",{action:"start",provider,url,revision:net?revision:sourceRevision});
  // A slower response may arrive after the dialog closed or another session started.
  if(musicQr!==flow){cancelMusicQr(result.session);return;}
  flow.session=result.session;
  flow.deadline=Date.now()+(Number(result.expires_in)||120)*1000;
  if(result.state==="waiting"){
   if(!flow.session||!/^data:image\/(?:png|jpe?g|gif);base64,[A-Za-z0-9+/]+=*$/i.test(result.image||""))
    throw new Error("网关没有返回有效的二维码，请检查扫码接口。");
   qrImage.onerror=()=>{if(musicQr===flow)finishMusicQr("二维码加载失败，请刷新重试。",true);};
   qrImage.alt=qrApps[provider]+"登录二维码";qrImage.src=result.image;qrImage.hidden=false;
  }
  qrRefresh.disabled=false;
  updateMusicQr(flow,result);
 }catch(err){if(flow===musicQr)finishMusicQr(err.message,true);}
}
for(const provider of Object.keys(qrApps))el(provider+"-qr").onclick=()=>openMusicQr(provider);
el("music-qr-close").onclick=closeMusicQr;
qrDialog.oncancel=e=>{e.preventDefault();closeMusicQr();};
window.addEventListener("pagehide",closeMusicQr);
