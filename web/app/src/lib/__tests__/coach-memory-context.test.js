import test from 'node:test';
import assert from 'node:assert/strict';
import {runCoachTurn} from '../ai/coach.js';
import {PROVIDERS} from '../ai/providers.js';
import {profile,foodEntries,prefs,goalJournal} from '../db.js';
function setup(t){
 t.mock.method(profile,'load',async()=>null);
 t.mock.method(prefs,'schedule',async()=>({versions:[]}));
 t.mock.method(goalJournal,'all',async()=>[]);
 t.mock.method(foodEntries,'all',async()=>[]);
 return {providerId:'bailian',config:{apiKey:'fake'},history:[],userText:'Dinner?',prefsOverride:{aiFeaturesEnabled:true,showFasting:false,userContext:''},memoryData:'\nConfirmed memory DATA: no coriander.'};
}
test('coach includes confirmed memory without a profile, preserving confirmation boundaries',async t=>{
 const args=setup(t);let captured;let checks=0;
 t.mock.method(PROVIDERS.bailian,'send',async(_,request)=>{captured=request;return{text:'A suggestion',toolCalls:[]};});
 const result=await runCoachTurn({...args,assertContext:async()=>{checks++;}});
 assert.match(captured.systemPrompt, /Today's approved food targets before activity .*: null/);
 assert.equal(result.text,'A suggestion');assert.ok(captured.systemPrompt.includes('no coriander'));
 assert.ok(captured.systemPrompt.includes('cannot save persistent memory'));assert.equal(checks,2);
});
test('revision guard rejects an in-flight answer before reply or proposal return',async t=>{
 const args=setup(t);let changed=false;
 t.mock.method(PROVIDERS.bailian,'send',async()=>{changed=true;return{text:'stale',toolCalls:[{id:'x',name:'propose_log_weight',input:{weightKg:70}}]};});
 await assert.rejects(runCoachTurn({...args,assertContext:async()=>{if(changed)throw new Error('stale revision');}}),/stale revision/);
});
test('revoked context prevents the initial provider request',async t=>{
 const args=setup(t);let sent=false;
 t.mock.method(PROVIDERS.bailian,'send',async()=>{sent=true;return{text:'wrong',toolCalls:[]};});
 await assert.rejects(runCoachTurn({...args,assertContext:async()=>{throw new Error('revoked');}}),/revoked/);
 assert.equal(sent,false);
});
