// @ts-check
import { escapeHtml } from "../lib/ui/html.js";
import { localIsoDate, shiftDate } from "../lib/date.js";
import { getActiveLocale, t } from "../lib/i18n/index.js";

/** @param {{date: string, value: number}[]} readings @param {string} today */
export function dailyFitnessReadings(readings, today) {
  const days = new Map();
  for (const { date, value } of readings) {
    if (typeof date !== "string" || !Number.isFinite(value) || value <= 0) continue;
    const instant = new Date(date.length === 10 ? date + "T00:00:00" : date);
    const time = instant.getTime();
    if (!Number.isFinite(time)) continue;

    const day = localIsoDate(instant);
    const current = days.get(day);
    if (day <= today && (!current || time >= current.time)) days.set(day, { value, time });
  }
  return days;
}

function labels(locale) {
  return locale.startsWith("zh") ? {
    profile: "个人信息", weight: "体重", fat: "体脂率", height: "身高", age: "年龄", years: "岁",
    weekly: "每周变化", previous: "上一周身体数据", next: "下一周身体数据",
    compare: "较上周末次", noComparison: "缺少两周对比记录", empty: "本周暂无测量记录",
    steps: "今日步数", energy: "今日活动能量", watchUnavailable: "Apple Watch 数据在 Android 版导入和查看。",
    edit: "更新资料", trend: "身体趋势", settings: "更多设置", points: "个百分点",
  } : {
    profile: "Personal information", weight: "Weight", fat: "Body fat", height: "Height", age: "Age", years: "yr",
    weekly: "Weekly change", previous: "Previous measurement week", next: "Next measurement week",
    compare: "vs last reading of prior week", noComparison: "Readings needed in both weeks", empty: "No measurements this week",
    steps: "Steps today", energy: "Active energy today", watchUnavailable: "Import and view Apple Watch data in the Android app.",
    edit: "Update profile", trend: t("nav.progress"), settings: t("nav.settings"), points: "pp",
  };
}

/** @param {Map<string, {value: number, time: number}>} readings @param {string[]} days */
function weekPoints(readings, days) {
  return days.flatMap((day, index) => {
    const reading = readings.get(day);
    return reading ? [{ value: reading.value, index, day }] : [];
  });
}

/** @param {{value: number, index: number, day: string}[]} points */
function coordinates(points) {
  const low = Math.min(...points.map(point => point.value));
  const high = Math.max(...points.map(point => point.value));
  return points.map(point => ({
    ...point, x: (point.index + .5) * 320 / 7, y: high === low ? 34 : 58 - (point.value - low) * 48 / (high - low),
  }));
}

/** @param {ReturnType<typeof coordinates>} points @param {boolean} mini */
function plot(points, mini) {
  const selected = points.at(-1);
  if (!selected) return "";
  const firstX = points[0].x;
  const span = selected.x - firstX;
  const xAt = point => {
    if (!mini) return point.x;
    return span === 0 ? 160 : 20 + (point.x - firstX) * 280 / span;
  };
  return `<svg class="${mini ? "fitness-body-mini" : "fitness-body-chart"}" viewBox="0 0 320 68" preserveAspectRatio="none" aria-hidden="true">
    ${mini ? "" : `<path class="fitness-body-grid" d="M22.86 10H297.14 M22.86 34H297.14 M22.86 58H297.14"/>
      <line data-body-marker x1="${selected.x}" x2="${selected.x}" y1="3" y2="65"/>`}
    <polyline points="${points.map(point => xAt(point) + "," + point.y.toFixed(2)).join(" ")}" fill="none" stroke-linecap="round" stroke-linejoin="round"/>
    ${points.map(point => `<circle ${mini ? "" : `data-body-point="${point.index}" data-selected="${point.index === selected.index}"`} cx="${xAt(point)}" cy="${point.y.toFixed(2)}" r="${mini ? 9 : 4}"/>`).join("")}
  </svg>`;
}

/** @param {Element} week */
export function bindFitnessTrend(week) {
  const chart = week.querySelector("svg");
  const marker = chart?.querySelector("line");
  const readout = week.querySelector("[data-body-readout]");
  if (!chart || !marker || !readout) return;
  const buttons = Array.from(week.querySelector(".fitness-body-axis").querySelectorAll("button"));
  const points = Array.from(chart.querySelectorAll("circle[data-body-point]"), (dot, index) => ({
    dot, button: buttons[index], x: Number(dot.getAttribute("cx")),
  }));
  let active = points.at(-1);
  let pointerId = null;

  const select = point => {
    if (point === active) return;
    active?.button.setAttribute("aria-pressed", "false");
    active?.dot.setAttribute("data-selected", "false");
    point.button.setAttribute("aria-pressed", "true");
    point.dot.setAttribute("data-selected", "true");
    marker.setAttribute("x1", String(point.x));
    marker.setAttribute("x2", String(point.x));
    readout.querySelector("span").textContent = point.button.dataset.date;
    readout.querySelector("strong").textContent = point.button.dataset.measure;
    active = point;
  };

  /** @param {PointerEvent} event */
  const scrub = event => {
    const { left, width } = chart.getBoundingClientRect();
    if (!width) return;
    const x = (event.clientX - left) * 320 / width;
    select(points.reduce((nearest, point) => Math.abs(point.x - x) < Math.abs(nearest.x - x) ? point : nearest));
  };

  points.forEach(point => point.button.addEventListener("click", () => select(point)));
  chart.addEventListener("pointerdown", event => {
    if (!event.isPrimary || event.button !== 0) return;
    pointerId = event.pointerId;
    chart.setPointerCapture(pointerId);
    scrub(event);
  });
  chart.addEventListener("pointermove", event => {
    if (event.pointerId === pointerId) scrub(event);
  });
  chart.addEventListener("lostpointercapture", () => { pointerId = null; });
}

export function renderFitnessProfile({ user, guide, weightUnit, heightUnit, weight, fat, metric, week, currentWeek }) {
  const locale = getActiveLocale();
  const c = labels(locale);
  const days = Array.from({ length: 7 }, (_, index) => shiftDate(week, index));
  const lastWeek = days.map(day => shiftDate(day, -7));
  const number = new Intl.NumberFormat(locale, { maximumFractionDigits: 1 });
  const signed = new Intl.NumberFormat(locale, { maximumFractionDigits: 1, signDisplay: "exceptZero" });
  const bodyFat = user?.bodyFatPercentage == null ? guide?.fatPercent : user.bodyFatPercentage * 100;
  const latest = readings => [...readings.values()].reduce((best, entry) => !best || entry.time >= best.time ? entry : best, null)?.value;
  const kilograms = value => weightUnit === "lb" ? value * 2.20462 : value;
  const height = user?.heightCm ?? guide?.heightCm;
  const metrics = [
    { key: "weight", title: c.weight, value: latest(weight) ?? user?.weightKg ?? guide?.weightKg, readings: weight, unit: weightUnit, convert: kilograms },
    { key: "fat", title: c.fat, value: latest(fat) ?? bodyFat, readings: fat, unit: "%", convert: value => value },
  ].map(item => {
    const points = weekPoints(item.readings, days);
    const newest = points.at(-1);
    const prior = weekPoints(item.readings, lastWeek).at(-1);
    const delta = newest && prior ? signed.format(item.convert(newest.value - prior.value)) : null;
    return { ...item, points: coordinates(points), newest, delta, deltaUnit: item.key === "fat" ? c.points : item.unit };
  });
  const active = metrics.find(item => item.key === metric) ?? metrics[0];
  const measure = (value, unit) => Number.isFinite(value) ? `${number.format(value)} <small>${unit}</small>` : "—";
  const dateFormat = new Intl.DateTimeFormat(locale, { month: "short", day: "numeric" });
  const date = day => new Date(day + "T12:00:00");
  const weekday = new Intl.DateTimeFormat(locale, { weekday: "narrow" });
  const readout = value => number.format(active.convert(value)) + " " + active.unit;

  return `<section class="card fitness-body" aria-labelledby="fitness-profile-title">
    <header class="fitness-body-heading">
      <h2 id="fitness-profile-title">${c.profile}</h2>
      <div class="fitness-body-facts">
        <div><span>${c.height}</span><strong>${measure(heightUnit === "in" ? height / 2.54 : height, heightUnit)}</strong></div>
        <div><span>${c.age}</span><strong>${measure(user?.age, c.years)}</strong></div>
      </div>
    </header>
    <div class="fitness-body-metrics">
      ${metrics.map(item => `<button type="button" data-body-metric="${item.key}" aria-pressed="${item === active}" aria-controls="fitness-body-week">
        <span>${item.title}</span><strong>${measure(item.convert(item.value ?? NaN), item.unit)}</strong>
        <span class="fitness-body-metric-foot">${item.delta === null ? "" :
          `<span class="fitness-body-metric-delta" aria-label="${c.compare} ${item.delta} ${item.deltaUnit}">${item.delta} ${item.deltaUnit}</span>`}${plot(item.points, true)}</span>
      </button>`).join("")}
      <div class="fitness-watch-metric"><span>${c.steps}</span><strong>—</strong><small>Apple Watch</small></div>
      <div class="fitness-watch-metric"><span>${c.energy}</span><strong>—</strong><small>Apple Watch</small></div>
    </div>
    <div class="fitness-body-week" id="fitness-body-week" data-body-metric="${active.key}">
      <div class="fitness-body-week-head">
        <div><h3>${c.weekly} · ${active.title}</h3><p>${escapeHtml(dateFormat.formatRange(date(week), date(days[6])))}</p></div>
        <div class="fitness-week-actions">
          <button type="button" data-body-week="-7" aria-label="${c.previous}">‹</button>
          <button type="button" data-body-week="7" aria-label="${c.next}" ${week >= currentWeek ? "disabled" : ""}>›</button>
        </div>
      </div>
      ${active.newest ? `<div class="fitness-body-readout" data-body-readout aria-live="polite" aria-atomic="true">
        <span>${escapeHtml(dateFormat.format(date(active.newest.day)))}</span><strong>${escapeHtml(readout(active.newest.value))}</strong>
      </div>${plot(active.points, false)}` : `<p class="fitness-body-empty">${c.empty}</p>`}
      <div class="fitness-body-axis" dir="ltr">${days.map((day, index) => {
        const point = active.points.find(point => point.index === index);
        const label = escapeHtml(weekday.format(date(day)));
        if (!point) return `<span aria-hidden="true">${label}</span>`;
        const fullDate = escapeHtml(dateFormat.format(date(day)));
        const measure = escapeHtml(readout(point.value));
        return `<button type="button" data-body-day data-date="${fullDate}" data-measure="${measure}" aria-label="${fullDate} ${measure}" aria-pressed="${day === active.newest?.day}">${label}</button>`;
      }).join("")}</div>
      <p class="fitness-body-delta">${active.delta === null ? c.noComparison : `${c.compare} <strong>${active.delta} ${active.deltaUnit}</strong>`}</p>
    </div>
    <p class="fitness-watch-source">${c.watchUnavailable}</p>
    <div class="fitness-body-actions"><a href="#/coach?request=profile">${c.edit}</a><a href="#/progress">${c.trend}</a><a href="#/settings">${c.settings}</a></div>
  </section>`;
}
