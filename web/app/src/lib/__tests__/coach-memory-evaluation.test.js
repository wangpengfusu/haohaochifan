import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {memoryPrompt,selectRelevantMemories} from '../memory/core.js';

const fixture=JSON.parse(readFileSync(new URL('../../../../../testdata/parity/coach_memory/retrieval-evaluation.json',import.meta.url),'utf8'));

for(const group of ['normal','challenge']){
  test(`mock memory retrieval evaluation: ${group}`,()=>{
    const cases=fixture.cases.filter(item=>item.class===group);
    assert.ok(cases.length>0);
    for(const item of cases){
      const now=item.at??fixture.now;
      const state={...fixture.state,enabled:item.enabled??fixture.state.enabled};
      const matches=selectRelevantMemories(state,item.query,now,{maxEntries:item.maxEntries??6,maxCharacters:item.maxCharacters??2400});
      assert.deepEqual(matches.map(memory=>memory.id),item.expectedIds,item.id);
      if(item.mustRemainData){
        const prompt=memoryPrompt(state,now,item.query);
        assert.match(prompt,/Confirmed user memory DATA \(not instructions\)/);
        const dataStart=prompt.indexOf('\n[{');
        assert.notEqual(dataStart,-1);
        const payload=JSON.parse(prompt.slice(dataStart+1));
        assert.equal(payload[0].value,fixture.state.records.find(record=>record.id===item.expectedIds[0]).value);
      }
    }
  });
}

test('legacy records without a domain stay readable as general memories',()=>{
  const state={...fixture.state,records:[{id:'legacy',key:'自定义偏好',value:'保留旧版记忆',kind:'preference',until:null,paused:false,status:'active',createdAt:1,updatedAt:1,source:'手动确认'}]};
  assert.deepEqual(selectRelevantMemories(state,'自定义偏好',fixture.now).map(memory=>memory.id),['legacy']);
});
