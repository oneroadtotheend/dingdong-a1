"use strict";
let alarmData=null, alarmTimer=null, alarmEditing=null, alarmBusy=false, alarmEpoch=0;
let alarmPreview=null,toneSaving=false,alarmRequest=0;
const toneSelect=el("alarm-tone"),toneButton=el("alarm-preview"),toneSave=el("alarm-tone-save");
function stopAlarmPreview(){
 const preview=alarmPreview;
 if(!preview)return;
 alarmPreview=null;
 clearTimeout(preview.timer);
 preview.abort.abort();
 if(preview.source){
  preview.source.onended=null;
  preview.source.disconnect();
 }
 preview.context.close().catch(()=>{});
 toneButton.textContent="试听";
}
toneButton.onclick=async()=>{
 if(alarmPreview)return stopAlarmPreview();
 if(!token||!toneSelect.value)return;
 let preview;
 try{
  const context=new (window.AudioContext||window.webkitAudioContext)();
  preview=alarmPreview={context,abort:new AbortController()};
  toneButton.textContent="取消试听";
  preview.timer=setTimeout(()=>{
   if(alarmPreview===preview){stopAlarmPreview();message("铃声加载超时，请重试。");}
  },15000);
  await context.resume();
  if(alarmPreview!==preview)return;
  const response=await fetch("/api/alarm-tone/"+encodeURIComponent(toneSelect.value),{
   headers:{Authorization:"Bearer "+token},signal:preview.abort.signal,redirect:"error",cache:"no-store"
  });
  if(!response.ok)throw new Error();
  const buffer=await context.decodeAudioData(await response.arrayBuffer());
  if(alarmPreview!==preview)return;
  clearTimeout(preview.timer);
  const sound=preview.source=context.createBufferSource();
  sound.buffer=buffer;sound.connect(context.destination);
  sound.onended=()=>{if(alarmPreview===preview)stopAlarmPreview();};
  sound.start();
  toneButton.textContent="停止试听";
 }catch(e){
  if(alarmPreview!==preview)return;
  stopAlarmPreview();
  message("暂时无法试听，请检查浏览器音频权限和音箱连接。");
 }
};
window.addEventListener("pagehide",stopAlarmPreview);
document.addEventListener("visibilitychange",()=>{if(document.hidden)stopAlarmPreview();});
function updateToneButton(){
 toneSave.disabled=toneSaving||!toneSelect.value;
 toneSelect.disabled=toneSaving;
 toneSave.textContent=toneSaving?"保存中…":"保存铃声";
 const current=alarmData?.tones?.find(t=>t.id===alarmData.tone);
 el("alarm-tone-state").textContent=current?"已保存「"+current.name+"」"+(toneSelect.value!==current.id?" · 选择未保存":""):"";
}
function renderTones(data,old){
 const tones=data.tones||[];
 el("alarm-sound").hidden=!tones.length;
 const prev=toneSelect.value;
 if(JSON.stringify(old?.tones)!==JSON.stringify(tones)){
  toneSelect.replaceChildren(...tones.map(t=>new Option(t.name,t.id)));
 }
 // Preserve a pending edit through the automatic alarm status refresh.
 toneSelect.value=prev&&old&&prev!==old.tone&&tones.some(t=>t.id===prev)?prev:data.tone;
 if(prev!==toneSelect.value||data.active)stopAlarmPreview();
 updateToneButton();
}
toneSelect.oninput=toneSelect.onchange=()=>{stopAlarmPreview();updateToneButton();};
toneSave.onclick=()=>alarmCall({action:"tone",tone:toneSelect.value},"已为所有闹钟保存铃声「"+toneSelect.selectedOptions[0].textContent+"」");
const weekdays=Array.from("一二三四五六日");
function daysText(mask){
 return ({0:"仅一次",127:"每天",31:"周一至周五",96:"周六、周日"})[mask]||
  "周"+weekdays.filter((_,i)=>mask&(1<<i)).join("、");
}
weekdays.forEach((d,i)=>{
 const check=make("input"),label=make("label");
 check.type="checkbox";check.value=String(1<<i);label.className="check";label.append(check,"周"+d);el("alarm-days").append(label);
});
function alarmEdit(item){
 alarmEditing={id:item?.id||"",revision:alarmData.revision};
 el("alarm-form").reset();el("alarm-time").value=item?.time||"07:00";
 el("alarm-label").value=item?.label||"";el("alarm-enabled").checked=item?item.enabled:true;
 const mask=item?.days||0;
 el("alarm-repeat").value=[0,127,31,96].includes(mask)?String(mask):"custom";
 for(const c of el("alarm-days").querySelectorAll("input"))c.checked=!!(Number(c.value)&mask);
 el("alarm-repeat").onchange();el("alarm-form").hidden=false;el("alarm-add").hidden=true;
 el("alarm-form").scrollIntoView({block:"center"});
}
function alarmClose(){alarmEditing=null;el("alarm-form").hidden=true;el("alarm-add").hidden=false;}
function renderAlarms(data){
 const old=alarmData;alarmData=data;
 renderTones(data,old);
 el("alarm-clock").textContent=data.clock+" · "+data.zone;
 el("alarm-add").disabled=false;
 el("alarm-ringing").hidden=!data.active;el("alarm-later").hidden=!data.later;
 el("alarm-later").firstChild.textContent=data.later?"将于 "+data.later+" 再响":"";
 el("alarm-test").disabled=!!data.test;
 if(data.test)el("alarm-result").textContent="等待音箱定时器触发，约 5 秒，不会响铃。";
 if(data.tested&&old?.test){el("alarm-result").textContent="静音自检通过，音箱定时器已触发。";message(el("alarm-result").textContent);}
 if(old?.revision===data.revision&&old?.active===data.active)return;
 const list=el("alarm-list");list.replaceChildren();
 if(!data.items.length)list.append(make("p","还没有闹钟。添加后，断网也能按时响铃。"));
 for(const a of data.items.slice().sort((a,b)=>a.time.localeCompare(b.time))){
  const row=make("div"),info=make("div"),ops=make("div");row.className="alarm-row";ops.className="actions";
  info.append(make("strong",a.time),make("span",a.label||"闹钟"),make("p",daysText(a.days)+" · "+(a.enabled?"下次 "+a.display:"已关闭")));
  ops.append(button(a.enabled?"关闭":"启用",()=>alarmCall({action:"toggle",id:a.id,enabled:!a.enabled},a.enabled?"已关闭闹钟":"已启用闹钟")),
   button("编辑",()=>alarmEdit(a)),button("删除",()=>{if(confirm("删除 "+a.time+" 的闹钟？"))return alarmCall({action:"delete",id:a.id},"闹钟已删除");}));
  row.append(info,ops);list.append(row);
 }
}
function stopAlarms(){
 stopAlarmPreview();toneSelect.replaceChildren();el("alarm-sound").hidden=true;
 alarmEpoch++;clearTimeout(alarmTimer);alarmBusy=false;alarmData=null;alarmClose();el("alarm-list").replaceChildren();el("alarm-result").textContent="";
 toneSaving=false;updateToneButton();
}
async function alarmCall(data,success){
 if(!token)return;
 if(alarmBusy){if(data||success)message("正在保存闹钟，请稍后重试。");return;}
 // A user action supersedes any in-flight polling GET. Ignore its late result.
 const epoch=alarmEpoch,request=++alarmRequest;
 const current=()=>epoch===alarmEpoch&&request===alarmRequest;
 clearTimeout(alarmTimer);alarmBusy=!!data;toneSaving=data?.action==="tone";updateToneButton();
 try{
  const result=await api("/api/alarms",data?{revision:alarmData?.revision,...data}:undefined);
  if(!current())return;
  if(result.revision<alarmData?.revision)return;
  if(toneSaving&&result.tone!==data.tone)throw new Error("铃声未保存，请刷新闹钟后重试。");
  if(toneSaving&&alarmEditing?.revision===alarmData.revision)alarmEditing.revision=result.revision;
  renderAlarms(result);
  if(data?.action==="save")alarmClose();
  if(success){el("alarm-result").textContent=success;message(success);}
 }catch(e){if(current()){el("alarm-result").textContent=e.message;if(data||success)message(e.message);}}
 finally{if(current()){alarmBusy=false;toneSaving=false;updateToneButton();alarmTimer=setTimeout(()=>alarmCall(),alarmData?.test||alarmData?.active?1200:6000);}}
}
el("alarm-add").disabled=true;
el("alarm-add").onclick=()=>alarmEdit(null);
el("alarm-refresh").onclick=()=>alarmCall(null,"已刷新闹钟");
el("alarm-cancel").onclick=alarmClose;
el("alarm-repeat").onchange=()=>{el("alarm-days").hidden=el("alarm-repeat").value!=="custom";};
el("alarm-form").onsubmit=e=>{
 e.preventDefault();let mask=el("alarm-repeat").value;
 if(mask==="custom"){
  mask=Array.from(el("alarm-days").querySelectorAll(":checked")).reduce((a,c)=>a|Number(c.value),0);
  if(!mask){message("请至少选择一天");return;}
 }
 alarmCall({...alarmEditing,action:"save",time:el("alarm-time").value,days:Number(mask),label:el("alarm-label").value.trim(),enabled:el("alarm-enabled").checked},"闹钟已保存");
};
el("alarm-stop").onclick=()=>alarmCall({action:"stop"},"已停止响铃");
el("alarm-snooze").onclick=()=>alarmCall({action:"snooze"},"5 分钟后再响");
el("alarm-cancel-later").onclick=()=>alarmCall({action:"cancelLater"},"已取消贪睡");
el("alarm-test").onclick=()=>alarmCall({action:"test"});
