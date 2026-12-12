import assert from "node:assert/strict";
import {spawn} from "node:child_process";
import {mkdtemp, readFile, rm} from "node:fs/promises";
import {tmpdir} from "node:os";
import {join, resolve} from "node:path";
import {setTimeout as sleep} from "node:timers/promises";

export async function withBrowser(run, site = resolve(import.meta.dirname, "../../web/app")) {
  const directory = await mkdtemp(join(tmpdir(), "hhf-browser-"));
  const chrome = spawn(process.env.CHROME_BIN ?? "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
    ["--headless=new","--no-first-run","--disable-background-networking","--remote-debugging-port=0","--user-data-dir="+directory,"about:blank"]);
  chrome.stderr.resume();
  const server = spawn("python3", ["-u","-m","http.server","0","--bind","127.0.0.1","--directory",site]);
  server.stderr.resume();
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
    async function connect(target) {
      const socket = new WebSocket(target.webSocketDebuggerUrl);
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
      return { call, js, socket };
    }
    const page = await connect(pages.find(item => item.type === "page"));
    socket = page.socket;
    const { call, js } = page;
    const newTab = async url => {
      const response = await fetch("http://127.0.0.1:" + port + "/json/new?" + encodeURIComponent(url), {method: "PUT"});
      return connect(await response.json());
    };
    const wait=async expression=>{
      for (let attempt=0;attempt<250;attempt++) {
        try {
          if (await js(expression)) return;
        } catch (error) {
          if (!/context.*destroyed|Cannot find context|Inspected target navigated/i.test(error.message)) throw error;
        }
        await sleep(80);
      }
      throw new Error("Timed out: "+expression+" "+await js("document.body.innerText.slice(-450)"));
    };
    const exists=selector=>"!!document.querySelector("+JSON.stringify(selector)+")";
    const click=async selector=>{
      await wait(exists(selector));
      await js("document.querySelector("+JSON.stringify(selector)+").click()");
    };
    await run({ address, call, js, wait, exists, click, newTab });
  } finally {
    socket?.close();
    server.kill();
    chrome.kill();
    await new Promise(done=>{if(chrome.exitCode!==null || chrome.signalCode!==null)done();else chrome.once("exit",done);});
    await rm(directory,{recursive:true,force:true,maxRetries:3});
  }
}
