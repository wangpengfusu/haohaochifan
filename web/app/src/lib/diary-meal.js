// @ts-check
export const MEAL_ORDER = ["breakfast", "lunch", "dinner", "late_snack", "snack"];
export const MEAL_TIMING_HINT = "早餐 05:00–10:59 · 午餐 11:00–13:59 · 晚餐 17:00–20:59 · 夜宵 21:00–04:59；其余时段为零食，也可手动标记零食。";
export function classifyMeal(time, snack = false) {
  if (snack) return "snack";
  if (!/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(time ?? "")) return "snack";
  const hour = Number(time.slice(0,2));
  if (hour >= 5 && hour < 11) return "breakfast";
  if (hour >= 11 && hour < 14) return "lunch";
  if (hour >= 17 && hour < 21) return "dinner";
  if (hour >= 21 || hour < 5) return "late_snack";
  return "snack";
}
export function mealForStorage(time, snack = false) {
  const kind=classifyMeal(time,snack);
  return kind === "snack" && !snack ? "other" : kind;
}
export function entryMeal(entry) { return classifyMeal(entry.time, entry.mealType === "snack"); }
export function mealTimeRange(entries) {
  const times = [...new Set(entries.map(e=>e.time).filter(t=>/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(t??"")))].sort();
  if (!times.length) return "时间待补";
  if (times.length === 1) return times[0];
  const minutes = time => Number(time.slice(0,2))*60 + Number(time.slice(3));
  return minutes(times.at(-1))-minutes(times[0]) <= 90 ? `${times[0]}–${times.at(-1)}` : times.slice(0,3).join(" · ") + (times.length>3 ? " …" : "");
}
export function encouragement(name, protein) {
  const result=[];
  if (/燕麦|糙米|全麦|杂粮|藜麦|荞麦|红薯|玉米/.test(name) && !/饼干|曲奇|蛋糕|糖|油炸|爆米花/.test(name)) result.push("优质碳水");
  if (protein>=10 && /蛋|豆|鱼|虾|牛肉|鸡肉|鸡胸|奶/.test(name)) result.push("补充蛋白质");
  if (/蔬菜|青菜|菠菜|西兰花|生菜|番茄|胡萝卜/.test(name)) result.push("吃到蔬菜啦");
  return result.length ? result.slice(0,2) : ["认真吃饭了"];
}

/** Today's confirmed weekly schedule is the only training context for meal feedback.
 * @param {{trainingDays: number[], paused?: boolean, nutrition?: {effectiveFrom?: string|null}|null}|null|undefined} plan
 * @param {string} date
 * @param {string} today
 * @param {import("./chompass-core/models.js").FoodEntry[]} entries
 */
export function mealPlanSupport(plan, date, today, entries) {
  if (!plan || plan.paused || date !== today || !plan.trainingDays?.length || !entries.length) return null;
  if (plan.nutrition?.effectiveFrom && date < plan.nutrition.effectiveFrom) return null;
  const day = new Date(date + "T00:00:00Z").getUTCDay() || 7;
  const protein = entries.reduce((sum, entry) => sum + (entry.proteinG || 0), 0);
  const carbs = entries.reduce((sum, entry) => sum + (entry.carbsG || 0), 0);
  if (!plan.trainingDays.includes(day)) return protein >= 10 ? "rest_protein" : "rest";
  if (protein >= 10 && carbs >= 10) return "training_both";
  if (protein >= 10) return "training_protein";
  if (carbs >= 10) return "training_carbs";
  return "training";
}
