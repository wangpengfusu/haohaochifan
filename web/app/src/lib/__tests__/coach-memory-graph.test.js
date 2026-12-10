import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {resolveMemoryDraft, canConfirmMemory} from '../memory/graph.js';
import {applyMemoryCommand, contextKey, emptyMemory, memoryHistoryKey, memoryPrompt, selectRelevantMemories} from '../memory/core.js';

process.env.TZ = 'UTC';
const fixture = JSON.parse(readFileSync(new URL('../../../../../testdata/parity/coach_memory/graph-evaluation.json',import.meta.url),'utf8'));
const {at,zone} = fixture;
const draft = (text, id='user') => ({text,evidenceId:'message-'+id,openedAt:at,zone});
function confirm(state, input, operationId) {
  const decision = resolveMemoryDraft(state,input,at);
  assert.ok(canConfirmMemory(decision),operationId);
  return {action:'confirm_graph',operationId,expectedRevision:state.revision,draft:input,graphOutcome:decision.outcome,
    graphTargets:decision.assertion.targets,graphUntil:decision.until};
}
const add = (state,text,id) => applyMemoryCommand(state,confirm(state,draft(text,id),id),at);

for (const scenario of fixture.cases) test('graph '+scenario.id, () => {
  let state = {...emptyMemory(),enabled:scenario.enabled??true};
  if (scenario.legacy) state = applyMemoryCommand(state,{action:'save',operationId:'legacy',expectedRevision:0,
    kind:'preference',domain:'food',...scenario.legacy},at);
  for (const [index,text] of (scenario.seed??[]).entries()) state=add(state,text,'fact-'+index);
  const original = JSON.stringify(state);
  const decision = resolveMemoryDraft(state,draft(scenario.text),at+(scenario.delay??0));
  assert.equal(decision?.outcome??null,scenario.outcome);
  if (scenario.targets) assert.deepEqual(decision.assertion.targets,scenario.targets);
  assert.equal(JSON.stringify(state),original);
});

test('confirmation, paused state, expiry, stale commands and forgotten evidence',()=>{
  const baseline=add(emptyMemory(),'我不吃辣','base');
  const phaseCommand=confirm(baseline,draft('今晚想吃微辣'),'phase');
  assert.equal(baseline.version,2);
  const phase=applyMemoryCommand(baseline,phaseCommand,at);
  assert.equal(applyMemoryCommand(phase,phaseCommand,at),phase);
  const selection=selectRelevantMemories(phase,'今晚吃什么',at);
  assert.deepEqual(selection.map(row=>row.id),['phase']);
  assert.notEqual(memoryHistoryKey(contextKey(phase,at),selection),
    memoryHistoryKey(contextKey(phase,at),selectRelevantMemories(phase,'明天吃什么',at)));
  assert.deepEqual(selectRelevantMemories(phase,'明天吃什么',at).map(row=>row.id),['base']);
  assert.deepEqual(selectRelevantMemories(phase,'今晚吃什么',phaseCommand.graphUntil).map(row=>row.id),['base']);
  assert.doesNotMatch(memoryPrompt(phase,at,'今晚吃什么'),/message-user|不吃辣/);
  assert.throws(()=>applyMemoryCommand(baseline,{...phaseCommand,graphUntil:at+1},at),/变化/);
  assert.throws(()=>applyMemoryCommand(baseline,phaseCommand,phaseCommand.graphUntil),/变化/);
  const paused=applyMemoryCommand(phase,{action:'pause',id:'phase',paused:true,operationId:'pause',expectedRevision:2},at);
  assert.deepEqual(selectRelevantMemories(paused,'今晚吃什么',at).map(row=>row.id),['base']);
  assert.throws(()=>applyMemoryCommand(paused,{...phaseCommand,operationId:'other'},at),/更新/);
  const forgotten=applyMemoryCommand(paused,{action:'forget',id:'base',operationId:'forget',expectedRevision:3},at);
  assert.ok(forgotten.records.every(row=>!row.assertion && !row.value && !row.key && !row.source));
  assert.equal(memoryPrompt(forgotten,at,'今晚吃什么'),'');
});

test('permanent correction never revives a superseded record; guarded manual writes',()=>{
  const state=add(add(emptyMemory(),'我不吃香菜','old'),'以后喜欢芫荽','new');
  assert.equal(state.records[0].status,'superseded');
  assert.deepEqual(selectRelevantMemories(state,'午饭吃什么',at).map(row=>row.id),['new']);
  const save={action:'save',operationId:'manual',expectedRevision:state.revision,kind:'preference',domain:'food'};
  assert.throws(()=>applyMemoryCommand(state,{...save,key:'口味',value:'喜欢香菜'},at),/对话记忆/);
  assert.throws(()=>applyMemoryCommand(state,{...save,key:'限制',value:'对花生过敏'},at),/健康限制/);
});
