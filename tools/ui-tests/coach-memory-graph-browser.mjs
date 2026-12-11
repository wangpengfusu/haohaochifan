import assert from "node:assert/strict";
import {spawn} from "node:child_process";
import {mkdtemp, readFile, rm} from "node:fs/promises";
import {tmpdir} from "node:os";
import {join, resolve} from "node:path";
import {setTimeout as sleep} from "node:timers/promises";

const directory = await mkdtemp(join(tmpdir(), "hhf-graph-browser-"));
const chrome = spawn(process.env.CHROME_BIN ?? "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
  ["--headless=new","--no-first-run","--disable-background-networking","--remote-debugging-port=0","--user-data-dir="+directory,"about:blank"]);
const server = spawn("python3", ["-u","-m","http.server","0","--bind","127.0.0.1","--directory",resolve(import.meta.dirname,"../../web/app")]);
let socket;
try {
  const address = await new Promise((resolveAddress, reject) => {
    const timeout = globalThis.setTimeout(()=>reject(new Error("Local test server timed out")),5000);
    server.once("error",reject);
    server.stdout.once("data",data=>{
      clearTimeout(timeout);
      const port = /port (\d+)/.exec(String(data))?.[1];
      if (port) resolveAddress("http://127.0.0.1:"+port);
      else reject(new Error("Local test server did not return a port"));
    });
  });
  let port;
  for (let attempt=0;attempt<100&&!port;attempt++) {
    port=(await readFile(join(directory,"DevToolsActivePort"),"utf8").catch(()=>"")).split("\n")[0];
    if (!port) await sleep(60);
  }
  assert.ok(port,"Chrome startup");
  const pages=await (await fetch("http://127.0.0.1:"+port+"/json/list")).json();
  socket=new WebSocket(pages.find(page=>page.type==="page").webSocketDebuggerUrl);
  await new Promise((done,fail)=>{socket.onopen=done;socket.onerror=fail;});
  const pending=new Map();
  let sequence=0;
  socket.onmessage=event=>{
    const message=JSON.parse(event.data);
    const handler=pending.get(message.id);
    if (handler) {
      pending.delete(message.id);
      if (message.error) handler.reject(new Error(message.error.message));
      else handler.resolve(message.result);
    }
  };
  const call=(method,params={})=>new Promise((resolveResult,reject)=>{
    pending.set(++sequence,{resolve:resolveResult,reject});
    socket.send(JSON.stringify({id:sequence,method,params}));
  });
  const js=async expression=>{
    const result=await call("Runtime.evaluate",{expression,returnByValue:true,awaitPromise:true});
    if (result.exceptionDetails) throw new Error(result.exceptionDetails.exception?.description ?? expression);
    return result.result.value;
  };
  const wait=async expression=>{
    for (let attempt=0;attempt<90;attempt++) {
      if (await js(expression)) return;
      await sleep(80);
    }
    throw new Error("Timed out: "+expression+" "+await js("document.body.innerText.slice(-450)"));
  };
  const exists=selector=>"!!document.querySelector("+JSON.stringify(selector)+")";
  const click=async selector=>{
    await wait(exists(selector));
    await js("document.querySelector("+JSON.stringify(selector)+").click()");
  };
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
} finally {
  socket?.close();
  server.kill();
  chrome.kill();
  await new Promise(done=>{if(chrome.exitCode!==null || chrome.signalCode!==null)done();else chrome.once("exit",done);});
  await rm(directory,{recursive:true,force:true,maxRetries:3});
}
