import { test } from "node:test";
import assert from "node:assert/strict";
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
