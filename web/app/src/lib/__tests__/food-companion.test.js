import test from 'node:test';
import assert from 'node:assert/strict';
import { validateCompanion, updateFoodCompanion, companionSnapshot, clearCompanion } from '../ai/food-companion.js';
import { PROVIDERS } from '../ai/providers.js';
const good = {isFood:true,food:'汉堡',shape:'bun',color:'#e99537',origin:['现代汉堡在美国发展流行。','名称与德国汉堡市有关。']};
test('strict two-sentence length and visual allowlist',()=>{
 assert.deepEqual(validateCompanion(good).origin,good.origin);
 assert.equal(validateCompanion({isFood:false}),null);
 for(const bad of [{origin:['只有一句。']},{origin:['字'.repeat(24)+'。','另一句。']},{origin:['一句。两句。','第三句。']},{color:'url(evil)'},{shape:'<svg>'},{food:'<img>'},{origin:['换行\n。','另一句。']}])assert.throws(()=>validateCompanion({...good,...bad}));
});
test('latest image wins even if older response arrives last; failure clears stale art',async()=>{
 const original=PROVIDERS.bailian.send; const queue=[];
 PROVIDERS.bailian.send=async()=>new Promise(resolve=>queue.push(resolve));
 try{
  const args={providerId:'bailian',config:{apiKey:'test'},image:{mimeType:'image/jpeg',base64:'test'}};
  const first=updateFoodCompanion(args); const second=updateFoodCompanion(args);
  queue[1]({text:JSON.stringify({...good,food:'新汉堡'})}); await second;
  queue[0]({text:JSON.stringify(good)});await first;
  assert.equal(companionSnapshot().food,'新汉堡');
  const failed=updateFoodCompanion(args);assert.equal(companionSnapshot(),null);
  queue[2]({text:'invalid'});await failed;assert.equal(companionSnapshot(),null);
 }finally{PROVIDERS.bailian.send=original;clearCompanion();}
});
test('cancelled upload does not call model',async()=>{
 const original=PROVIDERS.bailian.send;let calls=0;
 PROVIDERS.bailian.send=async()=>{calls++;return {text:JSON.stringify(good)}};
 try{const c=new AbortController();c.abort();await updateFoodCompanion({providerId:'bailian',config:{apiKey:'test'},image:{mimeType:'image/jpeg',base64:'test'},signal:c.signal});assert.equal(calls,0);assert.equal(companionSnapshot(),null);}
 finally{PROVIDERS.bailian.send=original;clearCompanion();}
});
