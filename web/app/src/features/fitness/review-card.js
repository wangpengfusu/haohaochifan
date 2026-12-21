// @ts-check
import { escapeHtml as esc } from "../../lib/ui/html.js";
import { openSheet } from "../../lib/ui/sheet.js";
import { showToast } from "../../lib/ui/toast.js";
import { shiftDate } from "../../lib/date.js";
import { commitMemory } from "../../lib/memory/store.js";
import { prefs } from "../../lib/db.js";
import { trainingDay } from "../../domain/queries/training-day.js";
import { dayResult, loadWeek, updateWeek, reviewSessions, trainingNote } from "./weekly-review.js";

function mealLearning(stats) {
  if (stats.state?.enabled === false) return "";
  const comparison = stats.comparison;
  if (!comparison) return '<button class="btn" data-meal-learning="meal_learning">开启本机学习 · 比较今后加班晚餐的点单方式</button>';
  if (!comparison.rows.length) return "<p>加班晚餐 · 暂无汤面点单记录</p>";
  const labels = { done:"照做", miss:"未照做", external:"门店原因", unknown:"未知" };
  const reasons = {inconvenient:"不方便",forgot:"忘了选",kitchen:"选了但没改",hard:"备注麻烦",cost:"太贵",sold:"卖完了"};
  const items = comparison.rows.map(row => {
    const success = row.remove ? "顺利" : "方便";
    const reason = row.reason === "ok" ? success : reasons[row.reason];
    const label = [row.date,row.remove ? "需备注" : "免备注",labels[row.outcome],reason].filter(Boolean).join(" · ");
    return `<li>${esc(label)}</li>`;
  }).join("");
  let html = `<p>近 28 天加班晚餐 · 汤面</p><p>${esc(comparison.summary)}</p>
    <details><summary>看这几次记录</summary><ul>${items}</ul></details>`;
  if (comparison.available) {
    html += '<p>下次加班晚餐，汤面优先免备注一次</p><button class="btn" data-meal-learning="meal_skip">撤回尝试</button>';
  } else if (comparison.eligible && stats.state.mealDecision !== comparison.key) {
    html += `<p>你提过备注容易忘或太麻烦。下次加班先看直接能点的汤面？</p>
      <div class="meal-pair"><button class="btn btn--primary" data-meal-learning="meal_trial">试一次</button>
      <button class="btn" data-meal-learning="meal_skip">照旧</button></div>`;
  }
  return html;
}

const mascot = `<span class="review-art" aria-hidden="true">
  <img src="./icons/luli.png" alt="">
  <svg class="book" viewBox="0 0 110 34" fill="none" stroke="#43644d" stroke-width="1.25" stroke-linejoin="round">
    <path d="M55 10Q34 1 8 6L13 27Q34 24 55 32Q76 24 97 27L102 6Q76 1 55 10Z" fill="#507e60"/>
    <path d="M55 10Q39 0 12 3L17 23Q42 21 55 30Q68 21 93 23L98 3Q71 0 55 10Z" fill="#fffdf1"/>
    <path d="M55 10V30M20 8Q39 7 48 13M21 12Q38 11 48 17M89 9Q76 8 62 13M88 13Q76 12 62 17" stroke="#c8cba8"/>
    <path d="M76 2V14L80 11L84 13V2Z" fill="#ffcd7a" stroke="#c4984a"/>
    <path d="M17 1C9 4 11 11 19 11S25 0 17 1ZM93 1C101 4 99 11 91 11S85 0 93 1Z" fill="#e0ece1"/>
  </svg>
</span>`;

const days = "一二三四五六日";
const dateLabel = date => {
  const [, month, day] = date.split("-");
  return Number(month) + " 月 " + Number(day) + " 日";
};

export function welcomePlan(schedule) {
  return schedule.versions.filter(v => !v.validTo).at(-1)?.source === "welcome";
}

function mark(status) {
  switch (status) {
    case "完成": case "完整记录": return "✓";
    case "部分完成": case "部分记录": return "◐";
    case "主动休息": case "未练": return "–";
    case "未记录": return "◌";
    case "待训练": return "○";
    case "禁食": return "禁";
    case "未知": return "·";
    default: return "";
  }
}

function digest(label, metric, track, hint, action, page) {
  const icon = page === "training"
    ? '<svg class="review-icon" aria-hidden="true" viewBox="0 0 24 24"><path d="m6.5 17.5 11-11M4.5 13.5l6 6m3-15 6 6m-17 5 6 6m7-19 6 6"/></svg>'
    : '<svg class="review-icon" aria-hidden="true" viewBox="0 0 24 24"><path d="M4 13h16a8 8 0 0 1-16 0Zm3 8h10M9 9c0-2 2-2 2-4m3 4c0-2 2-2 2-4"/></svg>';
  return `<section class="review-card">
    <div class="review-row"><h3>${icon} ${label}</h3><strong>${metric}</strong></div>
    <div class="review-track">${track}</div>
    <div class="review-row"><small>${esc(hint)}</small>
      <button class="review-link" data-page="${page}">${action} ›</button></div>
  </section>`;
}

function trainingDigest(sessions, editable) {
  const done = sessions.filter(s => s.status === "完成").length;
  const missing = sessions.filter(s => s.status === "未记录").length;
  const other = sessions.filter(s => s.status !== "完成");
  let hint = sessions.length ? "全部完成" : "暂无应练任务";
  if (missing) hint = missing + " 次未记录";
  else if (other.length === 1) hint = other[0].day + " · " + other[0].status;
  else if (other.length) {
    const counts = new Map();
    for (const { status } of other) counts.set(status, (counts.get(status) || 0) + 1);
    hint = [...counts].map(([status, count]) => status + " " + count).join(" · ");
  }
  const cells = sessions.map(s =>
    `<button data-date="${s.date}" data-state="${esc(s.status)}" aria-label="${s.day}，${esc(s.status)}"
       ${editable && s.status !== "待训练" ? "" : "disabled"}>${mark(s.status)} ${s.day}</button>`).join("");
  return digest("训练进度", done + " / " + sessions.length + " 次", cells, hint,
    missing && editable ? "补记训练" : "训练明细", "training");
}

function foodDigest(stats) {
  const cells = [...days].map((label, i) => {
    const status = stats.foodDays[i] || "未到";
    return `<span data-state="${status}" aria-label="周${label}，${status}">${label}<b>${mark(status)}</b></span>`;
  }).join("");
  let hint = `完整 ${stats.complete} 天 · 部分 ${stats.partial} 天`;
  if (!stats.complete && stats.partial === 1) hint = "周" + days[stats.foodDays.indexOf("部分记录")] + " · 部分记录";
  if (!stats.complete && !stats.partial) hint = stats.fasted ? "禁食 " + stats.fasted + " 天" : "暂无饮食记录";
  return digest("饮食记录", stats.recorded + " 天", cells, hint, "饮食明细", "meals");
}

function mealDetails(s, currentWeek) {
  return `<div class="review-card review-list">
    <p>完整记录 ${s.complete} 天 · 部分记录 ${s.partial} 天</p>
    <p>未知 ${s.unknown} 天 · 禁食 ${s.fasted} 天</p>
    <strong>${s.complete ? `完整日均 ${s.average} kcal（${s.complete} 天）` : "暂无完整记录"}</strong>
    </div><div class="review-card review-list">
    <p>${s.shown ? `推荐后实吃 ${s.executed}/${s.shown} · 营养待补 ${s.notes}` : "推荐后实吃 · 暂无数据"}</p>
    ${s.legacy ? `<p>含 ${s.legacy} 次旧版菜名匹配</p>` : ""}
    ${currentWeek ? mealLearning(s) : ""}</div>
    ${currentWeek ? '<button class="btn btn--primary" data-intake>查看今日摄入</button>' : ""}`;
}

function feedbackForm(item) {
  const row = item.feedback;
  const choices = (name, values, active) => values.map(value =>
    `<label><input type="radio" name="${name}" value="${value}" ${active === value ? "checked" : ""} required>
      <span>${value === "完成" ? "已完成" : value}</span></label>`).join("");
  return `<form class="review-card review-list" data-feedback>
    <fieldset><legend>这次训练怎么样？</legend>
      ${choices("status", ["完成", "部分完成", "主动休息", "未练"], item.status)}</fieldset>
    <fieldset data-active><legend>训练感受（选填）</legend>
      ${choices("fit", ["合适", "太累", "太轻松", "跳过"], row?.fit || "跳过")}</fieldset>
    <label data-active>实际分钟数（选填）<input type="number" inputmode="numeric" min="1" max="1440" name="minutes"
      value="${esc(String(row?.minutes ?? ""))}"></label>
    <label>原因（选填）<input name="reason" maxlength="140" value="${esc(row?.reason || "")}"></label>
    <button class="btn btn--primary">保存记录</button>
    ${item.status !== "未记录" || row?.fit || row?.minutes || row?.reason
      ? '<button type="button" class="btn" data-clear>恢复为未记录</button>' : ""}
  </form>`;
}

async function refresh(view) {
  const schedule = await prefs.schedule();
  if (!view.isConnected) return;
  view.schedule = schedule;
  view.plan = schedule.plan;
  view.render();
}

export function openReview(view) {
  const { week, today } = view;
  const currentWeek = today >= week && today < shiftDate(week, 7);
  const period = dateLabel(week) + " – " + dateLabel(shiftDate(week, 6)) +
    (currentWeek ? " · 截至周" + days[(new Date(today + "T12:00:00").getDay() + 6) % 7] : "");
  const sheet = openSheet({
    ariaLabel: "周回顾", className: "week-sheet", body: "",
    onClose: () => view.querySelector("[data-week-review]")?.focus({preventScroll:true}),
  });
  const root = sheet.body;
  let schedule = view.schedule;
  let sessions = [];
  let stats = null;
  let failed = false;
  let page = "week";
  let editing = null;
  let saving = false;
  let request = 0;

  function draw() {
    const welcome = welcomePlan(schedule);
    const editable = schedule.plan && !schedule.plan.paused && !welcome;
    const titles = { week:"周回顾", training:"训练明细", meals:"饮食明细" };
    const overview = !editing && page === "week";
    const title = editing ? editing.title : titles[page];
    const date = editing ? editing.day + " · " + dateLabel(editing.date) : period;
    let html = `<header class="review-row">
      ${overview ? "" : '<button aria-label="返回" data-back>‹</button>'}
      <div><h2>${esc(title)}</h2><small>${date}</small></div>
      ${overview ? mascot : ""}
      <button aria-label="关闭" data-close>×</button></header>`;
    if (editing) {
      html += feedbackForm(editing);
    } else if (overview) {
      const todayPlan = trainingDay(schedule.versions, today, dayResult(schedule, today));
      const recovery = currentWeek && editable && todayPlan.prescription?.content && !todayPlan.current;
      const [lead, note] = trainingNote(sessions, currentWeek, recovery);
      html += `<section class="review-letter" aria-live="polite"><span>Luli ♡</span>
        <strong>${esc(lead)}</strong><p>${esc(note)}</p></section>`;
      html += trainingDigest(sessions, editable);
      if (welcome) html += '<button class="btn" data-adopt>采用体验计划，开始统计训练</button>';
      if (stats) html += foodDigest(stats);
    } else if (page === "training") {
      html += '<div class="review-card">' + (sessions.length ? sessions.map(s => {
        const duration = s.feedback?.minutes ? "实际 " + s.feedback.minutes : "计划 " + s.planned;
        const canEdit = editable && s.date <= today;
        return `<button class="review-row review-day" data-date="${s.date}" ${canEdit ? "" : "disabled"}>
          <span>${s.day}　${esc(s.title)}<small>${dateLabel(s.date)} · ${esc(duration)} 分钟</small></span>
          <span>${esc(s.status)}${canEdit ? " ›" : ""}</span></button>`;
      }).join("") : "这周暂无训练安排") + "</div>";
      if (stats) html += `<p>已完成 ${stats.finished} 次 · 已反馈 ${stats.feedback} 次${stats.missing ? " · " + stats.missing + " 天历史安排未知" : ""}</p>`;
    } else if (stats) {
      html += mealDetails(stats, currentWeek);
    }
    if (!stats && !editing) html += failed ? '<button class="btn" data-retry>读取失败，点此重试</button>' : '<p>正在读取记录…</p>';
    root.innerHTML = html + '<p role="status"></p>';
    root.scrollTop = 0;
    sheet.panel.setAttribute("aria-label", title);
    root.querySelector("button")?.focus({preventScroll:true});
    if (editing) updateFields();
  }

  function updateFields() {
    const form = root.querySelector("form");
    const inactive = ["未练","主动休息"].includes(new FormData(form).get("status")?.toString());
    form.querySelectorAll("[data-active]").forEach(/** @param {HTMLElement} el */ el => el.hidden = inactive);
    const minutes = /** @type {HTMLInputElement} */ (form.querySelector('[name="minutes"]'));
    minutes.disabled = inactive;
  }
  root.addEventListener("change", updateFields);
  root.addEventListener("submit", event => {
    event.preventDefault();
    const fields = new FormData(root.querySelector("form"));
    const status = fields.get("status");
    const completed = status === "完成";
    const fit = fields.get("fit");
    void save(() => updateWeek(schedule, "feedback", editing.date, {
      completed, outcome: completed ? "" : status, reason: String(fields.get("reason")).trim(),
      fit: !fields.has("minutes") || fit === "跳过" ? "" : fit,
      minutes: Number(fields.get("minutes")) || null,
    }));
  });
  root.addEventListener("click", event => {
    const button = event.target instanceof Element && event.target.closest("button");
    if (!button || saving) return;
    const data = button.dataset;
    if ("clear" in data) {
      return void save(() => updateWeek(schedule, "feedback", editing.date, {
        completed: false, outcome: "", fit: "", reason: "", minutes: null,
      }));
    }
    if (button.closest("form")) return;
    if ("close" in data) return sheet.close();
    if ("retry" in data) return void load();
    if ("intake" in data) {
      sheet.close();
      location.hash = "#/home";
      return;
    }
    if ("adopt" in data) return void save(() => updateWeek(schedule, "adopt", today));
    if (data.mealLearning) {
      void save(async () => {
        const fresh = await loadWeek(schedule, week, today);
        if (JSON.stringify(fresh.comparison) !== JSON.stringify(stats.comparison)) throw new Error("已变化");
        await commitMemory({action:data.mealLearning,operationId:crypto.randomUUID(),
          expectedRevision:stats.state?.revision ?? 0,enabled:true,value:stats.comparison?.key});
      });
      return;
    }
    if ("back" in data) {
      if (editing) editing = null;
      else page = "week";
    } else if (data.page) page = data.page;
    else if (data.date) editing = sessions.find(s => s.date === data.date);
    draw();
  });

  async function save(action) {
    if (saving) return;
    saving = true;
    try {
      await action();
      await refresh(view);
      if (sheet.el.isConnected) {
        editing = null;
        await load();
      }
    } catch {
      root.querySelector("[role=status]").textContent = "保存失败，请刷新后核对安排和输入。";
    } finally {
      saving = false;
    }
  }

  async function load() {
    const id = ++request;
    schedule = view.schedule;
    sessions = reviewSessions(schedule, week, today);
    failed = false;
    stats = null;
    draw();
    try {
      const data = await loadWeek(schedule, week, today);
      if (id !== request || !sheet.el.isConnected) return;
      stats = data;
    } catch {
      if (id !== request) return;
      failed = true;
    }
    if (!editing && sheet.el.isConnected) draw();
  }
  void load();
}

export function bindQuickChanges(dialog, view) {
  const { schedule, today } = view;
  if (!schedule.plan || schedule.plan.paused || welcomePlan(schedule)) return;
  const next = shiftDate(today, 8 - (new Date(today + "T12:00:00").getDay() || 7));
  const dates = Array.from({length:14}, (_,i) => shiftDate(today,i)).filter(date => {
    const session = trainingDay(schedule.versions,date).current;
    return session?.prescribedContent.sessionMinutes > 15 && !dayResult(schedule,date);
  });
  const root = dialog.querySelector("[data-quick-changes]");
  root.innerHTML = `${dates.length ? `<details><summary>单次缩短至 15 分钟</summary>
    <div>${dates.map(date => `<button class="chip" data-day="${date}">${dateLabel(date)}</button>`).join("")}</div></details>` : ""}
    <button class="chip" data-hotel>下周出差 · 酒店徒手</button><div data-confirm></div>`;
  const confirmation = root.querySelector("[data-confirm]");
  root.querySelectorAll("button").forEach(button => {
    button.onclick = () => {
      if (view.saving) return;
      const date = button.dataset.day || next;
      const hotel = !button.dataset.day;
      const message = hotel ? `${next} 至 ${shiftDate(next,6)} 替换这周日程，周二、周四各 20 分钟。` :
        `${date} 仅调整这一次，热身 3 分钟、主练 9 分钟、放松 3 分钟。`;
      confirmation.innerHTML = `<p>${message}</p><button class="btn btn--primary">确认调整</button>
        <button class="btn">取消</button>`;
      confirmation.lastElementChild.onclick = () => confirmation.replaceChildren();
      confirmation.querySelector("button").onclick = async () => {
        if (view.saving) return;
        view.saving = true;
        try {
          await updateWeek(schedule, hotel ? "hotel" : "single", date);
          dialog.close();
          await refresh(view);
          showToast("已更新");
        } catch {
          confirmation.textContent = "保存失败，请重新核对安排。";
        } finally { view.saving = false; }
      };
    };
  });
}
