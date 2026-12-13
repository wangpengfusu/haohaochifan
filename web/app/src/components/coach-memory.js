// @ts-check
import {openSheet} from '../lib/ui/sheet.js';
import {openConfirm} from '../lib/ui/dialog.js';
import {escapeHtml as esc} from '../lib/ui/html.js';
import {loadMemory,commitMemory} from '../lib/memory/store.js';
import {resolveMemoryDraft, canConfirmMemory} from '../lib/memory/graph.js';
import {activeMemories} from '../lib/memory/core.js';
import {t} from '../lib/i18n/index.js';

/** A confirmed, local-first editor. No model is allowed to write directly. */
export async function openCoachMemory() {
  const host=document.createElement('div');
  host.className='entry-form';
  const sheet=openSheet({title:t('settings.hub.memory'),body:host});
  let state;
  try { state=await loadMemory(); } catch { host.textContent="无法读取记忆，请关闭后重试。原数据未修改。"; return; }
  let editing=null;
  let busy=false;
  const status=(message)=>{host.querySelector('[role="status"]').textContent=message;};
  function render(message='') {
    const active=activeMemories(state,Date.now());
    const rows=state.records.filter(r=>r.status==='active');
    host.innerHTML=`<p>已确认的信息会用于相关对话。修改后开启新的上下文，旧聊天仍可回看。此处管理偏好与近期安排，不修改饮食、测量或正式目标。</p>
      <div class="btn-row"><a class="btn btn--ghost" href="#/settings?section=personal" data-nav>填写核心资料</a></div>
      <label><input type="checkbox" data-enabled ${state.enabled?'checked':''}> 在对话和选餐中引用已保存记忆</label>
      <p>关闭后不再提供这里的记忆；个人档案和业务数据仍按原教练功能引用。</p>
      ${state.enabled ? `<h3>选餐偏好</h3><div class="btn-row">
        <button type="button" class="chip" data-meal-pref>工作日晚餐喜欢汤面</button>
        <button type="button" class="chip" data-meal-pref>点面时别放香菜</button></div>` : ""}
      <h3>尝试与反馈</h3>
      <label><input type="checkbox" data-learning ${state.mealLearning?'checked':''} ${state.enabled?'':'disabled'}> 在本机比较加班晚餐的点单方式</label>
      <small>仅使用开启后确认的选餐和反馈。关闭后停止比较，再次开启重新积累。</small>
      ${state.mealTrial?'<button type="button" class="chip" data-stop-trial>停止免备注优先尝试</button>':""}
      <button type="button" class="chip" data-refresh>重新读取最新资料</button>
      <div>${rows.length?rows.map(r=>`<article class="card"><strong>${esc(r.key)}</strong><p>${esc(r.value)}</p><small>${domainLabel(r.domain)} · ${r.kind==='phase'?'近期安排':'长期偏好'} · ${r.paused?'暂停引用':r.until&&r.until<=Date.now()?'已到期':active.some(a=>a.id===r.id)?'可引用':'当前未引用'}${r.until?' · 结束于 '+esc(new Date(r.until).toLocaleString()):''}<br>来源：${esc(r.source)} · ${esc(new Date(r.updatedAt).toLocaleString())}</small><div class="btn-row"><button type="button" class="chip" data-edit="${esc(r.id)}">修改</button><button type="button" class="chip" data-pause="${esc(r.id)}">${r.paused?'恢复引用':'暂停引用'}</button><button type="button" class="chip" data-forget="${esc(r.id)}">忘记这个主题</button></div></article>`).join(''):'<p>还没有保存记忆。先告诉Luli你的饮食偏好或近期安排。</p>'}</div>
      <p>对话确认的偏好可用「以后……」更正，也可以在这里暂停或忘记。近期安排以保存时的时区为准。</p>
      <form data-editor class="entry-form card">
        <h3>${editing?'修改信息':'添加信息'}</h3>
        <label>主题<input name="key" maxlength="60" required placeholder="例如：早餐习惯" value="${esc(editing?.key??'')}" ${editing?'readonly':''}></label>
        <label>类型<select name="kind" ${editing?'disabled':''}><option value="preference" ${editing?.kind==='preference'?'selected':''}>长期偏好</option><option value="phase" ${editing?.kind==='phase'?'selected':''}>近期安排</option></select></label>
        <label>分类<select name="domain" ${editing?'disabled':''}><option value="food" ${(!editing||(editing.domain??'general')==='food')?'selected':''}>饮食</option><option value="fitness" ${editing?.domain==='fitness'?'selected':''}>运动</option><option value="routine" ${editing?.domain==='routine'?'selected':''}>作息</option><option value="general" ${editing&&(editing.domain??'general')==='general'?'selected':''}>通用</option></select></label>
        <label>内容<textarea name="value" maxlength="400" required placeholder="例如：工作日早餐希望不用开火">${esc(editing?.value??'')}</textarea></label>
        <label>安排的最后一天（近期安排必填）<input type="date" name="until" value="${editing?.until?localDay(new Date(editing.until-1)):''}"></label>
        <p>同主题的近期安排临时覆盖长期偏好；修改同主题同类型会替代原值。健康限制请在核心资料中核对，不填入普通偏好。</p>
        <div class="btn-row"><button class="btn btn--primary" type="submit">预览并确认</button>${editing?'<button class="btn btn--ghost" type="button" data-cancel>取消修改</button>':''}</div>
      </form><p role="status" aria-live="polite">${esc(message)}</p>`;
    host.querySelectorAll("[data-meal-pref]").forEach(el => el.addEventListener("click",async () => {
      const draft = {text:el.textContent,evidenceId:"settings-"+crypto.randomUUID(),openedAt:Date.now(),
        zone:Intl.DateTimeFormat().resolvedOptions().timeZone};
      const decision = resolveMemoryDraft(state,draft,draft.openedAt);
      if (!canConfirmMemory(decision)) return status(decision?.message ?? "请核对已有偏好。");
      const ok = await openConfirm({title:"确认选餐偏好",message:decision.message,confirmLabel:"确认保存",cancelLabel:"返回"});
      if (ok) await execute({action:"confirm_graph",draft,graphOutcome:decision.outcome,
        graphTargets:decision.assertion.targets,graphUntil:decision.until});
    }));
    host.querySelector('[data-learning]').addEventListener('change',event=>{
      const input = /** @type {HTMLInputElement} */ (event.target);
      void execute({action:"meal_learning", enabled:input.checked});
    });
    host.querySelector('[data-stop-trial]')?.addEventListener('click',()=>execute({action:"meal_skip",value:state.mealDecision}));
    host.querySelector('[data-refresh]').addEventListener('click',async()=>{ if(busy)return; try { state=await loadMemory(); editing=null; render('已读取最新资料，请重新填写并预览。'); } catch(error){status(error.message);/** @type {HTMLInputElement} */(host.querySelector('[data-enabled]')).checked=state.enabled;} });
    host.querySelectorAll('[data-nav]').forEach(el=>el.addEventListener('click',()=>sheet.close()));
    host.querySelector('[data-enabled]').addEventListener('change',async ev=>{
      const enabled=/** @type {HTMLInputElement} */(ev.target).checked;
      await execute({action:'enabled',enabled});
    });
    host.querySelectorAll('[data-edit]').forEach(el=>{
      const row=rows.find(record=>record.id===el.getAttribute('data-edit'));
      if(row?.assertion) { el.remove(); return; }
      el.addEventListener('click',()=>{editing=row;render();host.querySelector('[data-editor]').scrollIntoView({block:'start'});});
    });
    host.querySelector('[data-cancel]')?.addEventListener('click',()=>{editing=null;render();});
    host.querySelectorAll('[data-pause]').forEach(el=>el.addEventListener('click',async()=>{
      const row=rows.find(r=>r.id===el.getAttribute('data-pause'));
      await execute({action:'pause',id:row.id,paused:!row.paused});
    }));
    host.querySelectorAll('[data-forget]').forEach(el=>el.addEventListener('click',async()=>{
      if(busy)return;
      const id=el.getAttribute('data-forget');
      if(await openConfirm({title:'忘记这个主题？',message:'将移除该主题的长期、近期及旧版本内容，并停止向模型发送此前聊天。历史聊天仍可回看；独立档案和业务记录不会删除。',confirmLabel:'忘记',cancelLabel:'取消',danger:true})) await execute({action:'forget',id});
    }));
    host.querySelector('form').addEventListener('submit',async ev=>{
      ev.preventDefault();if(busy)return;
      const fd=new FormData(/** @type {HTMLFormElement} */(ev.target));
      const kind=editing?.kind??String(fd.get('kind'));
      const date=String(fd.get('until')??'');
      const end=date?new Date(`${date}T00:00:00`):null;
      if(end)end.setDate(end.getDate()+1);
      const domain=editing?(editing.domain??'general'):String(fd.get('domain')??'food');
      const cmd={action:'save',id:editing?.id,key:String(fd.get('key')),value:String(fd.get('value')),kind,domain,until:kind==='phase'?(end?.getTime()??null):null};
      const existing=rows.find(r=>r.key===cmd.key.trim().toLowerCase()&&r.kind===kind&&(r.domain??'general')===domain);
      const ok=await openConfirm({title:existing?'确认替代原记录':'确认保存',message:`${cmd.key}\n分类：${domainLabel(domain)}\n${existing?'原内容：'+existing.value+'\n':''}新内容：${cmd.value}\n${kind==='phase'?'适用至：'+date:'长期有效，可随时修改'}\n保存后用于后续相关对话。`,confirmLabel:'确认保存',cancelLabel:'返回修改'});
      if(ok)await execute(cmd);
    });
  }
  async function execute(command) {
    if(busy)return;
    busy=true;host.querySelectorAll('button,input,select,textarea').forEach(el=>/** @type {HTMLInputElement} */(el).disabled=true);
    try{state=await commitMemory({...command,operationId:crypto.randomUUID(),expectedRevision:state.revision});editing=null;render('已保存。后续对话将使用最新信息。');}
    catch(error){
      status(error.message);
      const toggle = /** @type {HTMLInputElement} */ (host.querySelector('[data-enabled]'));
      toggle.checked = state.enabled;
      /** @type {HTMLInputElement} */ (host.querySelector('[data-learning]')).checked = Boolean(state.mealLearning);
    }
    finally{busy=false;host.querySelectorAll('button,input,select,textarea').forEach(el=>/** @type {HTMLInputElement} */(el).disabled=false);/** @type {HTMLInputElement} */(host.querySelector('[data-learning]')).disabled=!state.enabled;if(editing)host.querySelectorAll('[name="kind"],[name="domain"]').forEach(el=>/** @type {HTMLSelectElement} */(el).disabled=true);}
  }
  render();
}
function localDay(d){return `${d.getFullYear()}-${String(d.getMonth()+1).padStart(2,'0')}-${String(d.getDate()).padStart(2,'0')}`;}
function domainLabel(domain){return ({food:'饮食',fitness:'运动',routine:'作息',general:'通用'})[domain]??'通用';}
