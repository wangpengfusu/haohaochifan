// @ts-check
import { escapeHtml } from "../lib/ui/html.js";
import { showToast } from "../lib/ui/toast.js";
import { prefs, profile, weights, bodyFat } from "../lib/db.js";
import { shiftDate, todayIso } from "../lib/date.js";
import { getActiveLocale, t } from "../lib/i18n/index.js";
import { mealGuidancePreview } from "../lib/coach-plan.js";
import { bindFitnessTrend, dailyFitnessReadings, renderFitnessProfile } from "./fitness-profile.js";

/** @typedef {import("../lib/db.js").AppPrefs["fitnessPlan"]} Plan */
const weekdays = [1, 2, 3, 4, 5, 6, 7];
const phaseLabels = ["热身", "力量", "放松"];

function copy() {
  return getActiveLocale().startsWith("zh") ? {
    title: "我的健身计划", plan: "当前计划", edit: "调整安排", frequency: "每周训练", duration: "单次时长",
    days: "天", minutes: "分钟", thisWeek: "本周训练", pastWeek: "训练历史", previous: "上一周", next: "下一周",
    count: "已完成", trained: "已练不欠", today: "今日", done: "已完成", training: "训练日", rest: "恢复日",
    view: "查看动作", empty: "这一周还没有安排", create: "和 Luli 制定计划",
    paused: "训练计划已暂停", pause: "暂停训练", resume: "恢复训练",
    complete: "标记完成", undo: "撤销完成",
    noActions: "可以和 Luli 补充这次训练的动作安排。",
    tip: "先用轻负荷把动作做稳，每组之间留一点休息时间。",
    restTip: "想动一动的话，可以轻松散步或做几下舒展。",
    name: "计划名称", instructions: "训练内容",
    failed: "保存失败，请刷新后重试。", editWithLuli: "和 Luli 修改完整计划", stages: phaseLabels, close: "关闭",
    nutrition: "饮食建议", moreAdvice: "查看更多",
  } : {
    title: "My fitness plan", plan: "Current plan", edit: "Edit schedule", frequency: "Weekly training", duration: "Session length",
    days: "days", minutes: "min", thisWeek: "This week", pastWeek: "Training history", previous: "Previous week", next: "Next week",
    count: "Completed", trained: "Done", today: "Today", done: "Done", training: "Training", rest: "Recovery",
    view: "View workout", empty: "Your week is open", create: "Create a plan with Luli",
    paused: "Training paused", pause: "Pause training", resume: "Resume training",
    complete: "Mark complete", undo: "Undo completion",
    noActions: "Ask Luli to add exercises for this session.",
    tip: "Start with a light load and leave time to rest between sets.",
    restTip: "A light walk or a little stretching is an option if you feel like moving.",
    name: "Plan name", instructions: "Workout instructions",
    failed: "Could not save. Refresh and try again.", editWithLuli: "Edit the full plan with Luli", stages: ["Warm-up", "Strength", "Cool-down"], close: "Close",
    nutrition: "Nutrition advice", moreAdvice: "Ask Luli",
  };
}

/** @param {string} instructions @param {number} order */
function readSession(instructions, order) {
  const heading = /^\s*第\s*(\d+)\s*次\s*[｜|]\s*(.+)$/gm;
  const headings = [...instructions.matchAll(heading)];
  const index = headings.findIndex(match => Number(match[1]) === order);
  if (index < 0) return null;
  const match = headings[index];
  const body = instructions.slice(match.index + match[0].length, headings[index + 1]?.index);
  const keys = /^(?:[ \t]*)(热身|力量|放松|提示)[：:]\s*/gm;
  const fields = [...body.matchAll(keys)];
  const sections = Object.fromEntries(fields.map((field, i) => [
    field[1], body.slice(field.index + field[0].length, fields[i + 1]?.index).trim(),
  ]));
  return { title: match[2].trim(), sections, body: body.trim() };
}

/** @param {string} date */
function localDate(date) {
  return new Date(`${date}T12:00:00`);
}

/** @param {string} date */
function weekStart(date) {
  return shiftDate(date, -((localDate(date).getDay() + 6) % 7));
}

export class FitnessPlanView extends HTMLElement {
  constructor() {
    super();
    /** @type {Plan} */
    this.plan = null;
    this.completed = new Set();
    this.today = todayIso();
    this.selected = this.today;
    this.week = weekStart(this.today);
    this.profileWeek = this.week;
    this.profileMetric = "weight";
    this.saving = false;
  }

  async connectedCallback() {
    const [state, user, weight, fat] = await Promise.all([prefs.load(), profile.load(), weights.all(), bodyFat.all()]);
    if (!this.isConnected) return;
    this.plan = state.fitnessPlan;
    this.completed = new Set(state.fitnessCompletedDates);
    this.bodyData = {
      user, guide: state.coachGuide,
      weightUnit: state.weightUnit === "lb" ? "lb" : "kg",
      heightUnit: state.heightUnit === "in" ? "in" : "cm",
      weight: dailyFitnessReadings(weight.map(entry => ({ date: entry.date, value: entry.weightKg })), this.today),
      fat: dailyFitnessReadings(fat.map(entry => ({
        date: entry.date, value: entry.bodyFatPercent > 1 ? entry.bodyFatPercent : entry.bodyFatPercent * 100,
      })), this.today),
    };
    this.render();
  }

  render() {
    const c = copy();
    const plan = this.plan;
    const mealGuidance = plan?.nutrition?.guidance?.trim();
    const guidancePreview = mealGuidance ? mealGuidancePreview(mealGuidance, 4, 80) : null;
    const days = [...new Set(plan?.trainingDays)].filter(day => weekdays.includes(day)).sort();
    const minutes = Math.min(180, Math.max(10, plan?.sessionMinutes ?? 30));
    this.innerHTML = `
      <section class="fitness-plan-view" aria-labelledby="fitness-title">
        <header class="fitness-plan-view__header">
          <h1 id="fitness-title">${c.title}</h1>
          ${plan ? `<button class="chip" type="button" data-edit>${c.edit}</button>` : ""}
        </header>
        ${plan ? `<section class="fitness-overview" aria-label="${c.plan}">
          <img src="./icons/luli.png" alt="">
          <p>${c.plan}</p><h2>${escapeHtml(plan.title || c.title)}</h2>
          <div class="fitness-overview__metrics">
            <button type="button" data-calendar><strong>${days.length} <small>${c.days}</small></strong>${c.frequency}<span aria-hidden="true">›</span></button>
            <button type="button" data-duration><strong>${minutes} <small>${c.minutes}</small></strong>${c.duration}<span aria-hidden="true">›</span></button>
          </div>
        </section>${this.renderWeek(days, minutes)}`
        : `<article class="card fitness-plan-view__empty"><h2>${c.empty}</h2><a class="btn btn--primary" href="#/coach?request=plan">${c.create}</a></article>`}
        ${mealGuidance && guidancePreview ? `<section class="fitness-meal-guidance" aria-labelledby="fitness-meal-title">
          <h2 id="fitness-meal-title">${c.nutrition}</h2>
          <p class="meal-guidance-copy" aria-label="${c.nutrition}">${escapeHtml(guidancePreview.text)}</p>
          <a href="#/coach?request=meal-advice">${c.moreAdvice}<span aria-hidden="true"> ›</span></a>
        </section>` : ""}
        ${renderFitnessProfile({
          ...this.bodyData, metric: this.profileMetric, week: this.profileWeek, currentWeek: weekStart(this.today),
        })}
      </section>`;
    const bodyWeek = this.querySelector(".fitness-body-week");
    if (bodyWeek) bindFitnessTrend(bodyWeek);
    this.querySelectorAll("button[data-body-metric], button[data-body-week]").forEach(/** @param {HTMLButtonElement} button */ button => {
      button.addEventListener("click", () => {
        const { bodyMetric, bodyWeek } = button.dataset;
        if (bodyMetric === this.profileMetric) return;
        if (bodyMetric) this.profileMetric = bodyMetric;
        if (bodyWeek) this.profileWeek = shiftDate(this.profileWeek, Number(bodyWeek));
        this.render();
        const selector = bodyMetric ? `[data-body-metric="${bodyMetric}"]`
          : `[data-body-week="${this.profileWeek === weekStart(this.today) ? "-7" : bodyWeek}"]`;
        /** @type {HTMLElement} */ (this.querySelector(selector))?.focus({ preventScroll: true });
      });
    });
    this.querySelector("[data-edit]")?.addEventListener("click", () => this.openEditor(days, minutes));
    this.querySelector("[data-duration]")?.addEventListener("click", () => this.openEditor(days, minutes, true));
    this.querySelector("[data-calendar]")?.addEventListener("click", () => {
      const selected = this.querySelector("[data-fitness-date][aria-pressed=true]");
      selected?.scrollIntoView({ block: "nearest" });
      /** @type {HTMLElement} */ (selected)?.focus({ preventScroll: true });
    });
    this.querySelectorAll("[data-fitness-date]").forEach(/** @param {HTMLButtonElement} button */ button => {
      button.addEventListener("click", () => {
        this.selected = button.dataset.fitnessDate;
        this.render();
        /** @type {HTMLElement} */ (this.querySelector(`[data-fitness-date="${this.selected}"]`))?.focus({ preventScroll: true });
      });
    });
    this.querySelector("[data-previous-week]")?.addEventListener("click", () => this.changeWeek(-7));
    this.querySelector("[data-next-week]")?.addEventListener("click", () => this.changeWeek(7));
    this.querySelector("[data-view-workout]")?.addEventListener("click", () => this.openWorkout(days));
  }

  /** @param {number[]} days @param {number} minutes */
  renderWeek(days, minutes) {
    const c = copy();
    const entries = weekdays.map(day => {
      const date = shiftDate(this.week, day - 1);
      return { date, day, planned: !this.plan.paused && days.includes(day), done: this.completed.has(date) };
    });
    const selected = entries.find(entry => entry.date === this.selected);
    const done = entries.filter(entry => entry.done).length;
    const total = done + entries.filter(entry => entry.planned && !entry.done).length;
    const training = selected.planned || selected.done;
    const session = readSession(this.plan.instructions || "", days.indexOf(selected.day) + 1);
    const format = new Intl.DateTimeFormat(getActiveLocale(), { month: "short", day: "numeric" });
    const label = new Intl.DateTimeFormat(getActiveLocale(), { weekday: "short" });
    const current = this.week === weekStart(this.today);
    return `<article class="card fitness-plan-view__week">
      <div class="fitness-plan-view__week-head">
        <div><h2>${this.plan.paused ? c.paused : current ? c.thisWeek : c.pastWeek}</h2>
        <p>${format.formatRange(localDate(this.week), localDate(entries[6].date))}</p></div>
        <div class="fitness-week-actions">
          <button type="button" data-previous-week aria-label="${c.previous}">‹</button>
          <button type="button" data-next-week aria-label="${c.next}" ${current ? "disabled" : ""}>›</button>
        </div>
        <div class="fitness-week-count">${c.count} <b>${done} / ${total}</b><progress value="${done}" max="${total || 1}" aria-label="${c.count}"></progress></div>
      </div>
      <div class="fitness-plan-view__days">
        ${entries.map(({date, planned, done}) => {
          const today = date === this.today;
          const badge = done && date < this.today ? c.trained : today ? (done ? c.done : c.today) : "";
          const weekday = label.format(localDate(date)).replace(/^周/, "");
          const status = done ? badge || c.done : planned ? c.training : c.rest;
          return `<button type="button" class="fitness-day${planned || done ? " is-training" : ""}" data-fitness-date="${date}"
            aria-label="${date} · ${status}" aria-pressed="${date === this.selected}" ${today ? 'aria-current="date"' : ""}>
            <span>${weekday}</span><strong>${localDate(date).getDate()}</strong>
            <small class="${badge && done && date < this.today ? "fitness-completed" : ""}">${badge || (planned ? "•" : " ")}</small>
          </button>`;
        }).join("")}
      </div>
      <div class="fitness-day-legend"><span>${c.training}</span><span>${c.rest}</span></div>
      <div class="fitness-session">
        <div><h3>${escapeHtml(training ? session?.title || c.training : c.rest)}</h3>
          ${training ? `<p>${minutes} ${c.minutes}${selected.done ? ` · ${c.done}` : ""}</p>` : ""}
        </div>
        ${training ? `<button type="button" class="btn btn--primary" data-view-workout>${c.view} <span aria-hidden="true">›</span></button>` : ""}
        <p class="fitness-luli"><img src="./icons/luli.png" alt="Luli">${escapeHtml(training ? session?.sections["提示"] || c.tip : c.restTip)}</p>
      </div>
      <a class="fitness-plan-view__pause" href="#/coach?request=${this.plan.paused ? "resume-plan" : "pause-plan"}">${this.plan.paused ? c.resume : c.pause}</a>
    </article>`;
  }

  /** @param {number} offset */
  changeWeek(offset) {
    this.week = shiftDate(this.week, offset);
    this.selected = this.week === weekStart(this.today) ? this.today : shiftDate(this.selected, offset);
    this.render();
    /** @type {HTMLElement} */ (this.querySelector(offset < 0 || this.week === weekStart(this.today) ? "[data-previous-week]" : "[data-next-week]"))?.focus({ preventScroll: true });
  }

  /** @param {string} title @param {string} content */
  dialog(title, content) {
    const dialog = document.createElement("dialog");
    dialog.className = "fitness-dialog";
    dialog.setAttribute("aria-labelledby", "fitness-dialog-title");
    dialog.innerHTML = `<header><h2 id="fitness-dialog-title">${escapeHtml(title)}</h2><form method="dialog"><button class="chip" aria-label="${copy().close}">×</button></form></header>${content}`;
    dialog.addEventListener("close", () => dialog.remove(), { once: true });
    this.append(dialog);
    dialog.showModal();
    return dialog;
  }

  /** @param {number[]} days @param {number} minutes @param {boolean} focusDuration */
  openEditor(days, minutes, focusDuration = false) {
    const c = copy();
    const expected = this.plan;
    const day = new Intl.DateTimeFormat(getActiveLocale(), { weekday: "short" });
    const dialog = this.dialog(c.edit, `
      <form data-rhythm>
        <fieldset><legend>${c.frequency}</legend><div class="fitness-editor-days">
          ${weekdays.map((n) => `<label><input type="checkbox" name="day" value="${n}" ${days.includes(n) ? "checked" : ""}><span>${day.format(localDate(shiftDate(this.week, n - 1)))}</span></label>`).join("")}
        </div></fieldset>
        <label class="fitness-duration">${c.duration} <output for="fitness-minutes">${minutes}</output> ${c.minutes}
          <input id="fitness-minutes" type="range" name="minutes" min="10" max="180" value="${minutes}">
        </label>
        <label class="fitness-editor-text">${c.name}
          <input type="text" name="title" maxlength="100" value="${escapeHtml(expected?.title ?? "")}">
        </label>
        <label class="fitness-editor-text">${c.instructions}
          <textarea name="instructions" rows="4" maxlength="5000">${escapeHtml(expected?.instructions ?? "")}</textarea>
        </label>
        <a href="#/coach?request=edit-plan">${c.editWithLuli}</a>
        <button class="btn btn--primary" type="submit">${t("action.save")}</button>
      </form>`);
    const form = /** @type {HTMLFormElement} */ (dialog.querySelector("[data-rhythm]"));
    const range = /** @type {HTMLInputElement} */ (form.elements.namedItem("minutes"));
    const titleInput = /** @type {HTMLInputElement} */ (form.elements.namedItem("title"));
    const instructionsInput = /** @type {HTMLTextAreaElement} */ (form.elements.namedItem("instructions"));
    const save = /** @type {HTMLButtonElement} */ (form.querySelector('button[type="submit"]'));
    const update = () => {
      form.querySelector("output").value = range.value;
      save.disabled = this.saving || !form.querySelector('input[type="checkbox"]:checked') ||
        !titleInput.value.trim() || !instructionsInput.value.trim();
    };
    form.addEventListener("input", update);
    form.addEventListener("submit", async event => {
      event.preventDefault();
      if (save.disabled) return;
      this.saving = true;
      update();
      try {
        const values = new FormData(form);
        this.plan = await prefs.updateFitnessPlan(expected, {
          trainingDays: values.getAll("day").map(Number),
          sessionMinutes: Number(values.get("minutes")),
          title: String(values.get("title") ?? ""),
          instructions: String(values.get("instructions") ?? ""),
        });
        dialog.close();
        this.render();
        /** @type {HTMLElement} */ (this.querySelector(focusDuration ? "[data-duration]" : "[data-edit]"))?.focus({ preventScroll: true });
      } catch {
        showToast(c.failed);
      } finally {
        this.saving = false;
        update();
      }
    });
    update();
    if (focusDuration) range.focus();
  }

  /** @param {number[]} days */
  openWorkout(days) {
    const c = copy();
    const date = this.selected;
    const order = days.indexOf((localDate(date).getDay() + 6) % 7 + 1) + 1;
    const session = readSession(this.plan.instructions || "", order);
    const phases = phaseLabels.flatMap((key, index) => session?.sections[key] ? [{ label: c.stages[index], text: session.sections[key] }] : []);
    const done = this.completed.has(date);
    const dialog = this.dialog(session?.title || c.training, `
      ${phases.length ? `<div class="fitness-phases">${phases.map(({label}, index) => `<button class="chip" type="button" data-phase="${index}" aria-pressed="${index === 0}">${label}</button>`).join("")}</div>` : ""}
      <p class="fitness-actions" aria-live="polite">${escapeHtml(phases[0]?.text || session?.body || this.plan.instructions || c.noActions)}</p>
      <p class="fitness-luli"><img src="./icons/luli.png" alt="Luli">${escapeHtml(session?.sections["提示"] || c.tip)}</p>
      ${date <= this.today ? `<button type="button" class="btn btn--primary" data-fitness-complete>${done ? c.undo : c.complete}</button>` : ""}`);
    const buttons = [...dialog.querySelectorAll("[data-phase]")];
    buttons.forEach((button, index) => button.addEventListener("click", () => {
      buttons.forEach((item, key) => item.setAttribute("aria-pressed", String(index === key)));
      dialog.querySelector(".fitness-actions").textContent = phases[index].text;
    }));
    const mark = /** @type {HTMLButtonElement} */ (dialog.querySelector("[data-fitness-complete]"));
    mark?.addEventListener("click", async () => {
      if (this.saving) return;
      this.saving = true;
      mark.disabled = true;
      try {
        this.completed = new Set(await prefs.setFitnessCompleted(date, !done));
        dialog.close();
        this.render();
        /** @type {HTMLElement} */ (this.querySelector("[data-view-workout]"))?.focus({ preventScroll: true });
      } catch {
        showToast(c.failed);
      } finally {
        mark.disabled = false;
        this.saving = false;
      }
    });
  }
}

customElements.define("fitness-plan-view", FitnessPlanView);
