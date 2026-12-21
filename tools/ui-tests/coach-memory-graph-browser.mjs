import assert from "node:assert/strict";
import { withBrowser } from "./browser.mjs";

await withBrowser(async ({ address, call, js, wait, exists, click }) => {
  const send=async text=>{
    await js(`(() => {const field=document.querySelector("#coach-text");field.value=${JSON.stringify(text)};
      field.dispatchEvent(new Event("input",{bubbles:true}));field.form.requestSubmit();})()`);
    await wait('document.querySelector("coach-view")?.sending === false');
  };
  const rows=async()=>js('(async()=>{const {loadMemory}=await import("/src/lib/memory/store.js");return (await loadMemory()).records;})()');
  const openMemorySettings=async()=>{
    await click('#bottom-nav a[href="#/fitness"]');
    await click('fitness-plan-view a[href="#/settings"]');
    await click('settings-view [data-open-memory]');
    await wait(exists("[data-editor]"));
  };

  await call("Emulation.setTimezoneOverride",{timezoneId:"Asia/Shanghai"});
  await call("Emulation.setDeviceMetricsOverride",{width:390,height:844,deviceScaleFactor:1,mobile:true});
  await call("Page.navigate",{url:address});
  await click("welcome-view button");
  await wait(exists("#coach-text"));
  assert.equal(await js(exists("coach-view [data-memory]")),false,"unconfigured chat has no management entry");
  await openMemorySettings();
  await call("Input.dispatchKeyEvent",{type:"keyDown",key:"Escape",code:"Escape",windowsVirtualKeyCode:27});
  await wait("!"+exists("[data-editor]"));
  await click('#bottom-nav a[href="#/coach"]');
  await wait(exists("#coach-text"));
  await js(`window.mockCalls=[];const localFetch=window.fetch.bind(window);window.fetch=async(url,opts)=>{
    if(!String(url).startsWith("https://dashscope.aliyuncs.com/")) return localFetch(url,opts);
    window.mockCalls.push(JSON.parse(opts.body));
    return new Response(JSON.stringify({choices:[{message:{role:"assistant",content:"这是模拟回答。"},finish_reason:"stop"}]}),{headers:{"Content-Type":"application/json"}});
  }`);
  await send("sk-exampletestvalueexampletestvalue");
  await wait(exists(".coach-send"));
  assert.equal(await js(exists("coach-view [data-memory]")),false,"configured chat has no management entry");
  const count=await js("window.mockCalls.length");
  await send("我不吃香菜");
  await wait(exists("[data-memory-save]"));
  assert.equal((await rows()).length,0,"proposal does not write");
  await click("[data-memory-dismiss]");
  assert.equal((await rows()).length,0,"dismissing does not write");
  await send("我不吃香菜");
  await click("[data-memory-save]");
  await wait('document.querySelector("#coach-status").textContent === "记忆已保存。"');
  assert.equal((await rows())[0].assertion.concept,"coriander_leaf");
  await send("我不喜欢芫荽");
  assert.equal(await js(exists("[data-memory-save]")),false);
  await click("[data-memory-dismiss]");
  await send("我对香菜过敏");
  assert.equal(await js(exists("[data-memory-save]")),false);
  await click("[data-memory-dismiss]");
  assert.equal(await js("window.mockCalls.length"),count,"local adjudication does not call provider");
  await send("晚饭怎么搭配");
  const outgoing=await js("JSON.stringify(window.mockCalls.at(-1).messages)");
  assert.match(outgoing,/避免香菜/);
  assert.doesNotMatch(outgoing,/我不吃香菜|我不喜欢芫荽|我对香菜过敏|evidenceId/);
  await openMemorySettings();
  await click("[data-forget]");
  await wait('[...document.querySelectorAll("button")].some(button=>button.textContent.trim()==="忘记")');
  await js('[...document.querySelectorAll("button")].find(button=>button.textContent.trim()==="忘记").click()');
  await wait('(async()=>{const {loadMemory}=await import("/src/lib/memory/store.js");return (await loadMemory()).records[0]?.status==="forgotten";})()');
  await call("Input.dispatchKeyEvent",{type:"keyDown",key:"Escape",code:"Escape",windowsVirtualKeyCode:27});
  await wait("!"+exists("[data-editor]"));
  await click('#bottom-nav a[href="#/coach"]');
  await wait(exists(".coach-send"));
  await send("今晚吃什么");
  assert.doesNotMatch(await js("JSON.stringify(window.mockCalls.at(-1).messages)"),/香菜|芫荽/);
  console.log("PWA mock browser: settings-only memory management without a key, propose/reject/confirm, duplicate, health guard, prompt and forget passed");
});

// No provider configured. Exercise both the confirmation sheet and the durable menu editor.
await withBrowser(async ({address, call, js, wait, exists, click}) => {
  await call("Emulation.setTimezoneOverride",{timezoneId:"Asia/Shanghai"});
  await call("Emulation.setDeviceMetricsOverride",{width:390,height:844,deviceScaleFactor:1,mobile:true});
  await call("Page.navigate",{url:address});
  await click("welcome-view button");
  await wait(exists("#coach-text"));
  await click('#bottom-nav a[href="#/fitness"]');
  await click('fitness-plan-view a[href="#/settings"]');
  await click('settings-view [data-open-memory]');
  const ready = selector => wait(exists(selector+":not([disabled])"));
  for (let i = 0; i < 2; i++) {
    await ready("[data-meal-pref]");
    await js(`document.querySelectorAll("[data-meal-pref]")[${i}].click()`);
    const confirm = '[...document.querySelectorAll("button")].find(b=>b.textContent.trim()==="确认保存")';
    await wait("!!"+confirm);
    await js(confirm+".click()");
    await wait(`document.querySelectorAll("[data-pause]").length === ${i+1}`);
  }
  await click("[data-learning]");
  await wait('(async()=>!!(await (await import("/src/lib/memory/store.js")).loadMemory()).mealLearning)()');
  await call("Input.dispatchKeyEvent",{type:"keyDown",key:"Escape",code:"Escape",windowsVirtualKeyCode:27});
  await wait("!"+exists("[data-editor]"));
  await click('#bottom-nav a[href="#/coach"]');
  await click('meal-panel [data-act=menu]');
  const fill = async (field,value) => {
    const selector = ".meal-dialog[open] " + field;
    await ready(selector);
    await js(`(() => {
      const el=document.querySelector(${JSON.stringify(selector)});
      el.value=${JSON.stringify(value)};
      el.dispatchEvent(new Event("input",{bubbles:true}));
    })()`);
  };
  const act = async key => {
    const selector = ".meal-dialog[open] [data-act="+key+"]";
    await ready(selector);
    await click(selector);
  };
  const monday = await js(`(async () => {
    const {todayIso,shiftDate} = await import("/src/lib/date.js");
    return shiftDate(todayIso(),1-(new Date().getDay()||7));
  })()`);
  await fill("[name=date]",monday);
  await fill("[name=mealType]","dinner");
  for (const [name,price,coriander] of [["牛肉面","24","remove"],["鸡蛋面","26","none"]]) {
    await fill("[data-dish]",name);
    await act("append");
    await wait('document.querySelector(".meal-dialog[open] [name=name]")?.value === '+JSON.stringify(name));
    await fill("[name=kind]","soup");
    await fill("[name=coriander]",coriander);
    await fill("[name=price]",price);
    await click(".meal-dialog[open] [name=checked]");
    await act("verify");
    await wait('document.querySelector(".meal-dialog[open] [data-act=verify]")?.textContent==="已核对这道菜"');
  }
  await click(".meal-dialog[open] [name=overtime]");
  await act("rank");
  await wait('document.querySelector(".meal-dialog[open] [data-recommendation]")?.textContent.includes("点单请选去香菜")');
  assert.equal(await js('document.querySelector(".meal-dialog[open] [name=name]").value'),"牛肉面");
  await act("plan");
  await wait("!"+exists(".meal-dialog[open]"));
  await click('diary-view meal-panel [data-act="0"]');
  await ready(".meal-dialog[open] [data-act=restore]");
  await fill("[name=name]","牛肉面（小份）");
  await fill("[name=identity]","same");
  await fill("[name=response]","forgot");
  await act("note");
  await wait("!"+exists(".meal-dialog[open]"));
  await wait('document.querySelector("diary-view meal-panel > button[data-act]:last-child")?.textContent.includes("营养待补")');
  const read = () => js(`(async () => {
    const {loadWeek} = await import("/src/features/fitness/weekly-review.js");
    const {todayIso} = await import("/src/lib/date.js");
    const result = await loadWeek({versions:[],completed:new Map()}, "${monday}", todayIso());
    return [result.shown,result.executed,result.notes,result.comparison.rows[0]?.outcome];
  })()`);
  assert.deepEqual(await read(),[1,1,1,"miss"]);
  await click('diary-view meal-panel [data-act="0"]');
  await act("undo");
  await wait('document.querySelector("diary-view meal-panel > button[data-act]:last-child")?.textContent.includes("待吃")');
  assert.deepEqual(await read(),[1,0,0,"unknown"]);
  console.log("PWA menu graph: preferences, evidence, price ordering, renamed dish, missed action and undo passed");
});
