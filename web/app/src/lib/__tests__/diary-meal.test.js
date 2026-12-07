import { test } from "node:test";
import assert from "node:assert/strict";
import { classifyMeal, mealForStorage, entryMeal, mealTimeRange, encouragement, mealPlanSupport } from "../diary-meal.js";
test("each meal window has deterministic minute boundaries including midnight",()=>{
 for(const [time,kind] of Object.entries({"00:00":"late_snack","04:59":"late_snack","05:00":"breakfast","10:59":"breakfast","11:00":"lunch","13:59":"lunch","14:00":"snack","16:59":"snack","17:00":"dinner","20:59":"dinner","21:00":"late_snack","23:59":"late_snack"})) {
  assert.equal(classifyMeal(time),kind,time);assert.equal(classifyMeal(time,true),"snack");
 }
});
test("stored category cannot override the clock except an explicitly chosen snack",()=>{
 assert.equal(entryMeal({time:"12:25",mealType:"breakfast"}),"lunch");
 assert.equal(entryMeal({time:"18:00",mealType:"snack"}),"snack");
 assert.equal(classifyMeal("25:00"),"snack");
 assert.equal(mealTimeRange([{time:"12:30"},{time:"12:10"}]),"12:10–12:30");
 assert.equal(mealTimeRange([{}]),"时间待补");
});
test("encouragement stays modest and does not label unknown food as quality carbs",()=>{
 assert.deepEqual(encouragement("燕麦鸡蛋",15),["优质碳水","补充蛋白质"]);
 assert.deepEqual(encouragement("燕麦饼干",5),["认真吃饭了"]);
 assert.deepEqual(encouragement("不明食物",0),["认真吃饭了"]);
});

test("automatic afternoon snack moves to dinner after a clock edit",()=>{
 const stored=mealForStorage("15:00");assert.equal(stored,"other");
 assert.equal(entryMeal({time:"18:00",mealType:stored}),"dinner");
 assert.equal(mealForStorage("18:00",true),"snack");
});

test("meal support uses recorded nutrients and the confirmed current-day training schedule", () => {
  const today = "2026-12-07";
  const foods = [{proteinG: 15, carbsG: 25}];
  const plan = {trainingDays: [1], paused: false};
  assert.equal(mealPlanSupport(plan, today, today, foods), "training_both");
  assert.equal(mealPlanSupport(plan, today, today, [{proteinG: 0, carbsG: 25}]), "training_carbs");
  assert.equal(mealPlanSupport({...plan, trainingDays: [2]}, today, today, foods), "rest_protein");
  assert.equal(mealPlanSupport({...plan, paused: true}, today, today, foods), null);
  assert.equal(mealPlanSupport(plan, "2026-12-06", today, foods), null);
  assert.equal(mealPlanSupport(null, today, today, foods), null);
});
