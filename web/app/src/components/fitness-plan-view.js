// @ts-check
import { escapeHtml } from "../lib/ui/html.js";
import { showToast } from "../lib/ui/toast.js";
import { prefs, profile, weights, bodyFat } from "../lib/db.js";
import { shiftDate, todayIso } from "../lib/date.js";
import { trainingDay } from "../domain/queries/training-day.js";
import { openReview, bindQuickChanges, welcomePlan } from "../features/fitness/review-card.js";
import { dayResult, readSession, updateWeek } from "../features/fitness/weekly-review.js";
import { planOn, temporaryOn } from "../features/fitness/history.js";
import { getActiveLocale, t } from "../lib/i18n/index.js";
import { bindFitnessTrend, dailyFitnessReadings, renderFitnessProfile } from "./fitness-profile.js";

/** @typedef {import("../lib/db.js").AppPrefs["fitnessPlan"]} Plan */
const weekdays = [1, 2, 3, 4, 5, 6, 7];
const phaseLabels = ["热身", "力量", "放松"];

function reviewEntry() {
  const label = getActiveLocale().startsWith("zh") ? "周回顾" : "Week review";
  return `<button class="week-entry" type="button" data-week-review aria-haspopup="dialog">
    <svg class="review-icon" aria-hidden="true" viewBox="0 0 24 24"><path d="M4 20V11m6 9V4m6 16v-7m5 7H2" stroke-width="2.1"/></svg> ${label} <span aria-hidden="true">›</span></button>`;
}

function copy() {
  return getActiveLocale().startsWith("zh") ? {
    pending: "体验计划 · 待采用", adopt: "采用计划", preview: "训练预览", previewToday: "今天有体验训练",
    title: "我的健身计划", plan: "当前计划", edit: "调整安排", frequency: "每周训练", duration: "单次时长",
    days: "天", minutes: "分钟", thisWeek: "本周训练", pastWeek: "训练历史", previous: "上一周", next: "下一周",
    count: "已完成", trained: "已练不欠", today: "今日", done: "已完成", training: "训练日", rest: "恢复日",
    view: "查看动作", empty: "这一周还没有安排", create: "和 Luli 制定计划",
    paused: "训练计划已暂停", pause: "暂停训练", resume: "恢复训练",
    complete: "标记完成", undo: "撤销完成",
    unknown: "历史安排未知", through: "临时训练至（含当天）", permanent: "留空修改长期计划",
    replace: "设置结束日期会从今天起替换当前临时训练。",
    noActions: "可以和 Luli 补充这次训练的动作安排。",
    tip: "先用轻负荷把动作做稳，每组之间留一点休息时间。",
    restTip: "想动一动的话，可以轻松散步或做几下舒展。",
    name: "计划名称", instructions: "训练内容",
    failed: "保存失败，请刷新后重试。", editWithLuli: "和 Luli 修改完整计划", stages: phaseLabels, close: "关闭",
  } : {
    pending: "Preview · Not started", adopt: "Start plan", preview: "Workout preview", previewToday: "Try a workout today",
    title: "My fitness plan", plan: "Current plan", edit: "Edit schedule", frequency: "Weekly training", duration: "Session length",
    days: "days", minutes: "min", thisWeek: "This week", pastWeek: "Training history", previous: "Previous week", next: "Next week",
    count: "Completed", trained: "Done", today: "Today", done: "Done", training: "Training", rest: "Recovery",
    view: "View workout", empty: "Your week is open", create: "Create a plan with Luli",
    paused: "Training paused", pause: "Pause training", resume: "Resume training",
    complete: "Mark complete", undo: "Undo completion",
    unknown: "Schedule unknown", through: "Temporary training through", permanent: "Leave blank to edit the ongoing plan",
    replace: "An end date replaces the temporary schedule starting today.",
    noActions: "Ask Luli to add exercises for this session.",
    tip: "Start with a light load and leave time to rest between sets.",
    restTip: "A light walk or a little stretching is an option if you feel like moving.",
    name: "Plan name", instructions: "Workout instructions",
    failed: "Could not save. Refresh and try again.", editWithLuli: "Edit the full plan with Luli", stages: ["Warm-up", "Strength", "Cool-down"], close: "Close",
  };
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
    /** @type {Awaited<ReturnType<typeof prefs.schedule>>} */
    this.schedule = null;
    this.today = todayIso();
    this.selected = this.today;
    this.week = weekStart(this.today);
    this.profileWeek = this.week;
    this.profileMetric = "weight";
    this.saving = false;
  }

  async connectedCallback() {
    const [state, user, weight, fat, schedule] = await Promise.all([
      prefs.load(), profile.load(), weights.all(), bodyFat.all(), prefs.schedule(),
    ]);
    if (!this.isConnected) return;
    this.schedule = schedule;
    this.plan = schedule.plan;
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
    const plan = planOn(this.schedule.versions, this.today);
    const temporary = temporaryOn(this.schedule.versions, this.today);
    const pending = !temporary && welcomePlan(this.schedule);
    const weekday = new Intl.DateTimeFormat(getActiveLocale(), { weekday: "short" });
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
          <p>${pending ? c.pending : temporary ? c.through + " " + shiftDate(temporary.validTo, -1) : c.plan}</p><h2>${escapeHtml(plan.title || c.title)}</h2>
          <div class="fitness-overview__metrics">
            <button type="button" data-calendar><strong>${days.length} <small>${c.days}</small></strong>${c.frequency}<span aria-hidden="true">›</span></button>
            <button type="button" data-duration><strong>${minutes} <small>${c.minutes}</small></strong>${c.duration}<span aria-hidden="true">›</span></button>
          </div>
          ${pending ? `<div class="fitness-overview__adopt">
            <span>${days.map(day => weekday.format(localDate(shiftDate(this.week, day - 1)))).join(" · ")}</span>
            <button type="button" class="btn" data-start-plan>${c.adopt}</button>
          </div>` : ""}
        </section>${this.renderWeek()}`
        : `<article class="card fitness-plan-view__empty"><h2>${c.empty}</h2>${reviewEntry()}
          <a class="btn btn--primary" href="#/coach?request=plan">${c.create}</a></article>`}
        ${renderFitnessProfile({
          ...this.bodyData, metric: this.profileMetric, week: this.profileWeek, currentWeek: weekStart(this.today),
        })}
      </section>`;
    this.querySelector("[data-week-review]").addEventListener("click", () => openReview(this));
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
    const start = /** @type {HTMLButtonElement} */ (this.querySelector("[data-start-plan]"));
    start?.addEventListener("click", async () => {
      if (this.saving) return;
      this.saving = true;
      start.disabled = true;
      try {
        await updateWeek(this.schedule, "adopt", this.today);
        this.schedule = await prefs.schedule();
        this.plan = this.schedule.plan;
        if (this.isConnected) this.render();
      } catch {
        showToast(c.failed);
      } finally {
        this.saving = false;
        start.disabled = false;
      }
    });
    this.querySelector("[data-edit]")?.addEventListener("click", () => this.openEditor());
    this.querySelector("[data-duration]")?.addEventListener("click", () => this.openEditor(true));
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
    this.querySelector("[data-view-workout]")?.addEventListener("click", () => this.openWorkout());
  }

  renderWeek() {
    const c = copy();
    const entries = weekdays.map(day => {
      const date = shiftDate(this.week, day - 1);
      const completion = this.schedule.completed.get(date);
      const { prescription, current } = trainingDay(this.schedule.versions, date, dayResult(this.schedule,date));
      const preview = Boolean(current) && prescription?.source === "welcome";
      return { date, day, plan: prescription?.content, planned: Boolean(current) && !preview, preview, done: Boolean(completion) };
    });
    const selected = entries.find(entry => entry.date === this.selected);
    const done = entries.filter(entry => entry.planned && entry.done).length;
    const total = entries.filter(entry => entry.planned).length;
    const training = selected.planned || selected.done;
    const session = readSession(selected.plan?.instructions || "", (selected.plan?.trainingDays ?? []).indexOf(selected.day) + 1);
    const previewLabel = date => date === this.today ? c.previewToday : c.preview;
    const status = selected.preview ? previewLabel(selected.date) : selected.plan ? c.rest : c.unknown;
    const format = new Intl.DateTimeFormat(getActiveLocale(), { month: "short", day: "numeric" });
    const label = new Intl.DateTimeFormat(getActiveLocale(), { weekday: "short" });
    const current = this.week === weekStart(this.today);
    const weekTitle = this.plan.paused ? c.paused : c.thisWeek;
    return `<article class="card fitness-plan-view__week">
      <div class="fitness-plan-view__week-head">
        <h2>${current ? weekTitle : c.pastWeek}</h2>${reviewEntry()}
      </div>
      <div class="fitness-plan-view__week-head">
        <div class="fitness-week-actions">
          <button type="button" data-previous-week aria-label="${c.previous}">‹</button>
          <p>${format.formatRange(localDate(this.week), localDate(entries[6].date))}</p>
          <button type="button" data-next-week aria-label="${c.next}" ${current ? "disabled" : ""}>›</button>
        </div>
        <div class="fitness-week-count">${!total && welcomePlan(this.schedule) && current ? c.preview : entries.some(entry => entry.plan)
          ? `${c.count} <b>${done} / ${total}</b><progress value="${done}" max="${total || 1}" aria-label="${c.count}"></progress>` : c.unknown}</div>
      </div>
      <div class="fitness-plan-view__days">
        ${entries.map(({date, plan, planned, preview, done}) => {
          const today = date === this.today;
          let badge = "";
          if (today) badge = done ? c.done : c.today;
          if (done && date < this.today) badge = c.trained;
          const weekday = label.format(localDate(date)).replace(/^周/, "");
          let status = plan ? c.rest : c.unknown;
          let symbol = plan ? " " : "–";
          if (planned || preview) {
            status = preview ? previewLabel(date) : c.training;
            symbol = "•";
          }
          if (done) status = badge || c.done;
          return `<button type="button" class="fitness-day${planned || preview || done ? " is-training" : ""}" data-fitness-date="${date}"
            aria-label="${date} · ${status}" aria-pressed="${date === this.selected}" ${today ? 'aria-current="date"' : ""}>
            <span>${weekday}</span><strong>${localDate(date).getDate()}</strong>
            <small class="${badge && done && date < this.today ? "fitness-completed" : ""}">${badge || symbol}</small>
          </button>`;
        }).join("")}
      </div>
      <div class="fitness-day-legend"><span>${c.training}</span><span>${c.rest}</span></div>
      <div class="fitness-session">
        <div><h3>${escapeHtml(training && selected.plan ? session?.title || c.training : status)}</h3>
          ${(training || selected.preview) && selected.plan ? `<p>${Number(selected.plan.sessionMinutes)} ${c.minutes}${selected.done ? ` · ${c.done}` : ""}</p>` : ""}
        </div>
        ${training ? `<button type="button" class="btn btn--primary" data-view-workout>${c.view} <span aria-hidden="true">›</span></button>` : ""}
        ${selected.plan ? `<p class="fitness-luli"><img src="./icons/luli.png" alt="Luli">${escapeHtml(training || selected.preview ? session?.sections["提示"] || c.tip : c.restTip)}</p>` : ""}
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

  /** @param {boolean} focusDuration */
  openEditor(focusDuration = false) {
    const c = copy();
    const expected = this.plan;
    const expectedRevision = this.schedule.revision;
    const days = expected.trainingDays;
    const minutes = expected.sessionMinutes;
    const day = new Intl.DateTimeFormat(getActiveLocale(), { weekday: "short" });
    const dialog = this.dialog(c.edit, `
      <div data-quick-changes></div>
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
        <label class="fitness-editor-text">${c.through}
          <input type="date" name="through" min="${this.today}">
          <small>${c.permanent}. ${temporaryOn(this.schedule.versions, this.today) ? c.replace : ""}</small>
        </label>
        <a href="#/coach?request=edit-plan">${c.editWithLuli}</a>
        <button class="btn btn--primary" type="submit">${t("action.save")}</button>
      </form>`);
    bindQuickChanges(dialog, this);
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
      if (save.disabled || this.saving) return;
      this.saving = true;
      update();
      try {
        const values = new FormData(form);
        await prefs.updateFitnessPlan(expected, {
          expectedRevision, through: String(values.get("through") ?? ""),
          trainingDays: values.getAll("day").map(Number),
          sessionMinutes: Number(values.get("minutes")),
          title: String(values.get("title") ?? ""),
          instructions: String(values.get("instructions") ?? ""),
        });
        this.schedule = await prefs.schedule();
        this.plan = this.schedule.plan;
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

  openWorkout() {
    const c = copy();
    const date = this.selected;
    const plan = planOn(this.schedule.versions, date, dayResult(this.schedule,date));
    const days = plan?.trainingDays ?? [];
    const order = days.indexOf((localDate(date).getDay() + 6) % 7 + 1) + 1;
    const session = readSession(plan?.instructions || "", order);
    const phases = phaseLabels.flatMap((key, index) => session?.sections[key] ? [{ label: c.stages[index], text: session.sections[key] }] : []);
    const done = this.schedule.completed.has(date);
    const dialog = this.dialog(session?.title || c.training, `
      ${phases.length ? `<div class="fitness-phases">${phases.map(({label}, index) => `<button class="chip" type="button" data-phase="${index}" aria-pressed="${index === 0}">${label}</button>`).join("")}</div>` : ""}
      <p class="fitness-actions" aria-live="polite">${escapeHtml(phases[0]?.text || session?.body || plan?.instructions || c.noActions)}</p>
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
        await prefs.setFitnessCompleted(date, !done, this.schedule.revision);
        this.schedule = await prefs.schedule();
        this.plan = this.schedule.plan;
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
