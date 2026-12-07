// @ts-check
import { escapeHtml } from "../lib/ui/html.js";
import { prefs, profile } from "../lib/db.js";
import { getActiveLocale, t } from "../lib/i18n/index.js";

import { bodyFacts } from "../lib/coach-guide.js";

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
    /** @type {{trainingDays: number[], sessionMinutes: number, paused?: boolean, title?:string, instructions?:string,nutrition?:import("../lib/coach-plan.js").PlanNutrition|null}|null} */
    this.plan = null;
    this.selectedDays = [];
    this.sessionMinutes = 30;
    this.editing = false;
  }

  async connectedCallback() {
    const state = await prefs.load();
    this.guide = state.coachGuide;
    this.profile = await profile.load();
    const saved = state.fitnessPlan;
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
    const facts = this.profile ? [this.profile.heightCm ? `${this.profile.heightCm} cm` : "",
      this.profile.weightKg ? `${this.profile.weightKg} kg` : "", this.profile.bodyFatPercentage != null ? `体脂率 ${(this.profile.bodyFatPercentage*100).toFixed(1)}%` : ""].filter(Boolean).join(" · ") : bodyFacts(this.guide);
    this.innerHTML = `
      <section class="fitness-plan-view" aria-labelledby="fitness-title">
        <header class="fitness-plan-view__header">
          <p class="fitness-plan-view__eyebrow">${text.eyebrow}</p>
          <h1 id="fitness-title">${text.title}</h1>
          <p>${text.subtitle}</p>
        </header>
        <details class="home-profile-summary">
          <summary><span>个人信息</span><span>${facts ? "已填写" : "选填"}</span></summary>
          <div class="home-profile-summary__body"><p>${escapeHtml(facts || "可以随时和Luli聊聊你的身高、体重和体脂率。")}</p>
            <a href="#/coach?request=profile">和Luli更新信息</a><a href="#/progress">身体趋势</a><a href="#/settings">更多设置</a></div>
        </details>
        ${plan && !this.editing ? this.renderWeek(plan) : ""}
        ${!plan && !this.editing ? `
          <article class="card card--glass fitness-plan-view__empty">
            <div class="fitness-plan-view__mark" aria-hidden="true">✳</div>
            <h2>${text.emptyTitle}</h2>
            <p>${text.emptyBody}</p>
            <button class="btn btn--primary" type="button" data-create>${text.create}</button>
          </article>` : ""}
        ${!this.editing ? `<a href="#/coach">${getActiveLocale().startsWith("zh") ? "和Luli聊聊运动安排" : "Discuss my routine with Luli"}</a>` : ""}

      </section>`;

    this.querySelector("[data-create]")?.addEventListener("click", () => { location.hash = "#/coach?request=plan"; });
    this.querySelector("[data-edit]")?.addEventListener("click", () => { location.hash = "#/coach?request=edit-plan"; });
    this.querySelector("[data-pause]")?.addEventListener("click", () => {
      location.hash = this.plan?.paused ? "#/coach?request=resume-plan" : "#/coach?request=pause-plan";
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
      ${plan.nutrition ? `<section data-plan-nutrition><h3>饮食目标</h3><p>每天 ${plan.nutrition.calories} kcal · 蛋白质 ${plan.nutrition.proteinG} g · 碳水 ${plan.nutrition.carbsG} g · 脂肪 ${plan.nutrition.fatG} g</p><p style="white-space:pre-wrap">${escapeHtml(plan.nutrition.guidance)}</p></section>` : ""}
      ${plan.instructions ? `<p style="white-space:pre-wrap">${escapeHtml(plan.instructions)}</p>` : ""}
      <button type="button" class="chip" data-pause>${plan.paused ? text.resume : text.pause}</button>
    </article>`;
  }

}

customElements.define("fitness-plan-view", FitnessPlanView);
