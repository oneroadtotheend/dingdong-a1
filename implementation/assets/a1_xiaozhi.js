"use strict";
let xiaozhiTimer=null;
function showXiaozhi(c,fill){
 el("xz-status").textContent=(c.clock_ok===false?"音响时间尚未校准，云端证书验证可能失败。\n":"")+c.status+"\n"+(c.enabled?"当前使用小智云端语音":"当前保留原有语音链路")+"\n设备ID："+c.device_id+"\n客户端ID："+c.client_id;
 el("xz-code").textContent=c.activation_code?"当前身份的绑定码："+c.activation_code:"";
 if(fill){el("xz-ota").value=c.ota_url;el("xz-device").value=c.device_id;el("xz-enabled").checked=c.enabled;}
 el("xz-check").disabled=c.checking;el("xz-activate").disabled=c.checking;el("xz-save").disabled=c.checking;
 if(xiaozhiTimer){clearTimeout(xiaozhiTimer);xiaozhiTimer=null;}
 if(c.checking&&token)xiaozhiTimer=setTimeout(()=>loadXiaozhi(false),2000);
}
async function loadXiaozhi(fill=true){if(!token)return;try{showXiaozhi(await api("/api/xiaozhi/status"),fill);}catch(e){el("xz-status").textContent=e.message;}}
el("xz-form").onsubmit=async event=>{event.preventDefault();try{showXiaozhi(await api("/api/xiaozhi/config",{ota_url:el("xz-ota").value.trim(),device_id:el("xz-device").value.trim(),enabled:el("xz-enabled").checked}),true);message("小智接入设置已保存。");}catch(e){message(e.message);}};
for(const [id,route] of [["xz-check","check"],["xz-activate","activate"]])el(id).onclick=async()=>{try{el("xz-status").textContent="正在请求小智服务…";showXiaozhi(await api("/api/xiaozhi/"+route,{}),true);message(el("xz-status").textContent.split("\n")[0]);}catch(e){el("xz-status").textContent=e.message;}};
el("xz-refresh").onclick=async()=>{await loadXiaozhi(true);message(el("xz-status").textContent.split("\n")[0]);};

let wakeReplyTimer=null;
for(const action of ["arm","enable","local"])el("wr-xz-"+action).onclick=async()=>{try{showWakeReply(await api("/api/wake-reply/xiaozhi",{action}),true);message(el("wr-current").textContent);}catch(e){el("wr-current").textContent=e.message;}};
function showWakeReply(c,fill){el("wr-current").textContent="当前音色 · "+c.active+(c.armed?" · 等待小智只回答“我在”":"");el("wr-xz-enable").disabled=!c.xiaozhi_cached;if(fill){el("wr-url").value=c.url;el("wr-model").value=c.model;el("wr-voice").value=c.voice;el("wr-enabled").checked=c.enabled;}el("wr-status").textContent=c.status+"；缓存"+(c.cached?"已就绪":"尚未生成")+"；密钥"+(c.key_configured?"已配置":"未配置");el("wr-generate").disabled=c.busy;if(wakeReplyTimer)clearTimeout(wakeReplyTimer);if((c.busy||c.armed)&&token)wakeReplyTimer=setTimeout(()=>loadWakeReply(false),2000);}
async function loadWakeReply(fill=true){try{showWakeReply(await api("/api/wake-reply/config"),fill);}catch(e){el("wr-status").textContent=e.message;}}
el("wr-refresh").onclick=async()=>{await loadWakeReply();message(el("wr-status").textContent);};
el("wr-form").onsubmit=async e=>{e.preventDefault();try{showWakeReply(await api("/api/wake-reply/config",{url:el("wr-url").value.trim(),model:el("wr-model").value.trim(),voice:el("wr-voice").value.trim(),key:el("wr-key").value,clear_key:el("wr-clear").checked,enabled:el("wr-enabled").checked}),true);el("wr-key").value="";el("wr-clear").checked=false;}catch(e){el("wr-status").textContent=e.message;}};
el("wr-generate").onclick=async()=>{try{showWakeReply(await api("/api/wake-reply/generate",{}),false);}catch(e){el("wr-status").textContent=e.message;}};
