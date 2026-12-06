// @ts-check
import { escapeHtml } from "../lib/ui/html.js";
import { prefs } from "../lib/db.js";
import { getActiveLocale, t } from "../lib/i18n/index.js";

const RHYTHMS = [[2, 5], [1, 3, 5], [1, 3, 5, 7]];
const ISO_WEEKDAYS = [1, 2, 3, 4, 5, 6, 7];

function copy() {
  return getActiveLocale().startsWith("zh")
    ? {
        pause: "暂停计划", resume: "恢复计划", paused: "计划已暂停", frequency: n => `每周 ${n} 次`, eyebrow: "按自己的节奏动起来", title: "我的健身计划", subtitle: "为自己安排每周节奏，需要时随时调整。",
        emptyTitle: "这一周还没有安排", emptyBody: "可以先浏览，准备好时再创建计划。", create: "制定我的计划",
        thisWeek: "本周安排", training: "训练", rest: "休息", editorTitle: "选择每周运动节奏",
        daysLabel: "选择训练日", durationLabel: "每次运动时长", optionalNote: "计划可以随时调整，也可以暂时不制定。",
        minutes: (value) => `${value} 分钟`, summary: (count, minutes) => `每周训练 ${count} 天 · 每次 ${minutes} 分钟`,
      }
    : {
        pause: "Pause", resume: "Resume", paused: "Plan paused", frequency: n => `${n} × / week`, eyebrow: "Move at your pace", title: "My fitness plan", subtitle: "A weekly rhythm you can change whenever you need.",
        emptyTitle: "Your week is open", emptyBody: "Browse freely. Create a plan only when it feels right.", create: "Create my plan",
        thisWeek: "This week", training: "Training", rest: "Rest", editorTitle: "Choose your weekly rhythm",
        daysLabel: "Training days", durationLabel: "Time per session", optionalNote: "This is optional and can be changed later.",
        minutes: (value) => `${value} min`, summary: (count, minutes) => `${count} training days · ${minutes} min each`,
      };
}

function weekdayLabel(isoDay) {
  const monday = new Date(Date.UTC(2024, 0, 1));
  monday.setUTCDate(monday.getUTCDate() + isoDay - 1);
  return new Intl.DateTimeFormat(getActiveLocale(), { weekday: "short", timeZone: "UTC" }).format(monday);
}

export class FitnessPlanView extends HTMLElement {
  constructor() {
    super();
    /** @type {{trainingDays: number[], sessionMinutes: number, paused?: boolean, title?:string, instructions?:string}|null} */
    this.plan = null;
    this.selectedDays = [];
    this.sessionMinutes = 30;
    this.editing = false;
  }

  async connectedCallback() {
    const saved = (await prefs.load()).fitnessPlan;
    if (saved && Array.isArray(saved.trainingDays) && Number.isFinite(saved.sessionMinutes)) {
      this.plan = saved;
      this.selectedDays = [...saved.trainingDays].sort();
      this.sessionMinutes = saved.sessionMinutes;
    }
    this.render();
  }

  render() {
    const plan = this.plan;
    const text = copy();
    const editor = this.editing ? this.renderEditor() : "";
    this.innerHTML = `
      <section class="fitness-plan-view" aria-labelledby="fitness-title">
        <header class="fitness-plan-view__header">
          <p class="fitness-plan-view__eyebrow">${text.eyebrow}</p>
          <h1 id="fitness-title">${text.title}</h1>
          <p>${text.subtitle}</p>
        </header>
        ${plan && !this.editing ? this.renderWeek(plan) : ""}
        ${!plan && !this.editing ? `
          <article class="card card--glass fitness-plan-view__empty">
            <div class="fitness-plan-view__mark" aria-hidden="true">✳</div>
            <h2>${text.emptyTitle}</h2>
            <p>${text.emptyBody}</p>
            <button class="btn btn--primary" type="button" data-create>${text.create}</button>
          </article>` : ""}
        ${!this.editing ? `<a href="#/coach">${getActiveLocale().startsWith("zh") ? "和舟舟聊聊运动安排" : "Discuss my routine with Zhouzhou"}</a>` : ""}
        ${editor}
      </section>`;

    this.querySelector("[data-create]")?.addEventListener("click", () => {
      this.editing = true;
      this.render();
    });
    this.querySelector("[data-edit]")?.addEventListener("click", () => {
      this.editing = true;
      this.render();
    });
    this.querySelector("[data-pause]")?.addEventListener("click", async () => {
      if (!this.plan) return;
      const plan = { ...this.plan, paused: !this.plan.paused };
      await prefs.save({ fitnessPlan: plan });
      this.plan = plan;
      this.render();
    });
    this.querySelectorAll("[data-rhythm]").forEach((button, i) => button.addEventListener("click", () => {
      this.selectedDays = [...RHYTHMS[i]];
      this.render();
    }));
    this.querySelectorAll("[data-weekday]").forEach((button) => {
      button.addEventListener("click", () => {
        const day = Number(button.getAttribute("data-weekday"));
        this.selectedDays = this.selectedDays.includes(day)
          ? this.selectedDays.filter((value) => value !== day)
          : [...this.selectedDays, day].sort();
        this.render();
      });
    });
    this.querySelector("[data-session-length]")?.addEventListener("change", (event) => {
      this.sessionMinutes = Number(/** @type {HTMLSelectElement} */ (event.currentTarget).value);
    });
    this.querySelector("[data-cancel]")?.addEventListener("click", () => {
      this.editing = false;
      this.selectedDays = this.plan ? [...this.plan.trainingDays] : [];
      this.sessionMinutes = this.plan?.sessionMinutes ?? 30;
      this.render();
    });
    this.querySelector("[data-save]")?.addEventListener("click", async () => {
      if (!this.selectedDays.length) return;
      const plan = {
        ...this.plan,
        paused: this.plan?.paused ?? false,
        trainingDays: [...this.selectedDays].sort(),
        sessionMinutes: this.sessionMinutes,
      };
      await prefs.save({ fitnessPlan: plan });
      this.plan = plan;
      this.editing = false;
      this.render();
    });
  }

  renderWeek(plan) {
    const text = copy();
    const days = ISO_WEEKDAYS.map((day) => {
      const training = plan.trainingDays.includes(day);
      return `<div class="fitness-day${training ? " is-training" : ""}">
        <span>${weekdayLabel(day)}</span>
        <strong>${training ? text.training : text.rest}</strong>
      </div>`;
    }).join("");
    return `<article class="card card--glass fitness-plan-view__week">
      <div class="fitness-plan-view__week-head"><div><h2>${plan.paused ? text.paused : text.thisWeek}</h2><p>${text.summary(plan.trainingDays.length, plan.sessionMinutes)}</p></div><button class="chip" type="button" data-edit>${t("action.edit")}</button></div>
      <div class="fitness-plan-view__days" ${plan.paused ? "hidden" : ""}>${days}</div>
      ${plan.title ? `<h3>${escapeHtml(plan.title)}</h3>` : ""}
      ${plan.instructions ? `<p style="white-space:pre-wrap">${escapeHtml(plan.instructions)}</p>` : ""}
      <button type="button" class="chip" data-pause>${plan.paused ? text.resume : text.pause}</button>
    </article>`;
  }

  renderEditor() {
    const text = copy();
    return `<article class="card card--glass fitness-plan-view__editor">
      <h2>${text.editorTitle}</h2>
      <div class="fitness-plan-view__weekdays">${RHYTHMS.map(days => `<button type="button" class="chip" data-rhythm aria-pressed="${days.length === this.selectedDays.length}">${text.frequency(days.length)}</button>`).join("")}</div>
      <p>${text.daysLabel}</p>
      <div class="fitness-plan-view__weekdays" role="group" aria-label="${text.daysLabel}">
        ${ISO_WEEKDAYS.map((day) => `<button class="chip${this.selectedDays.includes(day) ? " is-selected" : ""}" type="button" data-weekday="${day}" aria-pressed="${this.selectedDays.includes(day)}">${weekdayLabel(day)}</button>`).join("")}
      </div>
      <label class="fitness-plan-view__duration">${text.durationLabel}
        <select data-session-length>
          ${[...new Set([20, 30, 45, this.sessionMinutes])].sort((a,b)=>a-b).map((minutes) => `<option value="${minutes}" ${minutes === this.sessionMinutes ? "selected" : ""}>${text.minutes(minutes)}</option>`).join("")}
        </select>
      </label>
      <p class="fitness-plan-view__note">${text.optionalNote}</p>
      <div class="btn-row"><button class="btn btn--primary" type="button" data-save ${this.selectedDays.length ? "" : "disabled"}>${t("action.save")}</button><button class="btn btn--ghost" type="button" data-cancel>${t("action.cancel")}</button></div>
    </article>`;
  }
}

customElements.define("fitness-plan-view", FitnessPlanView);
