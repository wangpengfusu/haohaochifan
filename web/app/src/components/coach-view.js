// @ts-check
import { fromCoach } from "../features/diary/meal-panel.js";
import { handlesMeal } from "../features/diary/meal-task.js";
import "./food-companion.js";
import { todayIso } from "../lib/date.js";
import { takeTextDraft } from "../lib/update-prompt.js";
import { updateFoodCompanion, clearCompanion } from "../lib/ai/food-companion.js";
import { bodyFacts } from "../lib/coach-guide.js";
import { bailianKey, connectCoachKey } from "./coach-connection.js";
import { prepareContext } from "../features/coach/context.js";
import { saveReply, checkBaseline, planBaseline, proposalGuard, PlanConflict, confirmDetails, validateDetails, savePlanDraft, confirmPlan, isPlanConfirmation, planConfirmationReceipt, mealGuidancePreview } from "../lib/coach-plan.js";
import { commitMemory, loadMemory } from "../lib/memory/store.js";
import { contextKey, formatMemoryRows, memoryHistoryKey, selectRelevantMemories } from "../lib/memory/core.js";
import { canConfirmMemory, resolveMemoryDraft } from "../lib/memory/graph.js";
import { captureRerender } from "../lib/ui/rerender.js";
import { runCoachTurn, applyProposal } from "../lib/ai/coach.js";
import { listConfiguredProviders, loadProviderKey } from "../lib/ai/key-storage.js";
import { fileToJpegBase64 } from "../lib/ai/image.js";
import { chat, CHAT_LIMIT, prefs, profile } from "../lib/db.js";
import { resolveProviderModel } from "../lib/ai/providers.js";
import { escapeHtml } from "../lib/ui/html.js";
import { t, formatNumber, getActiveLocale } from "../lib/i18n/index.js";
import { energyQuantity, energyUnitFromPrefs, energyUnitLabel } from "../lib/energy-format.js";

const CONVERSATION_REQUESTS = {
  plan: "请根据我们聊过的信息，和我一起制定完整的饮食与训练计划。",
  "edit-plan": "我想调整当前饮食与训练计划，先问问我想改哪里，最后给我一份完整草案确认。",
  profile: "我想补充或更新个人信息，请用资料卡引导我。",
  "meal-advice": "我想咨询饮食建议，请结合我当前确认的健身计划和每日营养目标给我简单、实用的建议。",
  "pause-plan": "我想暂停训练，请保留已有饮食目标和训练内容，生成待确认草案。",
  "resume-plan": "我想恢复当前训练计划，请保留饮食目标和安排，生成待确认草案。",
};
const CAMERA_ICON = `<svg viewBox="0 0 24 24" aria-hidden="true"><path fill="currentColor" d="M12 15.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5zM4 5h3.2l1.4-1.8c.2-.3.5-.4.8-.4h5.2c.3 0 .6.1.8.4L16.8 5H20c1.1 0 2 .9 2 2v12c0 1.1-.9 2-2 2H4c-1.1 0-2-.9-2-2V7c0-1.1.9-2 2-2zm8 13c2.8 0 5-2.2 5-5s-2.2-5-5-5-5 2.2-5 5 2.2 5 5 5z"/></svg>`;

// Session-only draft. Never save credentials or unsubmitted photos to local storage.
let retainedDraft = null;
window.addEventListener("coach-memory-changed", () => {
  if (retainedDraft) retainedDraft.proposals = [];
});

export class CoachView extends HTMLElement {
  async connectedCallback() {
    try {
      this.history = await chat.load();
    } catch {
      if (!this.isConnected) return;
      const retry = document.createElement("button");
      retry.className = "btn btn--ghost";
      retry.textContent = "聊天记录加载失败，点击重试";
      retry.onclick = () => { retry.disabled = true; void this.connectedCallback(); };
      this.replaceChildren(retry);
      return;
    }
    this.draftText = retainedDraft?.text ?? takeTextDraft("coach-text");
    this.photo = retainedDraft?.photo ?? null;
    this.failedTurn = retainedDraft?.failedTurn ?? null;
    this.photoLoading = false;
    this.photoRevision = 0;
    this.composerError = retainedDraft?.error ?? "";
    this.sending = false;
    this.pendingProposals = retainedDraft?.proposals ?? [];
    this.memorySources = [];
    this.memoryProposal = null;
    this.providers = await listConfiguredProviders();
    this._energyUnit = energyUnitFromPrefs(await prefs.load());
    const appPrefs = await prefs.load();
    if (appPrefs.primaryAiProvider && this.providers.includes(/** @type {any} */ (appPrefs.primaryAiProvider))) {
      this.activeProvider = /** @type {any} */ (appPrefs.primaryAiProvider);
    } else {
      this.activeProvider = this.providers[0] ?? null;
    }
    this.planDraft = appPrefs.coachPlanDraft ?? null;
    this.proposalId = appPrefs.planProposal?.id ?? null;
    this.needsPlanReview = Boolean(this.planDraft && !this.proposalId);
    this.guide = appPrefs.coachGuide ?? { stage: "profile" };
    this.fullProfile = await profile.load();
    this.hasPlan = Boolean(appPrefs.fitnessPlan);
    if (appPrefs.aiFeaturesEnabled === false) this.activeProvider = null;
    if (!this.isConnected) return;
    this.connection = new AbortController();
    window.addEventListener("click", event => {
      const menu = this.querySelector(".coach-attach-menu[open]");
      if (menu && event.target instanceof Node && !menu.contains(event.target)) menu.removeAttribute("open");
    }, { signal: this.connection.signal });
    // Keep the speech timer alive through draft, upload and message rerenders.
    this.conversation = document.createElement("div");
    this.conversation.className = "coach-conversation";
    this.replaceChildren(document.createElement("food-companion"), this.conversation);
    this._memoryChanged = () => { this.memorySources = []; this.pendingProposals = []; this.memoryProposal = null; if (!this.sending) this.render(); };
    window.addEventListener("coach-memory-changed", this._memoryChanged);
    this.render();
    const request = new URLSearchParams(location.hash.split("?")[1] || "").get("request");
    if (request && CONVERSATION_REQUESTS[request]) {
      sessionStorage.setItem("zhouzhou-conversation-request", request);
      history.replaceState(null, "", "#/coach");
    }
    this.processConversationRequest();
  }

  processConversationRequest() {
    if (!this.activeProvider || this.sending || this.advancing) return;
    const request = sessionStorage.getItem("zhouzhou-conversation-request");
    const text = CONVERSATION_REQUESTS[request];
    if (!text) return;
    sessionStorage.removeItem("zhouzhou-conversation-request");
    void this.onSend(new Event("submit"), text);
  }

  disconnectedCallback() {
    this.photoRevision++;
    if (this.activeProvider && !/sk-/i.test(this.draftText || "")) {
      retainedDraft = {text:this.draftText, photo:this.photo, failedTurn:this.failedTurn,
        proposals:this.pendingProposals,
        error:this.sending ? "已暂停等待回复，内容已保留，回来后可重新发送。" : this.composerError};
    }
    this.connection?.abort();
    window.removeEventListener("coach-memory-changed", this._memoryChanged);
  }

  bindComposerMenu() {
    const composer = this.querySelector("#coach-form");
    const menu = composer.querySelector("details");
    menu.addEventListener("keydown", event => {
      if (event.key === "Escape") {
        menu.removeAttribute("open");
        menu.querySelector("summary").focus();
      }
    });
    menu.addEventListener("click", event => {
      const button = event.target instanceof Element && event.target.closest("button");
      if (!button) return;
      menu.removeAttribute("open");
      if (button.matches('[data-act="week"]')) void this.onSend(event, "我这周表现如何？");
    });
  }

  async persist(additions, expectedLastId = null) {
    this.mergeHistory(await chat.append(additions, expectedLastId));
  }

  mergeHistory(saved) {
    // Preserve the session-only prefix when the persisted tail advances.
    const overlap = saved.length === CHAT_LIMIT ? this.history.findIndex(row => row.id === saved[0].id) : -1;
    this.history = overlap > 0 ? [...this.history.slice(0, overlap), ...saved] : saved;
  }

  render() {
    const rr = captureRerender(this);
    const stage = this.guide.stage === "profile" && this.fullProfile ? "plan" : this.guide.stage;
    const askDetails = this.activeProvider && stage === "profile" && !this.pendingProposals.some(p => p.name === "propose_profile_details");
    const askPlan = this.activeProvider && stage === "plan" && !this.hasPlan && !this.planDraft;
    const busy = this.sending || this.photoLoading;
    const menu = `<details class="coach-attach-menu" ${busy ? "inert" : ""}>
      <summary class="coach-icon-button" aria-label="${this.activeProvider ? "添加图片或打开餐食操作" : "更多餐食操作"}">＋</summary>
      <div>
        ${this.activeProvider ? `<button type="button" data-pick-photo>相册选图</button>
          <button type="button" data-take-photo hidden>拍照</button>` : ""}
        <meal-panel coach></meal-panel>
        ${this.activeProvider && this.hasPlan && stage === "done" ? '<button type="button" data-act="week">周回顾</button>' : ""}
      </div>
    </details>`;
    if (!this.activeProvider) {
      this.conversation.innerHTML = `
        <div class="coach-log">${this.history.filter(m => m.text).map(renderBubble).join("")}
          ${renderBubble({role:"assistant",text:"把你的百炼 Key 发给我吧。"})}</div>
        <form class="coach-input coach-composer" id="coach-form">
          <div class="coach-composer-row">
            ${menu}
            <input id="coach-text" type="password" aria-label="百炼 Key" placeholder="百炼 Key" autocomplete="off" spellcheck="false" ${this.sending?"disabled":""}>
            <button class="coach-send" type="submit" aria-label="发送" ${this.sending?"disabled":""}>↑</button>
          </div>
          <p id="coach-status" role="status">${escapeHtml(this.notice ?? "")}</p>
        </form>`;
      this.bindComposerMenu();
      this.querySelector("#coach-form").addEventListener("submit", ev => this.onSend(ev));
      return;
    }
    this.conversation.innerHTML = `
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
        ${this.planDraft ? this.needsPlanReview ?
          '<article class="card entry-form"><p>请核对当前计划和个人信息，再重新预览草案。</p><a href="#/fitness">查看当前计划</a><button class="btn" data-review-plan>重新预览草案</button></article>' :
          renderPlanDraft(this.planDraft, this.editingPlan, this.sending, this.hasPlan) : ""}
        ${this.pendingProposals.map((p, i) => renderProposalCard(p, i, this._energyUnit)).join("")}
        ${this.memoryProposal ? `<article class="card entry-form"><strong>记忆裁决</strong><p>${escapeHtml(this.memoryProposal.decision.message).replaceAll("\n","<br>")}</p>
          <div class="btn-row">${canConfirmMemory(this.memoryProposal.decision) ? '<button type="button" class="btn btn--primary" data-memory-save>确认保存</button>' : ""}
          <button type="button" class="btn btn--ghost" data-memory-dismiss>${canConfirmMemory(this.memoryProposal.decision)?"不保存":"知道了"}</button></div></article>` : ""}
        ${this.memorySources.length ? `<details class="card"><summary>最近一次请求提供给Luli的记忆（${this.memorySources.length}）</summary><p>这表示已加入模型上下文，不代表模型逐条引用。</p><ul>${this.memorySources.map(row=>`<li><strong>${escapeHtml(row.key)}</strong>：${escapeHtml(row.value)}</li>`).join("")}</ul></details>` : ""}
      </div>
      <form class="coach-input coach-composer" id="coach-form">
        ${this.photo || this.photoLoading ? `<div class="coach-attachment" data-attachment>
          ${this.photoLoading ? `<span class="coach-photo-loading" role="status">读取中</span>` : `<img src="data:image/jpeg;base64,${this.photo.base64}" alt="已选择的图片">`}
          <div><b>${this.photoLoading ? "正在读取图片…" : "已选 1 张图片"}</b><span>${this.sending ? "Luli正在看图…" : "直接发送，或补充一句"}</span></div>
          <button type="button" class="coach-icon-button" data-remove-photo aria-label="移除图片" ${busy ? "disabled" : ""}>×</button>
        </div>` : ""}
        <div class="coach-composer-row">
          ${menu}
          <input type="file" accept="image/*" id="coach-photo" hidden>
          <input type="file" accept="image/*" capture="environment" id="coach-camera" hidden>
          <textarea id="coach-text" rows="1" aria-label="和Luli说说话" placeholder="${this.photo ? "想问点什么？（可不填）" : "和Luli说说话…"}" ${busy ? "disabled" : ""}>${escapeHtml(this.draftText)}</textarea>
          <button type="submit" class="coach-send" aria-label="发送" ${busy || (!this.photo && !this.draftText.trim()) ? "disabled" : ""}>${busy ? `<span class="coach-spinner"></span>` : "↑"}</button>
        </div>
        <div class="coach-shortcuts">
          <button type="button" data-recommend-meal><span>不知道吃什么，Luli推荐</span></button>
          <button type="button" data-take-photo><span>${CAMERA_ICON}吃完拍照</span></button>
        </div>
        <p id="coach-status" role="status" aria-live="polite">${escapeHtml(this.composerError || (this.sending ? "Luli正在想…" : ""))}</p>
      </form>
    `;

    const editor = /** @type {HTMLTextAreaElement} */ (this.querySelector("#coach-text"));
    this.bindComposerMenu();
    const shortcuts = this.querySelector(".coach-shortcuts");
    const menuCamera = this.querySelector(".coach-attach-menu [data-take-photo]");
    const weekly = this.querySelector('[data-act="week"]');
    const updateShortcuts = () => {
      const empty = !busy && !this.photo && !editor.value.trim();
      shortcuts.toggleAttribute("hidden", !empty);
      menuCamera.toggleAttribute("hidden", empty);
      weekly?.toggleAttribute("hidden", !empty);
    };
    updateShortcuts();
    this.querySelector("[data-recommend-meal]").addEventListener("click", event => {
      editor.blur();
      void this.onSend(event, "下一餐不知道吃什么，Luli 能根据我的口味推荐一下吗？");
    });
    this.querySelector("[data-memory-save]")?.addEventListener("click", () => void this.confirmMemory());
    this.querySelector("[data-memory-dismiss]")?.addEventListener("click", () => {
      this.memoryProposal = null;
      this.render();
    });
    const updateSend = () => {
      updateShortcuts();
      this.draftText = editor.value;
      editor.style.height = "auto";
      editor.style.height = Math.min(editor.scrollHeight, 104) + "px";
      const button = /** @type {HTMLButtonElement} */ (this.querySelector(".coach-send"));
      button.disabled = this.sending || this.photoLoading || (!this.photo && !editor.value.trim());
    };
    editor.addEventListener("input", updateSend);
    editor.addEventListener("keydown", ev => {
      if (ev.key === "Enter" && !ev.shiftKey && !ev.isComposing) { ev.preventDefault(); this.onSend(ev); }
    });
    for (const [trigger, input] of [["[data-pick-photo]", "#coach-photo"], ["[data-take-photo]", "#coach-camera"]]) {
      this.querySelectorAll(trigger).forEach(button => button.addEventListener("click", () => {
        editor.blur();
        /** @type {HTMLInputElement} */ (this.querySelector(input)).click();
      }));
      this.querySelector(input)?.addEventListener("change", ev => {
        const picker = /** @type {HTMLInputElement} */ (ev.target);
        const file = picker.files?.[0];
        picker.value = "";
        if (file) this.selectPhoto(file);
      });
    }
    this.querySelector("[data-remove-photo]")?.addEventListener("click", () => {
      this.photo = null; this.composerError = ""; this.render();
    });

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
    this.querySelector("[data-review-plan]")?.addEventListener("click", async () => {
      try {
        const saved = await savePlanDraft(this.planDraft, this.connection.signal, undefined, this.proposalId);
        this.proposalId = saved.planProposal.id;
        this.planDraft = saved.coachPlanDraft;
        this.needsPlanReview = false;
        this.render();
      } catch (error) {
        if (this.isConnected) this.querySelector("#coach-status").textContent = error.message;
      }
    });
    this.querySelector("[data-plan-editor]")?.addEventListener("submit", ev => ev.preventDefault());
    this.querySelector("[data-edit-plan]")?.addEventListener("click", () => { this.editingPlan = true; this.render(); });
    this.querySelector("[data-confirm-plan]")?.addEventListener("click", () => this.acceptPlan());
    this.querySelector("[data-confirm-nutrition]")?.addEventListener("click", () => {
      const date = /** @type {HTMLInputElement} */ (this.querySelector("[data-nutrition-end]"));
      if (date.reportValidity()) this.acceptPlan("", date.value);
    });
    this.querySelectorAll("[data-confirm-details]").forEach(button => button.addEventListener("click", () => {
      const index = Number(button.getAttribute("data-confirm-details"));
      const form = this.querySelector('[data-profile-proposal="' + index + '"]');
      const fields = new FormData(/** @type {HTMLFormElement} */ (form));
      const values = Object.fromEntries(Array.from(fields, ([k,v]) => [k,v === "" ? null:Number(v)]));
      this.saveDetails(values,index);
    }));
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
    await this.onSend(new Event("submit"), "请根据我们聊过的信息，帮我制定一份完整、容易开始的健身计划草案。");
  }

  async saveDetails(raw, index = null) {
    if (this.advancing || this.sending) return;
    this.advancing = true;
    try {
      const expected = index == null ? undefined : this.pendingProposals[index]?.baseline;
      if (index != null && !expected) throw new PlanConflict();
      const state = await confirmDetails(raw, expected);
      this.guide = state.coachGuide;
      this.fullProfile = await profile.load();
      if (index != null) this.pendingProposals = this.pendingProposals.filter((_,i) => i !== index);
      this.render();
      this.querySelector("#coach-status").textContent = "已确认，我的健身计划里的个人信息已更新。";
    } catch (error) { this.querySelector("#coach-status").textContent = error.message; }
    finally { this.advancing = false; }
  }

  /** @param {string} [userText] @param {string|null} [through] */
  async acceptPlan(userText = "", through = null) {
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
      const nutritionFields = ["calories","proteinG","carbsG","fatG"];
      if (form) {
        const fields = new FormData(/** @type {HTMLFormElement} */(form));
        const values = nutritionFields.map(k => String(fields.get(k) ?? "").trim());
        const guidance = String(fields.get("guidance") ?? "").trim();
        edited = {...edited,nutrition:values.some(Boolean) || guidance ? {
          calories:values[0] === "" ? -1 : Number(values[0]),proteinG:values[1] === "" ? -1 : Number(values[1]),
          carbsG:values[2] === "" ? -1 : Number(values[2]),fatG:values[3] === "" ? -1 : Number(values[3]),guidance} : null};
      }
      const receipt = through === null ? planConfirmationReceipt(edited)
        : `已确认临时饮食目标，执行至 ${through}（含当天），到期恢复当时的长期目标。`;
      if (this.needsPlanReview) throw new PlanConflict();
      const memory = await loadMemory().catch(() => null);
      const memoryContextKey = memory ? contextKey(memory, Date.now()) : "";
      const entries = [];
      if (userText) entries.push({id:crypto.randomUUID(),role:"user",text:userText,memoryContextKey});
      entries.push({id:crypto.randomUUID(),role:"assistant",text:receipt,memoryContextKey});
      const state = await confirmPlan(this.planDraft, edited, this.proposalId, entries, through);
      this.mergeHistory(state.committedHistory);
      this.guide = state.coachGuide;
      this.planDraft = null;
      this.hasPlan = true;
      this.editingPlan = false;
      this.render();
      this.querySelector("#coach-status").innerHTML = `${escapeHtml(receipt)} <a href="#/home">今日摄入</a> · <a href="#/fitness">查看计划</a>`;
    } catch (error) {
      if (error instanceof PlanConflict) {
        const latest = await prefs.load();
        this.planDraft = latest.coachPlanDraft;
        this.proposalId = latest.planProposal?.id ?? null;
        this.needsPlanReview = Boolean(this.planDraft);
        this.editingPlan = false;
        this.render();
      }
      this.querySelector("#coach-status").textContent = error.message;
    }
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

  async selectPhoto(file) {
    if (this.sending || this.photoLoading) return;
    const revision = ++this.photoRevision;
    this.photoLoading = true;
    this.composerError = "";
    this.render();
    try {
      if (file.size > 20 * 1024 * 1024) throw new Error("图片太大，请选择 20 MB 以内的图片。");
      const photo = await fileToJpegBase64(file, 1600, 0.78);
      if (revision !== this.photoRevision || !this.isConnected) return;
      const thumbnail = await fileToJpegBase64(file, 480, 0.68);
      if (revision !== this.photoRevision || !this.isConnected) return;
      this.photo = {...photo, thumbnail};
    } catch {
      if (revision !== this.photoRevision) return;
      this.composerError = "图片读取失败，请换一张或重新选择（最大 20 MB）。";
    } finally {
      if (revision === this.photoRevision && this.isConnected) { this.photoLoading = false; this.render(); }
    }
  }

  async onSend(ev, requestText = null) {
    ev.preventDefault();
    if (this.sending || this.advancing || (!requestText && this.photoLoading)) return;
    const textInput = /** @type {HTMLInputElement} */ (this.querySelector("#coach-text"));
    const text = (requestText ?? textInput.value).trim();
    const image = requestText ? null : this.photo;
    if (!requestText) this.draftText = text;
    if (!text && !image) return;
    this.memoryProposal = null;
    if (!this.activeProvider || /sk-/i.test(text)) {
      this.draftText = "";
      retainedDraft = null;
      textInput.value = "";
      if (!bailianKey.test(text)) {
        textInput.dispatchEvent(new Event("input"));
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
          this.processConversationRequest();
        }
      }
      return;
    }

    if (!requestText && (handlesMeal(text) || image && /菜单|挑一道|选餐|预算/.test(text))) {
      if (this.openingMeal) return;
      this.openingMeal = true;
      try {
        await fromCoach(text, image);
      } catch {
        this.querySelector("#coach-status").textContent = "餐食读取失败，请重试。";
        return;
      } finally {
        this.openingMeal = false;
      }
      this.draftText = "";
      this.photo = null;
      retainedDraft = null;
      this.render();
      return;
    }
    if (!image && this.planDraft && isPlanConfirmation(text)) {
      this.draftText = "";
      textInput.value = "";
      await this.acceptPlan(text);
      return;
    }
    this.sending = true;
    if (image) clearCompanion();
    const memory = await loadMemory().catch(() => null);
    if (!this.isConnected) return;
    if (!memory) { this.sending = false; this.composerError = "无法读取记忆，请重试。"; this.render(); return; }
    const status = this.querySelector("#coach-status");
    status.textContent = t("coach.thinking");
    this.composerError = "";
    const userText = text || "请看看这张图片，告诉我你看到了什么，以及相关的饮食建议。";
    const memoryContextAt = Date.now();
    const key = contextKey(memory, memoryContextAt);
    const evidenceId = crypto.randomUUID();
    const draft = {text, evidenceId, openedAt:memoryContextAt, zone:Intl.DateTimeFormat().resolvedOptions().timeZone};
    const decision = !image && !requestText ? resolveMemoryDraft(memory, draft, memoryContextAt) : null;
    if (decision) {
      const evidence = {id:evidenceId,role:"user",text,memoryContextKey:key,localOnly:true};
      try {
        await this.persist([evidence]);
        if (!this.isConnected || this.connection.signal.aborted) return;
        this.memoryProposal = {decision, command:{operationId:crypto.randomUUID(), expectedRevision:memory.revision, action:"confirm_graph",
          draft, graphOutcome:decision.outcome, graphTargets:decision.assertion?.targets ?? [], graphUntil:decision.until}};
        this.memorySources = [];
        this.pendingProposals = [];
        this.failedTurn = null;
        this.draftText = "";
        retainedDraft = null;
      } catch {
        this.composerError = "无法保留本次记忆来源，请重试。";
      } finally {
        this.sending = false;
        if (this.isConnected && !this.connection.signal.aborted) this.render();
      }
      return;
    }
    const memorySelection = selectRelevantMemories(memory, userText, memoryContextAt);
    const historyKey = memoryHistoryKey(key, memorySelection);
    const previous = this.failedTurn;
    if (!previous || previous.text !== text || previous.image !== image || previous.key !== historyKey || this.history.at(-1)?.id !== previous.message.id) {
      const message = {id:crypto.randomUUID(), role:"user", text:userText, memoryContextKey:historyKey, image:image?.thumbnail ?? image};
      this.history.push(message);
      this.failedTurn = {text, image, key:historyKey, message};
    }
    this.render();

    try {
      const input = this.failedTurn.message;
      await this.persist([input]);
      if (this.history.at(-1)?.id !== input.id) throw new Error("聊天记录已更新，请重新发送。");
      this.connection.signal.throwIfAborted();
      const config = await loadProviderKey(this.activeProvider);
      if (!config) throw new Error(t("errors.key_missing"));
      config.model = resolveProviderModel(this.activeProvider, config.model, "primary");

      const settings = await prefs.load();
      if (image && settings.aiFeaturesEnabled !== false && settings.foodCompanionEnabled === true) {
        void updateFoodCompanion({ providerId: this.activeProvider, config, image, signal: this.connection.signal });
      }
      const context = await prepareContext(userText, input.id, memorySelection.map(row => row.id));
      const history = this.history.slice(0, -1).filter(m => !m.localOnly && (m.memoryContextKey ?? "") === historyKey);
      const guide = settings.coachGuide ?? { stage: "profile" };
      const result = await runCoachTurn({
        providerId: this.activeProvider,
        config,
        context, historyIds: history.map(row => row.id),
        history: history.map(m => ({ role:m.role, text:m.text })),
        memoryData: [context.prompt, formatMemoryRows(memorySelection), bodyFacts(guide)].filter(Boolean).join("\n"),
        signal: this.connection.signal,
        assertContext: async () => {
          this.connection.signal.throwIfAborted();
          if ((await chat.load()).at(-1)?.id !== input.id) throw new Error("聊天记录已更新，请重新发送。");
          const currentMemory = await loadMemory();
          this.connection.signal.throwIfAborted();
          const now = Date.now();
          if (memoryHistoryKey(contextKey(currentMemory, now), selectRelevantMemories(currentMemory, userText, now)) !== historyKey) {
            throw new Error("资料已变更，请重新发送。旧回复未保存。");
          }
        },
        userText,
        image: image ?? undefined,
      });
      this.connection.signal.throwIfAborted();
      const reply = result.messages.at(-1);
      const assistant = {id:crypto.randomUUID(), role:"assistant", text:reply.text || "",
        toolCalls:reply.toolCalls, memoryContextKey:historyKey};
      this.memorySources = memorySelection;
      const proposals = result.proposals.map(p => p.name === "propose_profile_details" ? {...p,input:validateDetails(p.input)} : p);
      const draft = proposals.find(p => p.name === "propose_fitness_plan");
      if (draft) {
        const saved = await savePlanDraft(draft.input, this.connection.signal, context.baseline, undefined,
          { message: assistant, inputId: input.id });
        this.mergeHistory(saved.committedHistory);
        this.proposalId = saved.planProposal.id;
        this.needsPlanReview = false;
        this.planDraft = saved.coachPlanDraft;
        this.editingPlan = false;
      } else {
        this.connection.signal.throwIfAborted();
        const saved = await saveReply({ message: assistant, inputId: input.id }, context.baseline, this.connection.signal);
        this.mergeHistory(saved.committedHistory);
      }
      this.connection.signal.throwIfAborted();
      this.pendingProposals = proposals.filter(p => p.name !== "propose_fitness_plan")
        .map(p => ({ ...p, baseline: context.baseline }));
      retainedDraft = null;
      this.failedTurn = null;
      if (!requestText) { this.draftText = ""; this.photo = null; }
      this.sending = false;
      this.render();
    } catch (err) {
      if (!this.isConnected || this.connection.signal.aborted) return;
      this.sending = false;
      this.composerError = t("coach.error", { message: err.message }) + (image ? " 图片已保留，点箭头重试。" : "");
      this.render();
      if (!requestText) /** @type {HTMLInputElement} */ (this.querySelector("#coach-text")).value = text;
    }
  }

  async confirmMemory() {
    if (this.sending || this.advancing || !canConfirmMemory(this.memoryProposal?.decision)) return;
    const command = this.memoryProposal.command;
    this.memoryProposal = null;
    this.sending = true;
    this.render();
    try {
      await commitMemory(command);
      this.composerError = "记忆已保存。";
    } catch {
      this.composerError = "记忆未保存。资料可能已变化或安排已过期，请重新提出。";
    } finally {
      this.sending = false;
      if (this.isConnected && !this.connection.signal.aborted) this.render();
    }
  }

  async onConfirm(index) {
    if (this.sending || this.advancing) return;
    const tc = this.pendingProposals[index];
    if (!tc) return;
    this.advancing = true;
    try {
      if (tc.name === "propose_log_food") {
        checkBaseline(tc.baseline, await planBaseline());
        const q = encodeURIComponent(JSON.stringify({ ...tc.input, source: "ai_estimated" }));
        location.hash = `#/entry/new?date=${encodeURIComponent(tc.input.date)}&prefill=${q}`;
      } else {
        await applyProposal(tc, { guard: proposalGuard(tc.baseline) });
      }
      this.pendingProposals = this.pendingProposals.filter(p => p !== tc);
      if (retainedDraft) retainedDraft.proposals = retainedDraft.proposals.filter(p => p !== tc);
      if (this.isConnected) this.render();
    } catch (error) {
      if (this.isConnected) this.querySelector("#coach-status").textContent =
        error instanceof PlanConflict ? error.message : "保存失败，请重试。";
    } finally { this.advancing = false; }
  }

  onDiscard(index) {
    if (this.sending || this.advancing) return;
    this.pendingProposals = this.pendingProposals.filter((_, i) => i !== index);
    this.render();
  }
}

function renderBubble(m) {
  const who = m.role === "user" ? `<strong>${t("coach.role_you")}</strong>` : "";
  return `<div class="coach-bubble coach-bubble--${m.role}">${who}${m.image?.base64 ? `<img class="coach-sent-photo" src="data:image/jpeg;base64,${m.image.base64}" alt="已发送的图片">` : ""}<p>${escapeHtml(m.text || "")}</p></div>`;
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

function renderPlanDraft(plan, editing, busy, hasPlan) {
  const labels = ["一","二","三","四","五","六","日"];
  const guidance = plan.nutrition?.guidance ?? "";
  const guidancePreview = mealGuidancePreview(guidance);
  return `<article class="card entry-form" data-plan-draft><p>饮食与训练计划草案</p><p class="plan-state-hint">${plan.paused ? "确认后暂停训练，饮食目标继续保留。" : "确认后按下方日程训练。"}</p>
    ${editing ? `<form class="entry-form" data-plan-editor>
      <label>计划名称<input name="title" maxlength="100" value="${escapeHtml(plan.title)}"></label>
      <div class="btn-row">${labels.map((label,i) => `<label><input type="checkbox" name="day" value="${i+1}" ${plan.trainingDays.includes(i+1)?"checked":""}>周${label}</label>`).join("")}</div>
      <label>每次分钟<input type="number" name="minutes" min="10" max="180" value="${plan.sessionMinutes}"></label>
      <label>训练内容<textarea name="instructions" rows="12" maxlength="5000">${escapeHtml(plan.instructions)}</textarea></label>
      <p>每日饮食目标（选填；留空沿用当前目标）</p>
      ${[["calories","热量 kcal"],["proteinG","蛋白质 g"],["carbsG","碳水 g"],["fatG","脂肪 g"]].map(([k,label]) => `<label>${label}<input type="number" name="${k}" min="0" step="1" value="${plan.nutrition?.[k] ?? ""}"></label>`).join("")}
      <label>饮食安排<textarea class="meal-guidance-input" name="guidance" rows="2" maxlength="5000">${escapeHtml(guidance)}</textarea><small class="meal-guidance-hint">建议写 2–3 句</small></label>
    </form>` : `<h2>${escapeHtml(plan.title)}</h2><p>${plan.trainingDays.map(d=>"周"+labels[d-1]).join("、")} · 每次 ${plan.sessionMinutes} 分钟</p><p style="white-space:pre-wrap">${escapeHtml(plan.instructions)}</p>`}
    ${!editing ? plan.nutrition ? `<p>今日摄入将同步：每天 ${plan.nutrition.calories} kcal · 蛋白质 ${plan.nutrition.proteinG} g · 碳水 ${plan.nutrition.carbsG} g · 脂肪 ${plan.nutrition.fatG} g</p><details class="meal-guidance-details">
      <summary>饮食安排</summary><p class="meal-guidance-copy">${escapeHtml(guidancePreview.text)}</p>
      ${guidancePreview.hasMore ? `<details class="meal-guidance-full"><summary>展开全文</summary><p class="meal-guidance-copy">${escapeHtml(guidance)}</p></details>` : ""}
    </details>` : "<p>本次只更新训练；今日摄入沿用原饮食目标。</p>" : ""}
    ${hasPlan && (editing || plan.nutrition) ? `<details>
      <summary>仅应用限时饮食目标</summary>
      <p>从今天起替换原临时饮食，训练沿用已有安排。到期恢复届时的长期目标。</p>
      <label>截止日（含当天）<input type="date" data-nutrition-end min="${todayIso()}" value="${todayIso()}" required></label>
      <button type="button" class="btn" data-confirm-nutrition ${busy ? "disabled" : ""}>仅确认限时饮食</button>
    </details>` : ""}
    <p>确认完整计划也可以在对话中发送“确认计划”。</p>
    <div class="btn-row">${!editing?`<button class="btn btn--ghost" data-edit-plan ${busy?"disabled":""}>修改</button>`:""}<button class="btn btn--primary" data-confirm-plan ${busy?"disabled":""}>确认计划</button></div>
  </article>`;
}

customElements.define("coach-view", CoachView);
