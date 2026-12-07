// @ts-check
import './food-companion.js';
import { updateFoodCompanion, clearCompanion } from '../lib/ai/food-companion.js';
import { bodyFacts } from "../lib/coach-guide.js";
import { bailianKey, connectCoachKey } from "./coach-connection.js";
import { confirmDetails, validateDetails, validatePlan, savePlanDraft, confirmPlan } from "../lib/coach-plan.js";
import { loadMemory } from "../lib/memory/store.js";
import { activeMemories, contextKey, memoryPrompt } from "../lib/memory/core.js";
import { captureRerender } from "../lib/ui/rerender.js";
import { runCoachTurn, applyProposal } from "../lib/ai/coach.js";
import { listConfiguredProviders, loadProviderKey } from "../lib/ai/key-storage.js";
import { fileToJpegBase64 } from "../lib/ai/image.js";
import { chat, prefs, profile } from "../lib/db.js";
import { openConfirm } from "../lib/ui/dialog.js";
import { createSpeechCapture } from "../lib/speech.js";
import { resolveProviderModel } from "../lib/ai/providers.js";
import { escapeHtml } from "../lib/ui/html.js";
import { t, formatNumber, getActiveLocale } from "../lib/i18n/index.js";
import { energyQuantity, energyUnitFromPrefs, energyUnitLabel } from "../lib/energy-format.js";

const CAMERA_ICON = `<svg viewBox="0 0 24 24" aria-hidden="true"><path fill="currentColor" d="M12 12.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5zM4 5h3.2l1.4-1.8c.2-.3.5-.4.8-.4h5.2c.3 0 .6.1.8.4L16.8 5H20c1.1 0 2 .9 2 2v12c0 1.1-.9 2-2 2H4c-1.1 0-2-.9-2-2V7c0-1.1.9-2 2-2zm8 13c2.8 0 5-2.2 5-5s-2.2-5-5-5-5 2.2-5 5 2.2 5 5 5z"/></svg>`;
const MIC_ICON = `<svg viewBox="0 0 24 24" aria-hidden="true"><path fill="currentColor" d="M12 14c1.66 0 3-1.34 3-3V5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3zm5-3c0 2.76-2.24 5-5 5s-5-2.24-5-5H5c0 3.53 2.61 6.43 6 6.92V21h2v-3.08c3.39-.49 6-3.39 6-6.92h-2z"/></svg>`;

export class CoachView extends HTMLElement {
  async connectedCallback() {
    this.history = await chat.load();
    this.sending = false;
    this.pendingProposals = [];
    this.providers = await listConfiguredProviders();
    this._energyUnit = energyUnitFromPrefs(await prefs.load());
    const appPrefs = await prefs.load();
    if (appPrefs.primaryAiProvider && this.providers.includes(/** @type {any} */ (appPrefs.primaryAiProvider))) {
      this.activeProvider = /** @type {any} */ (appPrefs.primaryAiProvider);
    } else {
      this.activeProvider = this.providers[0] ?? null;
    }
    this.planDraft = appPrefs.coachPlanDraft ?? null;
    this.guide = appPrefs.coachGuide ?? { stage: "profile" };
    this.fullProfile = await profile.load();
    this.hasPlan = Boolean(appPrefs.fitnessPlan);
    if (appPrefs.aiFeaturesEnabled === false) this.activeProvider = null;
    if (!this.isConnected) return;
    this.connection = new AbortController();
    this._memoryChanged = () => { this.memorySources = []; this.pendingProposals = []; if (!this.sending) this.render(); };
    window.addEventListener("coach-memory-changed", this._memoryChanged);
    this.render();
  }

  disconnectedCallback() { this.connection?.abort(); window.removeEventListener("coach-memory-changed", this._memoryChanged); }

  async persist() {
    const slim = this.history
      .filter((m) => m.role === "user" || m.role === "assistant")
      .map((m) => ({
        role: m.role,
        text: m.text || "",
        toolCalls: m.toolCalls,
        toolResults: m.toolResults,
        memoryContextKey: m.memoryContextKey,
      }))
      .slice(-40);
    await chat.save(slim);
  }

  render() {
    const rr = captureRerender(this);
    const stage = this.guide.stage === "profile" && this.fullProfile ? "plan" : this.guide.stage;
    const askDetails = this.activeProvider && stage === "profile" && !this.pendingProposals.some(p => p.name === "propose_profile_details");
    const askPlan = this.activeProvider && stage === "plan" && !this.hasPlan && !this.planDraft;
    if (!this.activeProvider) {
      this.innerHTML = `<food-companion></food-companion>
        <div class="coach-log">${this.history.filter(m => m.text).map(renderBubble).join("")}
          ${renderBubble({role:"assistant",text:"把你的百炼 Key 发给我吧。"})}</div>
        <form class="coach-input" id="coach-form">
          <input id="coach-text" type="password" aria-label="百炼 Key" placeholder="百炼 Key" autocomplete="off" spellcheck="false" ${this.sending?"disabled":""}>
          <button class="btn btn--primary" type="submit" ${this.sending?"disabled":""}>发送</button>
        </form><p id="coach-status" role="status">${escapeHtml(this.notice ?? "")}</p>`;
      this.querySelector("#coach-form").addEventListener("submit", ev => this.onSend(ev));
      return;
    }
    this.innerHTML = `
      <div style="display:flex;justify-content:space-between;align-items:center;gap:0.5rem;margin-bottom:0.5rem;">
        <food-companion></food-companion>
        <button type="button" class="chip" data-clear-chat ${this.sending?"disabled":""}>${t("coach.clear_chat")}</button>
      </div>
      <div class="coach-log" id="coach-log">
        ${this.history.filter(m => m.text).map(renderBubble).join("")}
        ${askDetails ? `${renderBubble({role:"assistant",text:"要告诉我一点你的身体信息吗？也可以跳过。"})}
          <form class="card entry-form" data-body>
            <label>体重（kg）<input type="number" name="weightKg" min="20" max="500" step="any" value="${this.guide.weightKg ?? ""}"></label>
            <label>身高（cm）<input type="number" name="heightCm" min="50" max="260" step="any" value="${this.guide.heightCm ?? ""}"></label>
            <label>体脂率（%）<input type="number" name="fatPercent" min="3" max="65" step="any" value="${this.guide.fatPercent ?? ""}"></label>
            <div class="btn-row"><button class="btn btn--primary">保存</button><button class="btn btn--ghost" type="button" data-skip>跳过</button></div>
          </form>` : ""}
        ${askPlan ? `${renderBubble({role:"assistant",text:"要一起制定健身计划吗？"})}
          <div class="btn-row"><button class="btn btn--primary" data-plan>制定计划</button><button class="btn btn--ghost" data-chat>先聊聊</button></div>` : ""}
        ${!askDetails && !askPlan && !this.history.length ? renderBubble({role:"assistant",text:"今天想聊点什么？"}) : ""}
        ${this.planDraft ? renderPlanDraft(this.planDraft, this.editingPlan, this.sending) : ""}
        ${this.pendingProposals.map((p, i) => renderProposalCard(p, i, this._energyUnit)).join("")}
      </div>
      <form class="coach-input" id="coach-form">
        <label class="btn btn--ghost coach-photo-btn" title="${t("coach.attach_photo")}" aria-label="${t("coach.attach_photo")}">
          ${CAMERA_ICON}<input type="file" accept="image/*" id="coach-photo" style="display:none;" />
        </label>
        ${
          createSpeechCapture().supported
            ? `<button type="button" class="btn btn--ghost coach-photo-btn" data-voice title="${t("coach.voice")}" aria-label="${t("coach.voice_input")}">${MIC_ICON}</button>`
            : ""
        }
        <input type="text" id="coach-text" placeholder="${t("coach.ask_placeholder")}" autocomplete="off" />
        <button type="submit" class="btn btn--primary" ${this.sending?"disabled":""}>${this.sending?t("coach.thinking"):t("coach.send")}</button>
      </form>
      <p id="coach-status" role="status" aria-live="polite" style="color:var(--muted);font-size:0.8rem;margin-top:0.4rem;"></p>
    `;

    this.querySelector("[data-body]")?.addEventListener("submit", ev => {
      ev.preventDefault();
      const fields = new FormData(/** @type {HTMLFormElement} */ (ev.target));
      const details = Object.fromEntries(Array.from(fields, ([k,v]) => [k, v === "" ? null : Number(v)]));
      if (!bodyFacts(details)) { this.querySelector("#coach-status").textContent = "可以填写一项，或点跳过。"; return; }
      this.saveDetails(details);
    });
    this.querySelector("[data-skip]")?.addEventListener("click", () => this.advanceGuide({...this.guide, stage:"plan"}));
    this.querySelector("[data-plan]")?.addEventListener("click", () => this.requestPlan());
    this.querySelector("[data-chat]")?.addEventListener("click", () => this.advanceGuide({...this.guide, stage:"done"}));
    this.querySelector("#coach-form").addEventListener("submit", (ev) => this.onSend(ev));
    this.querySelector("[data-voice]")?.addEventListener("click", () => {
      const textInput = /** @type {HTMLInputElement} */ (this.querySelector("#coach-text"));
      const status = this.querySelector("#coach-status");
      if (status) status.textContent = t("voice.status_listening");
      createSpeechCapture().start(
        (text) => {
          textInput.value = textInput.value ? `${textInput.value} ${text}` : text;
          if (status) status.textContent = "";
        },
        (err) => {
          if (status) status.textContent = t("coach.voice_error", { error: err });
        }
      );
    });
    this.querySelector("[data-plan-editor]")?.addEventListener("submit", ev => ev.preventDefault());
    this.querySelector("[data-edit-plan]")?.addEventListener("click", () => { this.editingPlan = true; this.render(); });
    this.querySelector("[data-confirm-plan]")?.addEventListener("click", () => this.acceptPlan());
    this.querySelectorAll("[data-confirm-details]").forEach(button => button.addEventListener("click", () => {
      const index = Number(button.getAttribute("data-confirm-details"));
      const form = this.querySelector('[data-profile-proposal="' + index + '"]');
      const fields = new FormData(/** @type {HTMLFormElement} */ (form));
      const values = Object.fromEntries(Array.from(fields, ([k,v]) => [k,v === "" ? null:Number(v)]));
      this.saveDetails(values,index);
    }));
    this.querySelector("[data-clear-chat]")?.addEventListener("click", async () => {
      const ok = await openConfirm({
        title: t("coach.clear_chat"),
        message: t("coach.clear_confirm"),
        confirmLabel: t("coach.clear"),
        danger: true,
      });
      if (!ok) return;
      this.history = [];
      this.pendingProposals = [];
      await chat.clear();
      await savePlanDraft(null);
      this.planDraft = null;
      this.render();
    });
    this.querySelectorAll("[data-confirm]").forEach((btn) =>
      btn.addEventListener("click", () => this.onConfirm(Number(btn.getAttribute("data-confirm"))))
    );
    this.querySelectorAll("[data-discard]").forEach((btn) =>
      btn.addEventListener("click", () => this.onDiscard(Number(btn.getAttribute("data-discard"))))
    );
    const log = this.querySelector("#coach-log");
    if (log) log.scrollTop = log.scrollHeight;
    rr.restore();
  }

  async requestPlan() {
    if (this.sending) return;
    if (!await this.advanceGuide({...this.guide,stage:"done"})) return;
    const input = /** @type {HTMLInputElement} */ (this.querySelector("#coach-text"));
    input.value = "请根据我们聊过的信息，帮我制定一份完整、容易开始的健身计划草案。";
    this.onSend(new Event("submit"));
  }

  async saveDetails(raw, index = null) {
    if (this.advancing || this.sending) return;
    this.advancing = true;
    try {
      const state = await confirmDetails(raw);
      this.guide = state.coachGuide;
      this.fullProfile = await profile.load();
      if (index != null) this.pendingProposals = this.pendingProposals.filter((_,i) => i !== index);
      this.render();
      this.querySelector("#coach-status").textContent = "已确认，今日摄入里的个人信息已更新。";
    } catch (error) { this.querySelector("#coach-status").textContent = error.message; }
    finally { this.advancing = false; }
  }

  async acceptPlan() {
    if (this.advancing || this.sending) return;
    this.advancing = true;
    try {
      let edited = this.planDraft;
      const form = this.querySelector("[data-plan-editor]");
      if (form) {
        const fields = new FormData(/** @type {HTMLFormElement} */(form));
        edited = {...edited,title:String(fields.get("title")),instructions:String(fields.get("instructions")),
          trainingDays:fields.getAll("day").map(Number),sessionMinutes:Number(fields.get("minutes"))};
      }
      const state = await confirmPlan(this.planDraft, edited);
      this.guide = state.coachGuide;
      this.planDraft = null;
      this.hasPlan = true;
      this.editingPlan = false;
      this.render();
      this.querySelector("#coach-status").innerHTML = '已加入我的健身计划。<a href="#/fitness">查看计划</a>';
    } catch (error) { this.querySelector("#coach-status").textContent = error.message; }
    finally { this.advancing = false; }
  }

  async advanceGuide(next, openPlan = false) {
    if (this.advancing) return;
    this.advancing = true;
    try {
      await prefs.save({coachGuide:next});
      this.guide = next;
      if (!this.isConnected) return;
      if (openPlan) location.hash = "#/fitness";
      else this.render();
      return true;
    } catch {
      if (this.isConnected) this.querySelector("#coach-status").textContent = "保存失败，请重试。";
    } finally { this.advancing = false; }
  }

  async onSend(ev) {
    ev.preventDefault();
    if (this.sending) return;
    const textInput = /** @type {HTMLInputElement} */ (this.querySelector("#coach-text"));
    const photoInput = /** @type {HTMLInputElement} */ (this.querySelector("#coach-photo"));
    const text = textInput.value.trim();
    const file = photoInput?.files?.[0];
    if (!text && !file) return;
    if (!this.activeProvider || /sk-/i.test(text)) {
      textInput.value = "";
      if (!bailianKey.test(text)) {
        this.querySelector("#coach-status").textContent = "请单独发我百炼 Key。";
        return;
      }
      this.sending = true;
      this.notice = "正在连接…";
      this.render();
      try {
        await connectCoachKey(text, this.connection.signal);
        this.activeProvider = "bailian";
        this.notice = "";
      } catch {
        this.notice = "连接失败，请检查北京百炼 Key 后再发一次。";
      } finally {
        this.sending = false;
        if (this.isConnected) {
          this.render();
          this.querySelector("#coach-status").textContent = this.notice;
        }
      }
      return;
    }

    this.sending = true;
    if (file) clearCompanion();
    const memory = await loadMemory().catch(() => null);
    if (!memory) { this.sending = false; this.querySelector("#coach-status").textContent = "无法读取记忆，请重试。"; return; }
    const key = contextKey(memory, Date.now());
    const status = this.querySelector("#coach-status");
    status.textContent = t("coach.thinking");
    textInput.value = "";
    photoInput.value = "";
    this.history.push({ role: "user", text: text || t("coach.photo_attached"), memoryContextKey:key });
    this.render();

    try {
      const config = await loadProviderKey(this.activeProvider);
      if (!config) throw new Error(t("errors.key_missing"));
      config.model = resolveProviderModel(this.activeProvider, config.model, "primary");
      const image = file ? await fileToJpegBase64(file) : undefined;
      if (image) void updateFoodCompanion({providerId:this.activeProvider, config, image, signal:this.connection.signal});
      const result = await runCoachTurn({
        providerId: this.activeProvider,
        config,
        history: this.history.slice(0, -1).filter(m=>(m.memoryContextKey??"")===key).map(m=>({role:m.role,text:m.text})),
        memoryData: [memoryPrompt(memory, Date.now()), bodyFacts(this.guide)].filter(Boolean).join("\n"),
        assertContext: async () => { if(contextKey(await loadMemory(),Date.now())!==key) throw new Error("资料已变更，请重新发送。旧回复未保存。"); },
        userText: text,
        image,
      });
      this.history.push({...result.messages[result.messages.length-1], memoryContextKey:key});
      this.memorySources = activeMemories(memory, Date.now());
      const proposals = result.proposals.map(p => p.name === "propose_profile_details" ? {...p,input:validateDetails(p.input)} : p);
      const draft = proposals.find(p => p.name === "propose_fitness_plan");
      if (draft) {
        const saved = await savePlanDraft(validatePlan(draft.input));
        this.planDraft = saved.coachPlanDraft;
        this.editingPlan = false;
      }
      this.pendingProposals = proposals.filter(p => p.name !== "propose_fitness_plan");
      await this.persist();
      this.sending = false;
      this.render();
    } catch (err) {
      this.sending = false;
      this.render();
      this.querySelector("#coach-status").textContent = t("coach.error", { message: err.message });
      /** @type {HTMLInputElement} */ (this.querySelector("#coach-text")).value = text;
    }
  }

  async onConfirm(index) {
    const tc = this.pendingProposals[index];
    if (!tc) return;
    if (tc.name === "propose_log_food") {
      const q = encodeURIComponent(JSON.stringify({ ...tc.input, source: "ai_estimated" }));
      location.hash = `#/entry/new?date=${encodeURIComponent(tc.input.date)}&prefill=${q}`;
      return;
    }
    await applyProposal(tc);
    this.pendingProposals = this.pendingProposals.filter((_, i) => i !== index);
    this.render();
  }

  onDiscard(index) {
    this.pendingProposals = this.pendingProposals.filter((_, i) => i !== index);
    this.render();
  }
}

function renderBubble(m) {
  const who = m.role === "assistant" ? t("coach.role_coach") : t("coach.role_you");
  return `<div class="coach-bubble coach-bubble--${m.role}"><strong>${who}</strong><p>${escapeHtml(m.text || "")}</p></div>`;
}

/** @param {"kcal"|"kj"} [unit] */
function renderProposalCard(tc, index, unit = "kcal") {
  if (tc.name === "propose_profile_details") {
    return `<form class="card entry-form" data-profile-proposal="${index}">
      <p>帮你整理好了，确认一下这些信息。</p>
      ${[["weightKg","体重（kg）",20,500],["heightCm","身高（cm）",50,260],["fatPercent","体脂率（%）",3,65]].map(([key,label,min,max]) =>
        `<label>${label}<input name="${key}" type="number" step="any" min="${min}" max="${max}" value="${tc.input[key] ?? ""}"></label>`).join("")}
      <div class="btn-row"><button class="btn btn--primary" type="button" data-confirm-details="${index}">确认信息</button><button class="btn btn--ghost" type="button" data-discard="${index}">取消</button></div></form>`;
  }
  const label =
    {
      propose_log_food: t("coach.proposal_log_food", {
        name: tc.input.name,
        kcal: formatNumber(energyQuantity(tc.input.calories, unit)),
        unit: energyUnitLabel(unit),
        meal: tc.input.mealType,
      }),
      propose_log_weight: t("coach.proposal_log_weight", { kg: tc.input.weightKg }),
      propose_log_water: t("coach.proposal_log_water", { ml: tc.input.amountMl }),
    }[tc.name] ?? tc.name;
  return `
    <div class="card card--glass proposal-card">
      <p>${escapeHtml(label)}</p>
      <div class="btn-row">
        <button class="btn btn--primary" data-confirm="${index}">${tc.name === "propose_log_food" ? t("coach.review_save") : t("action.confirm")}</button>
        <button class="btn btn--ghost" data-discard="${index}">${t("action.discard")}</button>
      </div>
    </div>`;
}

function renderPlanDraft(plan, editing, busy) {
  const labels = ["一","二","三","四","五","六","日"];
  return `<article class="card entry-form" data-plan-draft><p>健身计划草案</p>
    ${editing ? `<form class="entry-form" data-plan-editor>
      <label>计划名称<input name="title" maxlength="100" value="${escapeHtml(plan.title)}"></label>
      <div class="btn-row">${labels.map((label,i) => `<label><input type="checkbox" name="day" value="${i+1}" ${plan.trainingDays.includes(i+1)?"checked":""}>周${label}</label>`).join("")}</div>
      <label>每次分钟<input type="number" name="minutes" min="10" max="180" value="${plan.sessionMinutes}"></label>
      <label>训练内容<textarea name="instructions" rows="12" maxlength="5000">${escapeHtml(plan.instructions)}</textarea></label>
    </form>` : `<h2>${escapeHtml(plan.title)}</h2><p>${plan.trainingDays.map(d=>"周"+labels[d-1]).join("、")} · 每次 ${plan.sessionMinutes} 分钟</p><p style="white-space:pre-wrap">${escapeHtml(plan.instructions)}</p>`}
    <div class="btn-row">${!editing?`<button class="btn btn--ghost" data-edit-plan ${busy?"disabled":""}>修改</button>`:""}<button class="btn btn--primary" data-confirm-plan ${busy?"disabled":""}>确认计划</button></div>
  </article>`;
}

customElements.define("coach-view", CoachView);
