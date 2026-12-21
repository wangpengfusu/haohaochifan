import { test } from "node:test";
import assert from "node:assert/strict";
import { resolveNutritionDay } from "../../features/fitness/history.js";
import { exportDiary } from "../chompass-core/diary-format.js";
import { exportDiaryMarkdown } from "../chompass-core/export-text.js";
import { validatePlan, isPlanConfirmation, planConfirmationReceipt } from "../coach-plan.js";

const draft = {title:"一起慢慢开始",instructions:"热身、徒手训练、放松",trainingDays:[5,2],sessionMinutes:30,
  nutrition:{calories:2000,proteinG:120,carbsG:245,fatG:60,guidance:"三餐搭配"}};
test("combined proposal preserves exact nutritional goals for the confirmation boundary", () => {
  const plan=validatePlan(draft);
  assert.deepEqual(plan.trainingDays,[2,5]);
  assert.deepEqual(plan.nutrition,draft.nutrition);
  assert.match(planConfirmationReceipt(plan),/今日摄入.*我的健身计划/);
  assert.throws(()=>validatePlan({...draft,nutrition:{...draft.nutrition,calories:3000}}));
  assert.throws(()=>validatePlan({...draft,nutrition:{...draft.nutrition,proteinG:"120"}}));
  assert.equal(validatePlan({...draft,nutrition:null}).nutrition,null);
});
test("only unambiguous confirmation text applies a pending draft", () => {
  for(const text of ["确认计划","确认计划。","就按这个来","确认"]) assert.equal(isPlanConfirmation(text),true);
  for(const text of ["不确认计划","确认之前再改一下","确认计划了吗？","先别确认"]) assert.equal(isPlanConfirmation(text),false);
});

test("calorie bounds also apply when the macros balance", () => {
  for (const calories of [100, 1199, 1200, 6000, 6001]) {
    const nutrition = { calories, proteinG: 0, carbsG: Math.round(calories / 4), fatG: 0, guidance: "test" };
    const plan = { ...draft, nutrition };
    if ([1200, 6000].includes(calories)) assert.deepEqual(validatePlan(plan).nutrition, nutrition);
    else assert.throws(() => validatePlan(plan), /1200–6000/);
    assert.deepEqual(validatePlan(plan, { archived: true }).nutrition, nutrition);
  }
});

test("food targets follow the selected date without a profile, including temporary and missing days", () => {
  const start = "2026-12-17";
  const today = "2026-12-20";
  const meal = { ...draft.nutrition, effectiveFrom: start };
  const versions = [
    { validFrom: start, validTo: null, revision: 1, content: { ...draft, nutrition: meal } },
    { validFrom: "2026-12-18", validTo: today, revision: 2, source: "nutrition",
      content: { ...draft, nutrition: { ...meal, calories: 1800, carbsG: 195 } } },
  ];
  const targetsOn = date => resolveNutritionDay(versions, null, [], date, today).dayResolved?.targets;
  assert.equal(targetsOn("2026-12-16"), undefined);
  assert.equal(targetsOn(start).calories, 2000);
  assert.equal(targetsOn("2026-12-19").calories, 1800);
  assert.equal(targetsOn(today).calories, 2000);
  const history = [{ date: start, calories: 2100, proteinG: 120, carbsG: 270, fatG: 60 }];
  assert.equal(resolveNutritionDay(versions, null, history, start, today).dayResolved.targets.calories, 2100);
  const frozenDate = "2026-12-19";
  const frozen = [{ ...history[0], date: frozenDate }];
  assert.equal(resolveNutritionDay(versions, null, frozen, frozenDate, today).dayResolved.targets.calories, 2100);
  assert.equal(resolveNutritionDay(versions, null, frozen, frozenDate, frozenDate).dayResolved.targets.calories, 1800);
  const stale = { ...meal, calories: 100 };
  const old = [{ ...versions[0], content: { ...draft, nutrition: stale } }];
  assert.equal(resolveNutritionDay(old, null, [], today, today).dayResolved, null);
  assert.equal(resolveNutritionDay(old, { customCalories: 100 }, [], today, today).needsReview, true);
  const entries = ["2026-12-16", "2026-12-19", today].map(date => ({
    date, time: "12:00", mealType: "lunch", name: "Lunch", source: "manual",
    calories: 600, proteinG: 30, carbsG: 75, fatG: 20,
  }));
  const dateRange = { start: entries[0].date, end: today };
  const targets = Object.fromEntries(entries.map(({date}) => [date, targetsOn(date)]));
  const doc = exportDiary({ entries, targets, dateRange });
  assert.equal(doc.days[0].target_unset, true);
  assert.deepEqual(doc.days.map(day => day.remaining.calories), [0, 1200, 1400]);
  const md = exportDiaryMarkdown(entries, dateRange, targetsOn);
  assert.match(md, /600 \/ — kcal/);
  assert.match(md, /600 \/ 1800 kcal/);
  assert.match(md, /600 \/ 2000 kcal/);
});
