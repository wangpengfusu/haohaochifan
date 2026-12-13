// @ts-check

/** @typedef {{concept:string,predicate:string,value:string,scope:string,evidenceId:string,validFrom:number,zone:string|null,relation:string,targets:string[],policyVersion:number}} Assertion */
/** @typedef {{text:string,evidenceId:string,openedAt:number,zone:string}} GraphDraft */
/** @typedef {{outcome:string,message:string,assertion?:Assertion,until?:number|null}} GraphDecision */
/** @typedef {import('./core.js').Memory} Memory */
/** @typedef {import('./core.js').MemoryState} MemoryState */

const foods = [
  {id:"coriander_leaf", label:"香菜", aliases:["香菜", "芫荽"]},
  {id:"scallion", label:"葱", aliases:["葱", "青葱", "小葱"]},
  {id:"soup_noodles", label:"汤面", aliases:["汤面"]},
  {id:"ginger", label:"姜", aliases:["姜", "生姜"]},
];
const directivePattern = /^(?:请)?(?:帮我)?(?:记住|记一下)[：:，, ]*/;
const expression = /^(?!我我)(?:我)?(今天|今晚|以后|从今以后|最近|这几天)?(工作日晚餐|工作日晚饭|点面时|点面|工作日|周末|早餐|早饭|午餐|午饭|晚餐|晚饭)?(?:我)?(?:都)?(别放|不要放|不放|不加|不喜欢|喜欢吃|喜欢|不吃|想吃|可以吃)(\p{Script=Han}{1,12})[。！!]?$/u;
const risk = /过敏|医嘱|医生.{0,6}(不让|要求|建议|说)|不能吃|忌口|allerg/i;
const futureQuery = /明天|后天|下[周星期月]|未来|以后|昨天|前天|上[周星期月]|过去|直到|\d{1,4}[-月/]/;
const foodQuery = /吃|餐|饭|食|菜|外卖|辣|营养|口味|芫荽|葱|姜|点面|汤面|面条|牛肉面|鸡蛋面|拌面|炒面|拉面/;
const levels = {辣:"none", 微辣:"mild", 中辣:"medium", 重辣:"hot"};
const scopes = {工作日晚餐:"weekday_dinner",工作日晚饭:"weekday_dinner",点面:"noodles",点面时:"noodles",工作日:"weekdays", 周末:"weekends", 早餐:"breakfast", 早饭:"breakfast", 午餐:"lunch", 午饭:"lunch", 晚餐:"dinner", 晚饭:"dinner", 今晚:"dinner"};
const scopeNames = {weekday_dinner:"工作日晚餐",noodles:"点面时",weekdays:"周一至周五", weekends:"周六和周日", breakfast:"早餐", lunch:"午餐", dinner:"晚餐"};
const valueNames = {prefer:"喜欢",none:"不吃辣", mild:"接受微辣", medium:"接受中辣", hot:"接受重辣", avoid:"避免", accept:"接受"};

const unclear = () => ({outcome:"clarify", message:"我还不能确定这条偏好的对象、范围或期限。可以试试「我不吃香菜」「以后晚饭可以吃微辣」或「今晚想吃微辣」。"});
function overlaps(left, right) {
  if (left === right || [left,right].some(scope => ["any","noodles"].includes(scope))) return true;
  if (left === "weekday_dinner") return ["weekdays","dinner"].includes(right);
  if (right === "weekday_dinner") return ["weekdays","dinner"].includes(left);
  return ["weekdays","weekends"].includes(left) !== ["weekdays","weekends"].includes(right);
}
const legacyLabels = concept => concept==="spice" ? ["辣度","辣","微辣","中辣","重辣"] : foods.find(food=>food.id===concept)?.aliases ?? [];
const legacyOverlap = (concept,key,value,domain) => ["food","general",undefined].includes(domain) &&
  ((concept==="spice" && risk.test(key+" "+value) && (key+value).includes("辣")) ||
    legacyLabels(concept).some(label=>key.trim()===label ||
      (label.length>1 && (key.includes(label) || value.includes(label))) || expression.exec(value.trim())?.[4]===label));

/** @param {Memory[]} rows */
export function manualGraphOverlap(rows,key,value,domain,now) {
  return rows.some(row=>row.status==="active" && (row.until==null || row.until>now) && row.assertion &&
    legacyOverlap(row.assertion.concept,key,value,domain));
}

/** @param {Assertion} assertion */
export function assertionLabel(assertion) {
  return (scopeNames[assertion.scope] ?? "") + valueNames[assertion.value] + (foods.find(food=>food.id===assertion.concept)?.label ?? "");
}

/** @param {Assertion} assertion */
export function assertionKey(assertion) {
  return assertion.concept==="spice" ? "辣度" : (foods.find(food=>food.id===assertion.concept)?.label ?? "");
}

function localMemoryDayEnd(openedAt) {
  const end = new Date(openedAt);
  end.setHours(24,0,0,0);
  return end.getTime();
}

/** @param {MemoryState} state @param {GraphDraft} draft @param {number} now @returns {GraphDecision|null} */
export function resolveMemoryDraft(state, draft, now) {
  if (!draft || typeof draft.text!=="string" || draft.text.length>400 || !draft.evidenceId?.trim() ||
      draft.evidenceId.length>80 || !Number.isSafeInteger(draft.openedAt)) return null;
  const raw = draft.text.trim();
  const directive = directivePattern.test(raw);
  const text = raw.replace(directivePattern,"").replaceAll(" ","");
  if (risk.test(text) && (directive || text.startsWith("我"))) {
    return {outcome:"safety",message:"这可能涉及健康限制。Luli 不会把它当作普通偏好保存，也不会用一次想吃的说法撤销已有约束。"};
  }
  const match = expression.exec(text);
  if (!match) return directive ? unclear() : null;
  const [,time="",scopeText="",action,target] = match;
  const food = foods.find(entry=>entry.aliases.includes(target));
  const level = levels[target];
  let value;
  const removal = ["别放","不要放","不放","不加"].includes(action);
  if (removal && (!food || food.id === "soup_noodles")) return directive ? unclear() : null;
  if (food?.id === "soup_noodles" && ["喜欢","喜欢吃","想吃"].includes(action)) value = "prefer";
  else if (food && (removal || ["不喜欢","不吃"].includes(action))) value = "avoid";
  else if (food && ["喜欢","喜欢吃","想吃","可以吃"].includes(action)) value = "accept";
  else if (target==="辣" && ["不吃","不喜欢"].includes(action)) value = "none";
  else if (level && level!=="none" && ["想吃","可以吃","喜欢","喜欢吃"].includes(action)) value = level;
  else return directive ? unclear() : null;
  const short = ["今天","今晚"].includes(time);
  if (!directive && !text.startsWith("我") && !short && !["工作日晚餐","工作日晚饭","点面","点面时"].includes(scopeText) && !["以后","从今以后"].includes(time)) return null;
  const unclearTime = ["最近","这几天"].includes(time);
  const intention = ["想吃","可以吃"].includes(action);
  const permanent = ["以后","从今以后"].includes(time);
  const scope = scopes[scopeText || (time==="今晚" ? "今晚" : "")] ?? "any";
  if ((time==="今晚" && scope!=="dinner") || (short && ["weekdays","weekends","weekday_dinner"].includes(scope))) return unclear();
  const until = short ? localMemoryDayEnd(draft.openedAt) : null;
  let predicate = food ? "ingredient_choice" : "spice_choice";
  if (food?.id === "soup_noodles") predicate = "dish_choice";
  const concept = food?.id ?? "spice";
  /** @type {Assertion} */
  const candidate = {concept,predicate,value,scope,evidenceId:draft.evidenceId,validFrom:draft.openedAt,zone:short?draft.zone:null,relation:"add",targets:[],policyVersion:1};
  if (!state.enabled || now<draft.openedAt || (until!==null && (until<=now || draft.zone!==Intl.DateTimeFormat().resolvedOptions().timeZone))) {
    return {outcome:"unavailable",message:"记忆引用已关闭或这条安排已过期，没有保存。"};
  }
  const current = state.records.filter(row=>row.status==="active" && (row.until==null || row.until>now));
  const related = current.filter(row=>row.assertion?.concept===concept && row.assertion.predicate===predicate);
  if (current.some(row=>!row.assertion && legacyOverlap(concept,row.key,row.value,row.domain))) {
    return {outcome:"clarify",message:"已有同主题的旧版手动记忆。请先到「设置 → 记忆管理」核对。"};
  }
  const overlapping = related.filter(row=>overlaps(row.assertion.scope,scope));
  const conflicting = overlapping.filter(row=>row.assertion.value!==value);
  const differentScope = conflicting.some(row=>row.assertion.scope!==scope);
  const blocked = overlapping.some(row=>row.paused);
  const matchingPhase = overlapping.some(row=>row.kind==="phase");
  if (unclearTime) return {outcome:"clarify",message:"「最近」没有明确结束日期。你是只想这次参考，还是要保存到某一天？"};
  if (!short && intention && !permanent) return {outcome:"turn",message:"这可以作为本轮意向，不会更改长期记忆。"};
  if (blocked) return {outcome:"clarify",message:"存在已暂停的同主题记忆。请到「设置 → 记忆管理」核对。"};
  if (short && conflicting.some(row=>row.kind==="phase")) return unclear();
  if (!short && conflicting.length && (!permanent || differentScope || matchingPhase)) {
    return {outcome:"clarify",message:"新说法与已有偏好不同。若要长期修改，请明确说「以后」，并使用一致的餐次或场景；否则不会改写。"};
  }
  const sameKind = short ? "phase" : "preference";
  if (overlapping.some(row=>row.kind===sameKind && row.assertion.scope===scope && row.assertion.value===value && row.until===until)) {
    return {outcome:"duplicate",message:"这条偏好已存在，不重复保存。"};
  }
  let relation = related.length ? "coexist" : "add";
  let reason = "确认后保存为长期偏好：";
  if (short && conflicting.length) {
    relation = "override";
    reason = "仅在以下范围临时覆盖，期满后恢复仍有效的长期偏好：";
  } else if (short) {
    relation = "phase";
    reason = "确认后仅当天有效：";
  } else if (conflicting.length) {
    relation = "replace";
    reason = "确认后长期替代旧偏好：";
  }
  const before = conflicting.length ? "\n已有："+conflicting.map(row=>row.value).join("；") : "";
  const date = until===null ? "" : new Date(until-1).toLocaleDateString("zh-CN",{timeZone:draft.zone});
  const deadline = until===null ? "" : "\n适用至 "+date+" 当天结束（"+draft.zone+"）";
  return {outcome:relation,message:reason+assertionLabel(candidate)+before+deadline,assertion:{...candidate,relation,targets:conflicting.map(row=>row.id).sort()},until};
}

export function containsHealthLanguage(text) {
  return risk.test(text);
}

/** @param {GraphDecision|null|undefined} decision */
export function canConfirmMemory(decision) {
  return !!decision?.assertion && ["add","coexist","replace","override","phase"].includes(decision.outcome);
}

/** @param {Memory[]} rows @param {string} query @param {number} now */
export function applicableAssertions(rows,query,now) {
  const queryScopes = new Set(Object.keys(scopes).filter(scope=>scopes[scope]!=="noodles" && query.includes(scope)).map(scope=>scopes[scope]));
  if ([...queryScopes].filter(scope=>["breakfast","lunch","dinner"].includes(scope)).length>1 ||
      (queryScopes.has("weekdays") && queryScopes.has("weekends"))) return [];
  if (queryScopes.has("weekdays") && queryScopes.has("dinner")) queryScopes.add("weekday_dinner");
  if (/(?:点面|汤面|面条|牛肉面|鸡蛋面|拌面|炒面|拉面)(?!包|粉|团)/.test(query)) queryScopes.add("noodles");
  const localZone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const applicable = rows.filter(row=>row.assertion && row.assertion.validFrom<=now && foodQuery.test(query) &&
    (row.assertion.scope==="any" || queryScopes.has(row.assertion.scope)) &&
    (row.kind!=="phase" || ((query.includes("今天") || query.includes("今晚")) && !futureQuery.test(query) && row.assertion.zone===localZone)));
  return applicable.filter(row=>row.kind!=="preference" || !applicable.some(phase=>phase.kind==="phase" && phase.assertion.targets.includes(row.id)))
    .sort((left,right)=>Number(right.kind==="phase")-Number(left.kind==="phase") || Number(left.id>right.id)-Number(left.id<right.id));
}
