import test from "node:test";
import assert from "node:assert/strict";
import {applyMemoryCommand,emptyMemory} from "../memory/core.js";
import {resolveMemoryDraft,applicableAssertions} from "../memory/graph.js";
import {ateRecommendation,rankMenu,mealComparison} from "../../features/diary/meal-graph.js";
import {shiftDate} from "../date.js";

const monday = "2026-12-07";
const now = new Date(monday+"T18:00:00").getTime();
const menu = [
  {label:"牛肉面",kind:"soup",coriander:"remove",checkedPrice:"24"},
  {label:"鸡蛋面",kind:"soup",coriander:"none",checkedPrice:"26"},
  {label:"豆腐饭",kind:"other",checkedPrice:"22"},
].map((item,i) => ({...item,verified:true,id:String(i),index:i+1}));
const draft = {date:monday,menu,mealType:"dinner",overtime:true};

function apply(state,command) {
  return applyMemoryCommand(state,{operationId:"op-"+state.revision,expectedRevision:state.revision,...command},now);
}

function settings(preferences = ["工作日晚餐喜欢汤面","点面时别放芫荽"]) {
  let state = emptyMemory();
  for (const text of preferences) {
    const source = {text,evidenceId:"settings-"+state.revision,openedAt:now,zone:Intl.DateTimeFormat().resolvedOptions().timeZone};
    const decision = resolveMemoryDraft(state,source,now);
    state = apply(state,{action:"confirm_graph",draft:source,graphOutcome:decision.outcome,
      graphTargets:decision.assertion.targets,graphUntil:decision.until});
  }
  return apply(state,{action:"meal_learning",enabled:true});
}

test("match weekday dinners and check each menu before recommending a dish", () => {
  const state = settings();
  const rank = changes => rankMenu({draft:{...draft,...changes}},state,null,now);
  const first = rank({});
  assert.equal(first.draft.name,"牛肉面");
  const excludeSoup = settings(["点面时不吃汤面"]);
  assert.throws(()=>rankMenu({draft:{...draft,menu:menu.slice(0,2)}},excludeSoup,null,now),/暂无匹配项/);
  assert.equal(first.offers[0].remove,true);
  assert.equal(rankMenu(first,state,null,now).draft.name,"鸡蛋面");
  assert.equal(rank({date:"2026-12-06"}).draft.name,"豆腐饭");
  assert.equal(rank({mealType:"lunch"}).draft.name,"豆腐饭");
  assert.equal(rankMenu({draft},apply(state,{action:"enabled",enabled:false}),null,now).draft.name,"豆腐饭");
  assert.equal(applicableAssertions(state.records,"点面包吃",now).length,0);
  assert.throws(()=>rank({menu:[{...menu[0],coriander:"unknown"}]}),/香菜/);
  assert.throws(()=>rank({menu:[{...menu[0],checkedPrice:null}],budget:"24"}),/核对/);
  assert.throws(()=>rank({hot:true}),/核对/);
});

test("separate confirmed dishes from actions and compare only known results in this consent period", () => {
  const state = settings();
  const sample = (days,remove,response) => {
    const date = shiftDate(monday,-days);
    const note = {date,name:"面（小份）",pick:"order",identity:response === "cost" ? "changed" : "same",response,mealType:"dinner"};
    return {stage:"note",note,draft:note,confirmedName:note.name,selectedOffer:note.pick,
      offers:[{id:note.pick,day:date,mealType:"dinner",remove,learning:state.mealLearning}]};
  };
  const tasks = [1,2,8,9].flatMap(i=>[sample(i,false,i===1?"cost":"ok"),sample(i,true,i===1?"ok":"forgot")]);
  tasks.push(sample(4,true,"kitchen"),sample(5,true,""),sample(28,true,"forgot"));
  const stats = mealComparison(tasks,[],state,monday);
  assert.equal(stats.eligible,true);
  assert.match(stats.summary,/3\/4 · 需备注 1\/4 · 未知 1 · 门店原因 1/);
  assert.equal(ateRecommendation(sample(2,true,"forgot")),true);
  assert.equal(ateRecommendation(sample(2,true,"cost")),false);
  assert.equal(mealComparison(tasks.slice(1),[],state,monday).eligible,false);
  const paused = apply(state,{action:"meal_learning",enabled:false});
  const restarted = apply(paused,{action:"meal_learning",enabled:true});
  assert.deepEqual(mealComparison(tasks,[],restarted,monday).rows,[]);
  const trial = apply(state,{action:"meal_trial",value:stats.key});
  const history = list => mealComparison(list,[],trial,monday);
  const limited = rankMenu({draft:{...draft,budget:"22"}},trial,history(tasks),now);
  assert.equal(limited.draft.name,"豆腐饭");
  assert.equal(limited.offers[0].trial,null);
  const first = rankMenu({draft},trial,history([...tasks,limited]),now);
  assert.equal(first.draft.name,"鸡蛋面");
  assert.equal(rankMenu({draft},trial,history([...tasks,first]),now).draft.name,"牛肉面");
});
