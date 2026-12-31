"use strict";
let token = "", savedMusicUrl = "", revision = 0, speechRevision = null;
const el = id => document.getElementById(id);
let messageTimer;
const message = text => {
 clearTimeout(messageTimer);el("message").textContent=text;
 messageTimer=setTimeout(()=>{el("message").textContent="";},5000);
};
document.addEventListener("invalid",e=>{
 const label=e.target.closest("label");
 message((label?.firstChild?.textContent||"输入项")+" · "+e.target.validationMessage);
},true);
window.addEventListener("unhandledrejection",()=>message("操作未完成，请检查网络或刷新页面。"));
async function api(path, data) {
  const abort=new AbortController(),timer=setTimeout(()=>abort.abort(),20000);
  try{
  const response = await fetch(path, {signal:abort.signal,method: data === undefined ? "GET" : "POST", headers: {Authorization: "Bearer " + token, ...(data === undefined ? {} : {"Content-Type": "application/json"})}, ...(data === undefined ? {} : {body: JSON.stringify(data)})});
  const result = await response.json();
  if (!response.ok) throw new Error(result.error || "请求失败");
  return result;
  }catch(e){
    if(e.name==="AbortError")throw new Error("音箱响应超时，请刷新后确认结果。");
    if(e instanceof TypeError)throw new Error("无法连接音箱，请检查网络和管理地址。");
    throw e;
  }finally{clearTimeout(timer);}
}
function keyState(id, configured) { el(id).textContent = configured ? "已配置，不回显" : "未配置"; }
function fill(c) {
  revision = c.revision; savedMusicUrl = c.music.api_url;
  if(typeof netPrevious==="function")netPrevious(c.music.previous_url);
  el("llm-enabled").checked = c.llm.enabled;
  for (const [id, value] of Object.entries({"llm-url": c.llm.base_url, "llm-model": c.llm.model, "speech-url": c.device.backend_url, "speech-admin-url": c.device.speech_admin_url, "music-url": c.music.api_url})) el(id).value = value;
  keyState("llm-key-state", c.llm.key_configured); keyState("device-key-state", c.device.token_configured); keyState("speech-key-state", c.device.admin_key_configured); keyState("music-key-state", c.music.cookie_configured);
  for (const id of ["llm-key", "device-key", "speech-key", "music-cookie"]) el(id).value = "";
  for (const id of ["llm-clear", "speech-clear", "music-clear"]) el(id).checked = false;
  speechRevision = null; el("speech-config").hidden = true; el("speech-message").textContent = "尚未读取。小智音色请在小智控制台修改，本区仅适用于独立语音服务。";
}
async function refresh() {
  const s = await api("/api/status");
  el("status").textContent = `交互状态：${s.runtime ? s.runtime.phase : "就绪"}\n音箱应用：${s.version}\n配置版本：${s.revision}\n当前模型：${s.active_llm_model || "未配置"}\n音乐：${s.music}\n配网状态：${s.wifi_setup}\n\n${s.device_status}`;
  const last = s.last_voice;
  el("last-round").textContent = last ? `最近语音\n${new Date(last.at).toLocaleString()}\n${last.recognized || ""}\n${last.reply || ""}\n处理方式：${last.route || ""}` : "尚无语音处理记录。";
}
el("connect").onclick = async () => {
  token = el("token").value.trim(); el("token").value = ""; el("connect").disabled = true;
  try { fill(await api("/api/config")); await refresh(); el("console").hidden = false; el("login").hidden = true; message("已连接音箱本机。保存配置不会调用云端模型。"); if(typeof alarmCall==="function")alarmCall();if (typeof loadMusic === "function") loadMusic(); if(typeof loadXiaozhi === "function") loadXiaozhi(); if(typeof loadWakeReply === "function") loadWakeReply(); }
  catch (e) { token = ""; message(e.message); }
  finally { el("connect").disabled = false; }
};
el("token").onkeydown = event => { if (event.key === "Enter") el("connect").click(); };
el("refresh").onclick=async()=>{
 el("refresh").disabled=true;
 try{await refresh();await playerRefresh();await alarmCall();message("音箱状态已刷新。");}
 catch(e){message(e.message);}finally{el("refresh").disabled=false;}
};
el("reload").onclick = async () => { try { fill(await api("/api/config")); await sourceRefresh();fillProviders();await loadXiaozhi();await loadWakeReply();await alarmCall();await refresh(); message("已重新读取，未保存的编辑已清除。"); } catch (e) { message(e.message); } };
el("logout").onclick = () => { if(typeof closeMusicQr==="function")closeMusicQr();savedMusicUrl=""; if (typeof stopMusicRefresh === "function") stopMusicRefresh();stopAlarms();clearTimeout(wakeReplyTimer);clearTimeout(xiaozhiTimer);el("wr-form").reset();el("xz-form").reset();token = ""; speechRevision = null; el("config").reset();resetProviders(); el("speech-config").reset(); el("status").textContent = ""; el("last-round").textContent = ""; el("console").hidden = true; el("login").hidden = false; message("页面已锁定。"); };
el("config").onsubmit = async event => {
  event.preventDefault(); el("save").disabled = true;
  const config = {revision, llm: {enabled: el("llm-enabled").checked, base_url: el("llm-url").value, model: el("llm-model").value, api_key: el("llm-key").value, clear_key: el("llm-clear").checked}, device: {backend_url: el("speech-url").value, device_token: el("device-key").value, clear_token: false, speech_admin_url: el("speech-admin-url").value, speech_admin_key: el("speech-key").value, clear_admin_key: el("speech-clear").checked}};
  try { const saved=await api("/api/config",config);revision=saved.revision;keyState("llm-key-state",saved.llm.key_configured);keyState("device-key-state",saved.device.token_configured);keyState("speech-key-state",saved.device.admin_key_configured); for(const id of ["llm-key","device-key","speech-key"])el(id).value="";for(const id of ["llm-clear","speech-clear"])el(id).checked=false;await refresh(); message("已保存到音箱，后续请求使用新配置；未发送云端测试请求。"); }
  catch (e) { message(e.message); }
  finally { el("save").disabled = false; }
};
function fillSpeech(c) {
  speechRevision = c.revision; const t = c.tts;
  for (const [id, value] of Object.entries({"tts-provider": t.provider, "tts-speaker": t.speaker_id, "tts-speed": t.speed, "tts-url": t.base_url, "tts-model": t.model, "tts-voice": t.voice})) el(id).value = value;
  keyState("tts-key-state", t.key_configured); el("tts-key").value = ""; el("tts-clear").checked = false; el("cloud-tts").hidden = t.provider !== "openai"; el("speech-config").hidden = false;
}
el("load-speech").onclick = async () => {
  el("load-speech").disabled = true; el("speech-message").textContent = "正在从远端语音服务读取…";
  try { fillSpeech(await api("/api/speech/config")); el("speech-message").textContent = "已读取实际语音服务配置。"; }
  catch (e) { speechRevision = null; el("speech-config").hidden = true; el("speech-message").textContent = e.message; message(e.message); }
  finally { el("load-speech").disabled = false; }
};
el("tts-provider").onchange = () => { el("cloud-tts").hidden = el("tts-provider").value !== "openai"; };
el("speech-config").onsubmit = async event => {
  event.preventDefault(); if (speechRevision === null) return; el("save-speech").disabled = true;
  const config = {revision: speechRevision, tts: {provider: el("tts-provider").value, base_url: el("tts-url").value, model: el("tts-model").value, voice: el("tts-voice").value, api_key: el("tts-key").value, clear_key: el("tts-clear").checked, speaker_id: Number(el("tts-speaker").value), speed: Number(el("tts-speed").value)}};
  try { fillSpeech(await api("/api/speech/config", config)); el("speech-message").textContent = "已保存到远端语音服务，后续合成使用新配置。"; }
  catch (e) { el("speech-message").textContent = e.message; message(e.message); }
  finally { el("save-speech").disabled = false; }
};
