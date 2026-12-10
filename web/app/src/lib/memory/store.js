// @ts-check
import { getDatabase } from '../db.js';
import { emptyMemory, applyMemoryCommand } from './core.js';
export async function loadMemory() {
  const db = await getDatabase();
  return new Promise((resolve,reject)=>{
    const tx=db.transaction('coachMemory','readonly');
    const req=tx.objectStore('coachMemory').get('state');
    req.onsuccess=()=>{ const state=req.result?.state??emptyMemory(); if(state.version!==1&&state.version!==2)reject(new Error("不支持的记忆版本。"));else resolve(state); };
    req.onerror=()=>reject(req.error);
  });
}
export async function commitMemory(cmd) {
  const db=await getDatabase();
  return new Promise((resolve,reject)=>{
    const tx=db.transaction('coachMemory','readwrite');
    const store=tx.objectStore('coachMemory');
    const req=store.get('state');
    let result, failure;
    req.onsuccess=()=>{
      try { result=applyMemoryCommand(req.result?.state??emptyMemory(),cmd,Date.now()); store.put({id:'state',state:result}); }
      catch(error){failure=error;tx.abort();}
    };
    tx.oncomplete=()=>{ window.dispatchEvent(new Event('coach-memory-changed'));resolve(result); };
    tx.onabort=tx.onerror=()=>reject(failure??tx.error??new Error('保存失败，请重试。'));
  });
}
