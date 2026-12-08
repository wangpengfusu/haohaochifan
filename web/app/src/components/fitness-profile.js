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
    edit: "更新资料", trend: "身体趋势", settings: "更多设置", points: "个百分点",
  } : {
    profile: "Personal information", weight: "Weight", fat: "Body fat", height: "Height", age: "Age", years: "yr",
    weekly: "Weekly change", previous: "Previous measurement week", next: "Next measurement week",
    compare: "vs last reading of prior week", noComparison: "Readings needed in both weeks", empty: "No measurements this week",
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
function plot(points, format, color) {
  if (!points.length) return "";
  const low = Math.min(...points.map(point => point.value));
  const high = Math.max(...points.map(point => point.value));
  const coordinates = points.map(point => ({
    ...point, x: (point.index + .5) * 320 / 7, y: high === low ? 34 : 58 - (point.value - low) * 48 / (high - low),
  }));
  const description = points.map(({ day, value }) => day + " " + format(value)).join(", ");
  return `<svg class="fitness-body-chart" viewBox="0 0 320 68" preserveAspectRatio="none" role="img" aria-label="${escapeHtml(description)}">
    <path class="fitness-body-grid" d="M22.86 10H297.14 M22.86 34H297.14 M22.86 58H297.14"/>
    <polyline points="${coordinates.map(({ x, y }) => x + "," + y.toFixed(2)).join(" ")}" fill="none" stroke="${color}" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"/>
    ${coordinates.map(({ x, y, value }) => `<circle cx="${x}" cy="${y.toFixed(2)}" r="3.8" fill="${color}"><title>${escapeHtml(format(value))}</title></circle>`).join("")}
  </svg>`;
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
    { key: "weight", title: c.weight, value: latest(weight) ?? user?.weightKg ?? guide?.weightKg, readings: weight, unit: weightUnit, convert: kilograms, color: "var(--fitness-weight-line)" },
    { key: "fat", title: c.fat, value: latest(fat) ?? bodyFat, readings: fat, unit: "%", convert: value => value, color: "var(--fitness-fat-line)" },
  ];
  const active = metrics.find(item => item.key === metric) ?? metrics[0];
  const points = weekPoints(active.readings, days);
  const newest = points.at(-1);
  const prior = weekPoints(active.readings, lastWeek).at(-1);
  const delta = newest && prior ? signed.format(active.convert(newest.value - prior.value)) : null;
  const measure = (value, unit) => Number.isFinite(value) ? `${number.format(value)} <small>${unit}</small>` : "—";
  const dateFormat = new Intl.DateTimeFormat(locale, { month: "short", day: "numeric" });
  const date = day => new Date(day + "T12:00:00");
  const weekday = new Intl.DateTimeFormat(locale, { weekday: "narrow" });

  return `<section class="card fitness-body" aria-labelledby="fitness-profile-title">
    <h2 id="fitness-profile-title">${c.profile}</h2>
    <div class="fitness-body-metrics">
      ${metrics.map(item => `<button type="button" data-body-metric="${item.key}" aria-pressed="${item.key === metric}">
        <span>${item.title}</span><strong>${measure(item.convert(item.value ?? NaN), item.unit)}</strong>
      </button>`).join("")}
      <div><span>${c.height}</span><strong>${measure(heightUnit === "in" ? height / 2.54 : height, heightUnit)}</strong></div>
      <div><span>${c.age}</span><strong>${measure(user?.age, c.years)}</strong></div>
    </div>
    <div class="fitness-body-week">
      <div class="fitness-body-week-head">
        <div><h3>${c.weekly} · ${active.title}</h3><p>${escapeHtml(dateFormat.formatRange(date(week), date(days[6])))}</p></div>
        <div class="fitness-week-actions">
          <button type="button" data-body-week="-7" aria-label="${c.previous}">‹</button>
          <button type="button" data-body-week="7" aria-label="${c.next}" ${week >= currentWeek ? "disabled" : ""}>›</button>
        </div>
      </div>
      ${points.length ? plot(points, value => number.format(active.convert(value)) + " " + active.unit, active.color) : `<p class="fitness-body-empty">${c.empty}</p>`}
      <div class="fitness-body-axis" aria-hidden="true">${days.map(day => `<span>${escapeHtml(weekday.format(date(day)))}</span>`).join("")}</div>
      <p class="fitness-body-delta">${delta === null ? c.noComparison : `${c.compare} <strong>${delta} ${metric === "fat" ? c.points : active.unit}</strong>`}</p>
    </div>
    <div class="fitness-body-actions"><a href="#/coach?request=profile">${c.edit}</a><a href="#/progress">${c.trend}</a><a href="#/settings">${c.settings}</a></div>
  </section>`;
}
