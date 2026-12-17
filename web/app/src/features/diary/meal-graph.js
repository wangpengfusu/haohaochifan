// @ts-check
import { activeMemories } from "../../lib/memory/core.js";
import { applicableAssertions } from "../../lib/memory/graph.js";
import { localIsoDate, shiftDate } from "../../lib/date.js";

export function minor(value) {
  if (!/^[0-9]{1,6}([.][0-9]{1,2})?$/.test(String(value).trim())) return null;
  return Math.round(Number(value) * 100);
}

export function menuKey(state, now) {
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  return [state.revision,localIsoDate(new Date(now)),zone,activeMemories(state,now).length].join(":");
}

export function choose(d, selected) {
  const item = d.menu[selected];
  const money = String(item.raw ?? "").trim().replace(/^[¥￥]|元$/g,"").trim();
  return { ...d, name:item.label, selected, pick:null, identity:"", response:"",
    priceSource:item.priceSource ?? "菜单第 "+Number(item.index)+" 项", verifiedAt:item.checkedAt ?? null,
    price:item.checkedPrice ?? (minor(money) !== null ? money : ""), checked:minor(item.checkedPrice) !== null,
    food:null, base:null, calories:"", proteinG:"", carbsG:"", fatG:"" };
}

export function offerFor(task) {
  return task.offers?.find(offer => offer.id === task.selectedOffer);
}

export function ateRecommendation(task, food) {
  let name;
  if (task.stage === "note") name = (task.note ?? task.draft).name.trim();
  if (task.stage === "eaten" && food && !food.planned) name = food.name;
  if (!name) return false;
  if (!task.offers?.length) return name === task.recommended;
  const logged = task.note ?? task.draft;
  return Boolean(offerFor(task)) && name === task.confirmedName &&
    logged.pick === task.selectedOffer && logged.identity === "same";
}

function outcome(task, food, offer, reason) {
  if (task.stage === "closed" && reason === "miss") return "miss";
  if (!["note","eaten"].includes(task.stage)) return "unknown";
  const record = task.stage === "eaten" ? food : task.note;
  if (!record || record.date !== offer.day || record.mealType !== offer.mealType) return "unknown";
  if (task.stage === "eaten" && (food.planned || food.name !== task.confirmedName)) return "unknown";
  if (["sold","kitchen"].includes(reason)) return "external";
  if (!ateRecommendation(task,food) || ["forgot","hard"].includes(reason)) return "miss";
  return !offer.remove || reason === "ok" ? "done" : "unknown";
}

function enough(group) {
  const weeks = group.map(row => shiftDate(row.date, 1 - (new Date(row.date+"T12:00:00").getDay() || 7)));
  return group.length >= 4 && new Set(weeks).size >= 2;
}

export function learningOffer(task, learning, start, today) {
  if (!learning) return;
  const offer = offerFor(task);
  if (offer?.learning === learning && offer.day >= start && offer.day <= today) return offer;
}

export function mealComparison(tasks, entries, state, today) {
  const start = shiftDate(today, -27);
  const linked = new Map(entries.map(row => [row.id, row]));
  const used = state.mealTrial && tasks.some(t => t.offers?.some(offer => offer.trial === state.mealTrial));
  const rows = [];
  for (const task of tasks) {
    const offer = learningOffer(task, state.enabled && state.mealLearning, start, today);
    if (!offer) continue;
    const reason = task.stage === "planned" ? "" : (task.note ?? task.draft).response;
    const result = outcome(task,linked.get(task.entryId),offer,reason);
    rows.push({date:offer.day, remove:offer.remove, reason:result === "unknown" ? "" : reason, outcome:result});
  }
  rows.sort((a,b) => b.date.localeCompare(a.date));
  const known = rows.filter(row => ["done","miss"].includes(row.outcome));
  const direct = known.filter(row => !row.remove);
  const modify = known.filter(row => row.remove);
  const directDone = direct.filter(row => row.outcome === "done").length;
  const modifyDone = modify.filter(row => row.outcome === "done").length;
  const unknown = rows.filter(row => row.outcome === "unknown").length;
  const external = rows.filter(row => row.outcome === "external").length;
  const eligible = enough(direct) && enough(modify) && directDone * modify.length > modifyDone * direct.length &&
    modify.some(row => ["forgot","hard"].includes(row.reason));
  const key = [direct.length, directDone, modify.length, modifyDone, known[0]?.date].join("-");
  const available = eligible && state.mealDecision === key && !used && Boolean(state.mealTrial);
  const ratio = (done,total) => total ? done + "/" + total : "暂无";
  const summary = `免备注照做 ${ratio(directDone,direct.length)} · 需备注 ${ratio(modifyDone,modify.length)} · 未知 ${unknown} · 门店原因 ${external}`;
  return { rows, eligible, key, available, summary };
}

export function rankMenu(task, state, history, now) {
  const d = task.draft;
  const today = localIsoDate(new Date(now));
  const budget = minor(d.budget);
  if (String(d.budget ?? "").trim() && budget === null) throw new Error("请先核对预算");
  const meal = {breakfast:"早餐",lunch:"午餐",dinner:"晚餐"}[d.mealType] ?? "";
  const weekday = new Date(d.date+"T12:00:00").getDay();
  const period = weekday >= 1 && weekday <= 5 ? "工作日" : "周末";
  const active = activeMemories(state,now).filter(row => !row.until || d.date === today);
  const query = (d.date === today ? "今天" : "") + period + meal + "选餐";
  const general = applicableAssertions(active,query,now);
  const noodles = applicableAssertions(active,query+"点面",now);
  const legacy = active.some(row => row.key === "点面时的香菜" && row.value === "点面时不加香菜" && row.domain === "food");
  const soup = noodles.find(row => row.assertion?.concept === "soup_noodles")?.assertion?.value;
  const key = menuKey(state,now);
  const previous = task.offers?.find(offer => offer.id === d.pick && offer.memoryKey === key);
  let needsEvidence = false;
  const choices = [];
  for (const [index,item] of (d.menu ?? []).entries()) {
    const price = minor(item.checkedPrice);
    if (!item.verified || !item.id || item.id === previous?.candidateId ||
        !["soup","noodles","other"].includes(item.kind) || d.hot && item.hot !== true ||
        budget !== null && (price === null || price > budget)) continue;
    const isNoodle = ["soup","noodles"].includes(item.kind);
    if (item.kind === "soup" && soup === "avoid") continue;
    const rules = isNoodle ? noodles : general;
    const avoid = (isNoodle && legacy) || rules.some(row => row.assertion?.concept === "coriander_leaf" && row.assertion.value === "avoid");
    if (avoid && !["none","remove"].includes(item.coriander)) {
      if (!item.coriander || item.coriander === "unknown") needsEvidence = true;
      continue;
    }
    choices.push({index, price:price ?? Number.MAX_SAFE_INTEGER, preferred:item.kind === "soup" && soup === "prefer",
      avoid, remove:avoid && item.coriander === "remove"});
  }
  if (!choices.length && needsEvidence) throw new Error("请核对这家店是否放香菜，能否去掉。");
  if (!choices.length && previous) throw new Error("暂无其他已核对的匹配项，可改条件或手选。");
  if (!choices.length) throw new Error("请核对菜类、配料、冷热和预算，暂无匹配项，也可手选。");
  const peers = choices.some(row => row.preferred) ? choices.filter(row => row.preferred) : choices;
  const overtime = d.overtime && d.mealType === "dinner";
  const tryDirect = overtime && d.date === today && history?.available &&
    peers.every(row => row.avoid && d.menu[row.index].kind === "soup") &&
    peers.some(row => row.remove) && peers.some(row => !row.remove);
  const best = peers.sort((a,b) => (tryDirect ? Number(a.remove) - Number(b.remove) : 0) ||
    a.price - b.price || a.index - b.index)[0];
  const item = d.menu[best.index];
  const learning = state.enabled && overtime && item.kind === "soup" && best.avoid ? state.mealLearning : null;
  const offer = {id:crypto.randomUUID(),candidateId:item.id, day:d.date, mealType:d.mealType,
    memoryKey:key, preferSoup:best.preferred, avoid:best.avoid, remove:best.remove,
    learning, trial:tryDirect ? state.mealTrial : null, shownAt:now};
  const chosen = d.selected === best.index && d.name === item.label ? d : choose(d,best.index);
  return {...task, draft:{...chosen,pick:offer.id,identity:"same",response:""},
    offers:[...(task.offers ?? []),offer], shownAt:task.shownAt ?? now};
}

export function explanation(offer) {
  const facts = [];
  if (offer.preferSoup) facts.push("符合你喜欢的汤面");
  if (offer.avoid) facts.push(offer.remove ? "点单请选去香菜（芫荽）" : "已核对默认不放香菜");
  facts.push(offer.trial ? "加班试一次，优先免备注" : "同等条件按已核价、菜单顺序选");
  return facts.join(" · ");
}
