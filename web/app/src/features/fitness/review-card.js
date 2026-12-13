// @ts-check
import { escapeHtml as esc } from "../../lib/ui/html.js";
import { openConfirm } from "../../lib/ui/dialog.js";
import { shiftDate } from "../../lib/date.js";
import { commitMemory } from "../../lib/memory/store.js";
import { prefs } from "../../lib/db.js";
import { trainingDay } from "../../domain/queries/training-day.js";
import { dayResult, loadWeek, updateWeek } from "./weekly-review.js";

function feedbackForm(date, done, row) {
  const options = (labels, current) => labels.map(label =>
    `<option ${label === current ? "selected" : ""}>${label}</option>`).join("");
  return `<form class="entry-form">
    <strong>${date} · ${done ? "已完成" : esc(row?.outcome || "未记录")}</strong>
    ${done ? "" : `<select name="outcome" aria-label="完成情况"><option value="">未记录</option>
      ${options(["部分完成","主动休息","未练"], row?.outcome)}</select>`}
    <label>实际分钟数（选填）<input type="number" min="1" max="1440" name="minutes" value="${row?.minutes ?? ""}"></label>
    <label>原因（选填）<input name="reason" maxlength="140" value="${esc(row?.reason ?? "")}"></label>
    <select name="fit" aria-label="感受"><option value="">跳过感受</option>
      ${options(["合适","太累","太轻松"], row?.fit)}</select>
    <button class="btn">保存这次反馈</button>
  </form>`;
}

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

export async function bindReview(root, view) {
  const { schedule, week, today, selected } = view;
  const versions = schedule.versions;
  const next = shiftDate(today, 8-(new Date(today+"T12:00:00").getDay() || 7));
  const welcome = versions.filter(v => !v.validTo).at(-1)?.source === "welcome";
  const current = trainingDay(versions,selected,dayResult(schedule,selected)).current;
  const row = schedule.feedback.get(selected);
  const dates = Array.from({length:14}, (_,i) => shiftDate(today,i)).filter(date => {
    const session = trainingDay(versions,date).current;
    return session?.prescribedContent.sessionMinutes > 15 && !dayResult(schedule,date);
  });
  const editable = Boolean(schedule.plan && !schedule.plan.paused && !welcome);
  root.innerHTML = `<h2>周回顾 · ${week} 起</h2><div data-summary></div>
    ${welcome ? '<p>体验计划 · 采用后开始统计应练次数</p><button class="btn" data-update="adopt">采用当前安排</button>' : ""}
    ${editable && current && selected <= today ? feedbackForm(selected, schedule.completed.has(selected),
      row?.id === current.id ? row : null) : ""}
    ${editable && dates.length ? `<p>只试一次 15 分钟 · 选训练日</p>
      <div class="meal-pair">${dates.map(date => `<button class="btn" data-update="single" data-date="${date}">${date}</button>`).join("")}</div>` : ""}
    ${editable ? '<button class="btn" data-update="hotel">下周出差 · 酒店徒手</button>' : ""}
    <p role="status"></p>`;
  let saving = false;
  async function save(action, date, input = null) {
    if (saving) return;
    saving = true;
    try {
      if (action === "hotel" || action === "single") {
        const hotel = action === "hotel";
        const message = hotel ? `${next} 至 ${shiftDate(next,6)} 替换这周日程，周二、周四各 20 分钟。` :
          `${date} 仅调整这一次，热身 3 分钟、主练 9 分钟、放松 3 分钟。`;
        if (!await openConfirm({title:hotel ? "酒店徒手" : "单次短版",message,confirmLabel:"确认调整",cancelLabel:"取消"})) return;
      }
      await updateWeek(schedule,action,date,input);
      view.schedule = await prefs.schedule();
      view.plan = view.schedule.plan;
      view.render();
      view.querySelector("[data-week-review] [role=status]").textContent = "已更新";
    } catch {
      root.querySelector("[role=status]").textContent = "保存失败，请重新核对安排和输入。";
    } finally { saving = false; }
  }
  root.querySelectorAll("[data-update]").forEach(button => {
    button.onclick = () => save(button.dataset.update, button.dataset.date || (button.dataset.update === "hotel" ? next : today));
  });
  root.querySelector("form")?.addEventListener("submit",event => {
    event.preventDefault();
    const fields = new FormData(event.currentTarget);
    void save("feedback",selected,{outcome:fields.get("outcome") || "", fit:fields.get("fit"),
      reason:fields.get("reason"),minutes:Number(fields.get("minutes")) || null});
  });
  const summary = root.querySelector("[data-summary]");
  try {
    const s = await loadWeek(schedule,week,today);
    const outcomes = Object.entries(s.outcomes).map(([k,v]) => esc(k)+" "+v).join(" · ");
    summary.innerHTML = `<p>记录 ${s.recorded} 天 · 完整 ${s.complete}　部分 ${s.partial}　未知 ${s.unknown}　禁食 ${s.fasted}</p>
      <strong>${s.complete ? `完整日均 ${s.average} kcal（${s.complete} 天）` : "暂无完整记录"}</strong>
      <p>${s.due ? `已完成 ${s.finished}/${s.due} · 反馈 ${s.feedback} 次` : "暂无应练任务"}</p>
      ${outcomes ? `<p>${outcomes}</p>` : ""}
      ${s.missing ? `<p>${s.missing} 天历史安排未知</p>` : ""}
      ${s.shown ? `<p>推荐后实吃 ${s.executed}/${s.shown} · 营养待补 ${s.notes}</p>` : "<p>推荐后实吃 · 暂无数据</p>"}
      ${s.legacy ? `<p>含 ${s.legacy} 次旧版菜名匹配</p>` : ""}
      ${week <= today && today < shiftDate(week,7) ? mealLearning(s) : ""}`;
    summary.querySelectorAll("[data-meal-learning]").forEach(button => {
      button.onclick = async () => {
        if (saving) return;
        saving = true;
        try {
          const fresh = await loadWeek(schedule,week,today);
          if (JSON.stringify(fresh.comparison) !== JSON.stringify(s.comparison)) throw new Error("已变化");
          await commitMemory({action:button.dataset.mealLearning,operationId:crypto.randomUUID(),
            expectedRevision:s.state?.revision ?? 0,enabled:true,value:s.comparison?.key});
          view.render();
        } catch {
          root.querySelector("[role=status]").textContent = "请刷新后重新核对本周记录。";
        } finally {
          saving = false;
        }
      };
    });
  } catch { summary.textContent = "读取失败，请重新打开。"; }
}
