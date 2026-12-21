// @ts-check
import { entryMeal } from "../diary-meal.js";
import { recentMeasurements, historySummary } from "../../data/queries/coach-history.js";
import { foodEntries, weights, water, getDatabase, profile as profileStore, prefs, goalJournal } from "../db.js";
import { dailyTargets, bmr, tdee } from "../chompass-core/formulas.js";
import { averageForward, resolveDayJournaled } from "../chompass-core/macro-plan.js";
import { PROVIDERS, resolveVisionModel, resolveProviderModel, assertCleartextAllowed } from "./providers.js";
import { AI_TOOLS, READ_ONLY_TOOLS, WRITE_TOOLS } from "./tools.js";
import { t } from "../i18n/index.js";
import { shiftDate, todayIso } from "../date.js";
import { resolveNutritionDay } from "../../features/fitness/history.js";
import { recentExchanges, textCost } from "../../features/coach/evidence.js";

const BASE_SYSTEM = `You are Luli: a concise, encouraging calorie and macro tracking assistant embedded in a food diary app.

Use read tools (get_diary_context, get_weight_history, get_data_summary, etc.) before estimating anything new. Don't guess totals you can look up.

When the user describes food they ate (by text or photo), estimate calories and macros and call propose_log_food. When they specifically ask to log a weight measurement or water intake, call propose_log_weight / propose_log_water. These tools never save automatically. The user always reviews and confirms.

You cannot save persistent memory directly. Summaries use only known facts. Stored changes require confirmation.

最后给用户出的计划要尽可能完整和有人味。你是Luli。自然总结用户自己说过的偏好和已确认的个人信息，已有的信息不要再问。只引用对话或资料中的事实。
已确认个人信息显示在“我的健身计划”，今日摄入只显示饮食目标和记录。介绍自己的身高、体重、体脂率时，用 propose_profile_details 摘出明确说出的数字，留给用户确认；只有明确要求记一次测量时才记录体重。
用户想制定或调整健身计划时，用 propose_fitness_plan 给出完整可修改的草案。考虑目标、可用时间、器械、偏好和限制。缺少关键条件可简短询问，也可以先给容易开始的版本并说明假设。
写清目标、训练日和每次时长，训练内容包括热身、主训练的动作与次数或时长、休息和收操，以及忙碌或状态不佳时的替代、下周如何调整。用用户的语言像教练一样说话，不训诫，不虚构经历或身体限制。
instructions 用逐场分段格式，每场以「第1次｜上肢力量」（替换序号和名称，不加书名号）开始，再各用一行「热身：」「力量：」「放松：」「提示：」填写内容。提示每场一句；使用训练次序，具体星期由日程字段展示。只有用户确认后才生效。修改时返回完整草案。
暂停或恢复训练时，同样返回完整计划草案，并设置 paused 为 true 或 false；保留饮食目标和训练内容。
制定或修改饮食、训练或综合计划必须调用 propose_fitness_plan，不能只在文字里列计划或声称已保存。返回的字段必须与文字方案一致，修改时基于当前已确认计划返回完整草案。
用户未限定只训练时，完整计划通常同时包含饮食和训练。涉及饮食目标时用 nutrition 填写每日 calories（kcal）、proteinG/carbsG/fatG（克）以及 guidance（2–3 个简短句子，合计不超过 80 个中文字符或 160 个英文字符，简单说明餐次搭配并给一个容易替换的选项，不展开解释）；宏量营养素能量需与总热量基本一致。不确定的数值先询问，不能用虚构的年龄或性别计算目标。只调整训练且没讨论饮食时可省略 nutrition，保留已确认饮食目标。
应用将在用户点击确认计划或明确发送“确认计划”后同时更新今日摄入和我的健身计划。调用工具只是生成草案，不能说已经同步；实际保存成功以应用回执为准。若上下文已有计划但用户只说确认，必须把该方案转成结构化草案供确认，不能空口回复已确认。


Keep ordinary replies brief. The fitness-plan tool must contain the complete program even when the surrounding reply is brief.`;

const MAX_TOOL_ITERATIONS = 4;

/**
 * Local-only fasting timer snapshot for the coach prompt (mirrors the Android
 * ChatService block): differ "should I eat now?" at hour 2 vs hour 15, with an
 * explicit no-claims rule (no autophagy / fat-burning zones, no medical advice).
 * Returns null when fasting is off and there is no recorded fast.
 * @param {import('../db.js').AppPrefs} p
 * @returns {string|null}
 */
export function buildFastingPromptBlock(p) {
  if (p.showFasting !== true) return null;
  const goal = p.fastingGoalHours ?? 0;
  const now = Date.now();
  let body;
  if (p.fastingStartedAt != null) {
    const started = new Date(p.fastingStartedAt).toISOString();
    const elapsed = Math.max(0, now - p.fastingStartedAt);
    body = `- Active fast: started ${started}, elapsed ${fmtFastDuration(elapsed)}, goal ${goal}h`;
  } else if (p.fastingLastEndedAt != null && p.fastingLastFastStartedAt != null) {
    const ended = new Date(p.fastingLastEndedAt).toISOString();
    const lasted = Math.max(0, p.fastingLastEndedAt - p.fastingLastFastStartedAt);
    body = `- No active fast; last fast ended ${ended}, lasted ${fmtFastDuration(lasted)}`;
  } else {
    return null;
  }
  return [
    "## Fasting (intermittent fasting tracker - user-optional, local-only)",
    body,
    "- When the user asks about eating timing, weigh elapsed time against the goal. Never claim autophagy, fat-burning zones, or health effects of fasting duration; fasting is a scheduling tool, not medical advice. Suggest a clinician for fasting-related health questions.",
  ].join("\n");
}

/**
 * Macro day-types block (#60, PWA mirror of the Android ChatService lines):
 * schedule summary + weekly average + today's day type, so "why did I gain
 * weight this week" answers against the average, not a single day's target.
 * Returns null while the plan is off or paused (keto).
 * @param {import('../chompass-core/models.js').UserProfile} profile
 * @param {string} isoToday
 * @returns {string|null}
 */
export function buildDayTypesPromptBlock(profile, isoToday) {
  const plan = profile.macroPlan;
  if (!plan || plan.enabled !== true || !plan.profiles?.length) return null;
  const base = dailyTargets(profile);
  const avg = averageForward(plan, base, isoToday);
  const schedule =
    plan.mode === "WEEKDAYS"
      ? "weekday map"
      : plan.mode === "CYCLE"
        ? `repeating cycle anchored ${plan.cycleAnchorDay ?? "?"}`
        : "manual default";
  const profiles = plan.profiles
    .map((x) => `- ${x.name}: ${x.calories} kcal, ${x.proteinG}P/${x.carbsG}C/${x.fatG}F`)
    .join("\n");
  const today = resolveDayJournaled([], plan, base, isoToday, isoToday);
  const todayLine = today.profileName
    ? `Today (${isoToday}) is a ${today.profileName}: ${today.targets.calories} kcal, ${today.targets.proteinG}P/${today.targets.carbsG}C/${today.targets.fatG}F`
    : `Today (${isoToday}) uses the base targets: ${base.calories} kcal`;
  return [
    "## Day types (different calorie/macro targets per day)",
    `- Assignment: ${schedule}. Weekly average target: ${avg.calories} kcal/day, ${avg.proteinG}P/${avg.carbsG}C/${avg.fatG}F.`,
    "- Judge single days against that day's target and whole weeks against the weekly average.",
    profiles,
    `- ${todayLine}`,
  ].join("\n");
}

/**
 * Concise default intake context (#60 phase 6 follow-up, mirrors the Android
 * ChatService intakeAverageLine): mean daily kcal + P/C/F over the last 14
 * complete logged days (today excluded), or null when there are none.
 * @param {import('../chompass-core/models.js').FoodEntry[]} entries
 * @param {string} isoToday
 * @returns {string|null}
 */
export function buildIntakeAverageBlock(entries, isoToday) {
  const days = new Map();
  for (const e of entries) {
    const day = e.date;
    if (!day || day >= isoToday || e.planned) continue;
    const acc = days.get(day) ?? { kcal: 0, p: 0, c: 0, f: 0 };
    acc.kcal += e.calories ?? 0;
    acc.p += e.proteinG ?? 0;
    acc.c += e.carbsG ?? 0;
    acc.f += e.fatG ?? 0;
    days.set(day, acc);
  }
  if (days.size === 0) return null;
  /** @param {number} window */
  const windowLine = (window) => {
    const from = shiftDate(isoToday, -window);
    const inWindow = [...days.entries()].filter(([d]) => d >= from);
    if (inWindow.length === 0) return null;
    const n = inWindow.length;
    const sum = inWindow.reduce(
      (acc, [, v]) => ({ kcal: acc.kcal + v.kcal, p: acc.p + v.p, c: acc.c + v.c, f: acc.f + v.f }),
      { kcal: 0, p: 0, c: 0, f: 0 },
    );
    const r = (x) => Math.round(x / n);
    return `- Average intake last ${window} days (${n} logged day${n === 1 ? "" : "s"}): ${Math.round(sum.kcal / n)} kcal, ${r(sum.p)}g protein, ${r(sum.c)}g carbs, ${r(sum.f)}g fat.`;
  };
  const lines = [windowLine(7), windowLine(30)].filter((x) => x != null);
  if (lines.length === 0) return null;
  return [
    "## Data available",
    ...lines,
    "- Judge intake questions against these (and, with day types, the weekly average target); use the tools for ranges and details.",
  ].join("\n");
}

/** @param {number} millis */
function fmtFastDuration(millis) {
  const totalMinutes = Math.max(0, Math.floor(millis / 60_000));
  const hours = Math.floor(totalMinutes / 60);
  const minutes = totalMinutes % 60;
  if (hours > 0 && minutes > 0) return `${hours}h ${minutes}m`;
  if (hours > 0) return `${hours}h`;
  return `${minutes}m`;
}

/**
 * @param {Object} args
 * @param {keyof typeof PROVIDERS} args.providerId
 * @param {{apiKey: string, model?: string, baseUrl?: string, reasoningEffort?: string, visionModel?: string}} args.config
 * @param {import('./providers.js').AiMessage[]} args.history
 * @param {string} args.userText
 * @param {{mimeType: string, base64: string}} [args.image]
 * @param {AbortSignal} [args.signal]
 * @param {string} [args.memoryData]
 * @param {() => Promise<void>} [args.assertContext]
 * @param {Awaited<ReturnType<typeof import("../../features/coach/context.js").prepareContext>>} [args.context]
 * @param {string[]} [args.historyIds]
 * @param {import('../db.js').AppPrefs} [args.prefsOverride] test hook
 */
export async function runCoachTurn({ providerId, config, history, userText, image, prefsOverride, signal, memoryData = "", context, historyIds = [], assertContext = async () => {} }) {
  signal?.throwIfAborted();
  const provider = PROVIDERS[providerId];
  if (!provider) throw new Error(`Unknown AI provider "${providerId}"`);

  const appPrefs = prefsOverride ?? (await prefs.load());
  // Codeberg #20 phase 2: the master AI-features switch gates the coach
  // before the system prompt (profile + diary) is assembled.
  if (appPrefs.aiFeaturesEnabled === false) throw new Error(t("errors.ai_features_disabled"));
  assertCleartextAllowed(config.baseUrl, appPrefs.allowInsecureHttp === true);
  if (image) {
    config = {
      ...config,
      model: resolveVisionModel(providerId, config.visionModel, resolveProviderModel(providerId, config.model, "primary")),
    };
  }
  let systemPrompt = BASE_SYSTEM + memoryData + "\nCurrent fitness plan and draft DATA: " + JSON.stringify({plan:context ? context.currentPlan : appPrefs.fitnessPlan ?? null,draft:appPrefs.coachPlanDraft ?? null});
  const fastingBlock = buildFastingPromptBlock(appPrefs);
  if (fastingBlock) {
    systemPrompt += `\n\n${fastingBlock}`;
  }
  if (appPrefs.userContext?.trim()) {
    systemPrompt += `\n\nUser preferences:\n${appPrefs.userContext.trim()}`;
  }
  const [prof, { versions }, journal] = await Promise.all([profileStore.load(), prefs.schedule(), goalJournal.all()]);
  const today = todayIso();
  const { dayResolved, temporary } = resolveNutritionDay(versions, prof, journal, today, today);
  systemPrompt += "\nToday's approved food targets before activity (null if unset): " + JSON.stringify(dayResolved?.targets ?? null);
  if (prof && dayResolved && !temporary) {
    const dayTypesBlock = buildDayTypesPromptBlock(prof, todayIso());
    if (dayTypesBlock) systemPrompt += `\n\n${dayTypesBlock}`;
  }
  const allEntries = context?.meals.filter(entry => !entry.planned) ?? await foodEntries.all();
  const intakeBlock = buildIntakeAverageBlock(allEntries, todayIso());
  if (intakeBlock) systemPrompt += `\n\n${intakeBlock}`;

  const toolsTokens = textCost(AI_TOOLS) + AI_TOOLS.length * 64;
  const outputReserved = 4096;
  const imageEstimate = image ? 2048 : 0;
  const textLimit = 32768 - toolsTokens - outputReserved - imageEstimate;
  const kept = recentExchanges(history, Math.min(8192, textLimit - textCost([systemPrompt, userText]) - 512));
  const dropped = history.length - kept.length;
  const timeout = AbortSignal.timeout(180000);
  const requestSignal = signal ? AbortSignal.any([signal, timeout]) : timeout;
  const toolRefs = [];
  const messages = /** @type {import('./providers.js').AiMessage[]} */ ([
    ...kept,
    { role: "user", text: userText, image },
  ]);

  for (let iteration = 0; iteration < MAX_TOOL_ITERATIONS; iteration++) {
    signal?.throwIfAborted();
    await assertContext();
    const textTokens = textCost([systemPrompt, messages.map(({image, ...row}) => row)]);
    if (textTokens > textLimit) throw new Error("本轮内容过长，请缩小查询范围后重试。");
    await context?.record(iteration, { textTokens, imageEstimate, toolsTokens, outputReserved,
      estimationMethod: "utf8-upper-v1" }, historyIds.slice(dropped), historyIds.slice(0, dropped), toolRefs);
    requestSignal.throwIfAborted();
    const response = await provider.send(config, { systemPrompt, messages, tools: AI_TOOLS, signal: requestSignal });
    requestSignal.throwIfAborted();
    await assertContext();
    await context?.check();
    const readCalls = response.toolCalls.filter((tc) => READ_ONLY_TOOLS.has(tc.name));
    const writeCalls = response.toolCalls.filter((tc) => WRITE_TOOLS.has(tc.name));

    if (writeCalls.length > 0 || response.toolCalls.length === 0) {
      messages.push({ role: "assistant", text: response.text, toolCalls: response.toolCalls });
      return { messages, text: response.text, proposals: writeCalls };
    }

    messages.push({ role: "assistant", text: response.text, toolCalls: readCalls });
    const toolResults = [];
    for (const tc of readCalls) {
      requestSignal.throwIfAborted();
      const output = await executeReadTool(tc);
      toolRefs.push("tool:" + tc.name + ":" + tc.id);
      toolResults.push({ id: tc.id, output: textCost(output) <= 16000 ? output :
        { error: "tool_result_limit", retry: "narrow date range or limit" } });
    }
    messages.push({ role: "user", toolResults });
  }

  throw new Error(t("errors.coach_tool_limit"));
}

async function executeReadTool(tc) {
  const today = todayIso();
  if (tc.name === "get_diary_context") {
    const date = tc.input?.date || today;
    const [rows, prof, journal, schedule] = await Promise.all([
      foodEntries.byDate(date),
      profileStore.load(),
      goalJournal.all(), prefs.schedule(),
    ]);
    const day = String(date).slice(0, 10);
    const targets = resolveNutritionDay(schedule.versions, prof, journal, day, today).dayResolved?.targets ?? null;
    const entries = rows.filter(row => !row.planned);
    const totals = sumMacros(entries);
    return {
      date,
      entries: entries.map(({ id, name, mealType, time, calories, proteinG, carbsG, fatG }) => ({
        id,
        name,
        mealType:entryMeal({mealType,time}),
        time,
        calories,
        proteinG,
        carbsG,
        fatG,
      })),
      totals,
      targets,
      remainingKcal: targets ? targets.calories - totals.calories : null,
    };
  }
  if (tc.name === "get_food_entries") {
    const date = tc.input?.date || today;
    const entries = await foodEntries.byDate(date);
    return { date, entries };
  }
  if (tc.name === "get_weight_history") {
    return recentMeasurements(await getDatabase(), "weights", Number(tc.input?.limit));
  }
  if (tc.name === "get_body_fat_history") {
    const rows = await recentMeasurements(await getDatabase(), "bodyFat", Number(tc.input?.limit));
    return rows.map((e) => ({
      ...e,
      bodyFatPercent: e.bodyFatPercent > 1 ? e.bodyFatPercent : e.bodyFatPercent * 100,
    }));
  }
  if (tc.name === "get_calorie_totals") {
    const end = tc.input?.endDate || today;
    const start = tc.input?.startDate || end;
    const all = await foodEntries.between(start, end);
    /** @type {Record<string, number>} */
    const byDate = {};
    for (const e of all) {
      const day = String(e.date).slice(0, 10);
      if (e.planned || day < start || day > end) continue;
      byDate[day] = (byDate[day] || 0) + e.calories;
    }
    const complete = Object.entries(byDate).filter(([d]) => d < today);
    const average =
      complete.length === 0
        ? null
        : Math.trunc(complete.reduce((s, [, kcal]) => s + kcal, 0) / complete.length);
    return {
      days_with_data: Object.keys(byDate).length,
      average_kcal_logged_days: average,
      average_denominator: complete.length,
      totals: Object.entries(byDate)
        .sort(([a], [b]) => a.localeCompare(b))
        .map(([date, kcal]) => ({ date, kcal })),
    };
  }
  if (tc.name === "get_data_summary") {
    const [prof, summary, { versions }, journal] = await Promise.all([
      profileStore.load(), historySummary(await getDatabase()), prefs.schedule(), goalJournal.all(),
    ]);
    const targets = resolveNutritionDay(versions, prof, journal, today, today).dayResolved?.targets ?? null;
    return {
      profile: prof
        ? {
            goal: prof.goal,
            ketoMode: !!prof.ketoMode,
            weightKg: prof.weightKg,
            targets,
            bmr: Math.round(bmr(prof)),
            tdee: Math.round(tdee(prof)),
          }
        : null,
      targets,
      ...summary,
    };
  }
  throw new Error(`Unknown read-only tool "${tc.name}"`);
}

function sumMacros(entries) {
  return entries.reduce(
    (acc, e) => ({
      calories: acc.calories + e.calories,
      proteinG: acc.proteinG + e.proteinG,
      carbsG: acc.carbsG + e.carbsG,
      fatG: acc.fatG + e.fatG,
    }),
    { calories: 0, proteinG: 0, carbsG: 0, fatG: 0 }
  );
}

/** Commit a confirmed weight/water proposal. Food proposals route through entry-form.js. */
export async function applyProposal(tc, options = {}) {
  if (tc.name === "propose_log_weight") {
    await weights.put({ id: crypto.randomUUID(), date: new Date().toISOString(), weightKg: tc.input.weightKg }, options);
    return;
  }
  if (tc.name === "propose_log_water") {
    await water.put({
      id: crypto.randomUUID(),
      date: tc.input.date || todayIso(),
      amountMl: tc.input.amountMl,
    }, options);
    return;
  }
  throw new Error(`applyProposal does not handle "${tc.name}"; route it through entry-form.js instead`);
}
