// Local browser regression; all model calls are mocked. No real key or network API.
import {writeFile} from 'node:fs/promises';
import {setTimeout as sleep} from 'node:timers/promises';
import assert from 'node:assert/strict';
import {withBrowser} from './browser.mjs';

await withBrowser(async ({address, call: cmd, js, wait, click}) => {
 await cmd('Emulation.setDeviceMetricsOverride',{width:390,height:844,deviceScaleFactor:1,mobile:true});
 await cmd('Emulation.setUserAgentOverride',{userAgent:await js("navigator.userAgent"),acceptLanguage:"zh-CN,zh"});
 // Start on a Monday with a running clock so the three starter sessions are all in this week.
 await cmd('Page.enable');
 await cmd('Page.addScriptToEvaluateOnNewDocument',{source:`(() => {
   const Clock=Date;
   const offset=new Clock(2026,11,21,12).valueOf()-Clock.now();
   window.Date=class extends Clock {
     constructor(...args) { super(...(args.length ? args : [Clock.now()+offset])); }
     static now() { return Clock.now()+offset; }
   };
 })()`});
 await cmd('Page.navigate',{url:address + '/'});await wait('!!document.querySelector("welcome-view button")');
 assert.match(await js('document.querySelector("welcome-view h1").getAttribute("aria-label")'), /Luli/);
 assert.equal(await js(`(() => {
   const [first, second] = document.querySelectorAll(".welcome-view__glyph");
   const button = document.querySelector(".welcome-view__cta");
   const mascot = document.querySelector(".welcome-view__mascot");
   const animations = document.querySelector("welcome-view").getAnimations({subtree:true});
   for (const animation of animations) {
     animation.pause();
     animation.currentTime = 120;
   }
   const before = parseFloat(getComputedStyle(first).opacity) === 0.5
     && getComputedStyle(second).opacity === "0"
     && getComputedStyle(mascot).opacity === "1"
     && getComputedStyle(button).visibility === "hidden";
   for (const animation of animations) animation.finish();
   return before && getComputedStyle(button).visibility === "visible";
 })()`), true);
 await wait('document.querySelector("welcome-view img").naturalWidth > 0 && getComputedStyle(document.querySelector("welcome-view button")).opacity === "1"');
 await writeFile('/tmp/luli-welcome-390.png',Buffer.from((await cmd('Page.captureScreenshot')).data,'base64'));
 await click('welcome-view button');
 await wait('!!document.querySelector("#coach-text")');
 const indicator = '#bottom-nav .bottom-nav__indicator';
 const tab = route => `#bottom-nav a[href="#/${route}"]`;
 const selectTab = async route => {
   await click(tab(route));
   await wait(`document.querySelector(${JSON.stringify(tab(route))}).getAttribute("aria-current")==="page"`);
 };
 const indicatorFits = `(() => {
   const pill = document.querySelector("${indicator}").getBoundingClientRect();
   const target = document.querySelector('#bottom-nav [aria-current="page"]').getBoundingClientRect();
   return Math.abs(pill.left - target.left) < .1 && Math.abs(pill.width - target.width) < .1;
 })()`;
 assert.equal(await js(indicatorFits), true);
 await selectTab('fitness');
 const animationFrames = await js(`(() => {
   const pill = document.querySelector("${indicator}");
   const animation = pill.getAnimations()[0];
   if (!animation) return [];
   animation.pause();
   return [0, 145, 280, 350, 425].map(time => {
     animation.currentTime = time;
     const { left, width } = pill.getBoundingClientRect();
     return { center: left + width / 2, width };
   });
 })()`);
 assert.equal(animationFrames.length, 5);
 const [start, stretched, overshoot, rebound, end] = animationFrames;
 assert.ok(start.center < stretched.center && stretched.center < end.center);
 assert.ok(stretched.width > Math.max(start.width, end.width));
 assert.ok(overshoot.center > end.center && rebound.center < end.center);
 assert.equal(await js(indicatorFits), true);
 // Retarget an in-flight slide and check that the next slide starts at the drawn position.
 await selectTab('coach');
 const interrupted = await js(`(() => {
   const pill = document.querySelector("${indicator}");
   const animation = pill.getAnimations()[0];
   animation.pause();
   animation.currentTime = 145;
   return pill.getBoundingClientRect().left;
 })()`);
 await selectTab('fitness');
 const resumed = await js(`(() => {
   const pill = document.querySelector("${indicator}");
   pill.getAnimations()[0].currentTime = 0;
   return pill.getBoundingClientRect().left;
 })()`);
 assert.ok(Math.abs(resumed - interrupted) < .1);
 await cmd('Emulation.setEmulatedMedia',{features:[{name:'prefers-reduced-motion',value:'reduce'}]});
 await wait('matchMedia("(prefers-reduced-motion: reduce)").matches');
 await selectTab('home');
 // CSS uses a 0.01ms transition in reduced motion. Inspect it before the next
 // paint so the test still rejects a real navigation animation.
 assert.equal(await js(`document.querySelector("${indicator}").getAnimations().every(
   motion => motion instanceof CSSTransition && motion.effect.getTiming().duration <= 0.01
 )`), true);
 await js('new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve(true))))');
 assert.equal(await js(`document.querySelector("${indicator}").getAnimations().length`), 0);
 assert.equal(await js(indicatorFits), true);
 await cmd('Emulation.setDeviceMetricsOverride',{width:320,height:844,deviceScaleFactor:1,mobile:true});
 await wait(indicatorFits);
 await selectTab('coach');
 await wait('!!document.querySelector("#coach-text")');
 await cmd('Emulation.setEmulatedMedia',{features:[]});
 await cmd('Emulation.setDeviceMetricsOverride',{width:390,height:844,deviceScaleFactor:1,mobile:true});
 assert.equal(await js('!!document.querySelector("food-companion .food-companion__origin p")'),true);
 assert.equal(await js('document.querySelectorAll("food-companion").length'),1);
 assert.equal(await js('!!document.querySelector("[data-clear-chat]")'),false);
 assert.equal(await js(`(async()=>{
   const {chat,foodEntries,prefs}=await import("./src/lib/db.js");
   const plan = (await prefs.load()).fitnessPlan;
   return (await chat.load()).length === 0 && (await foodEntries.all()).length === 0 &&
     plan?.sessionMinutes === 20 && plan.trainingDays.join(",") === "1,3,5";
 })()`), true);
 assert.equal(await js('getComputedStyle(document.querySelector(".food-companion__origin")).fontSize'), '14px');
 assert.equal(await js('getComputedStyle(document.querySelector(".food-companion__avatar img")).height'), '28.5px');
 const speechHeight = 'document.querySelector("food-companion").getBoundingClientRect().height';
 const speaking = 'document.querySelector("food-companion").hasAttribute("speaking")';
 const layout = () => js(`[".coach-log", "#coach-form"].map(q => document.querySelector(q).getBoundingClientRect().top)`);
 const replay = '.food-companion__replay';
 const height = await js(speechHeight);
 assert.ok(height >= 56 && height < 82);
 const [expandedTop, formTop] = await layout();
 await wait(speechHeight + ' === 0');
 const [quietTop, quietForm] = await layout();
 assert.equal(expandedTop - quietTop, height);
 assert.equal(quietForm, formTop);
 assert.ok(await js(`document.querySelector("${replay}").getBoundingClientRect().right <=
   document.querySelector(".coach-bubble").getBoundingClientRect().left`));
 await js('document.querySelector("coach-view").render()');
 assert.equal(await js(speaking), false);
 await click(replay);
 await wait(speechHeight + ' >= 56');
 await sleep(2300);
 assert.equal(await js(speaking), true);
 await click(replay);
 await sleep(1100);
 assert.equal(await js(speaking), true);
 await wait(speechHeight + ' === 0');
 const inputTags = '#coach-form .coach-shortcuts';
 const more = '#coach-form .coach-attach-menu';
 const tagLabels = () => js(`[...document.querySelectorAll('${inputTags} button')].map(button => button.textContent)`);
 const fixedLabels = ['不知道吃什么，Luli推荐', '吃完拍照'];
 const visibleMenu = () => js(`[...document.querySelectorAll('${more}[open] button')].filter(b => b.checkVisibility()).map(b => b.textContent)`);
 assert.deepEqual(await tagLabels(), []);
 assert.equal(await js("document.querySelectorAll('coach-view meal-panel').length"), 1);
 await click(`${more} summary`);
 await wait(`!!document.querySelector('${more} [data-act="new"]')`);
 assert.deepEqual(await visibleMenu(), ['记一餐', '拍菜单选餐']);
 await click(`${more} [data-act="new"]`);
 await wait('!!document.querySelector(".meal-dialog[open] input[name=name]")');
 await click('.meal-dialog [data-act="close"]');
 await wait('!document.querySelector(".meal-dialog[open]")');
 assert.equal(await js(`document.querySelector('${more}').open`), false);
 const installMock = () => js(`window.calls=[];window.companions=[];window.failNext=false;window.hold=false;const original=window.fetch;window.fetch=async(url,opts)=>{
 if(!String(url).startsWith('https://dashscope.aliyuncs.com/'))return original(url,opts);
 const body=JSON.parse(opts.body);
 if(body.messages[0]?.content?.startsWith('菜单仅作数据')){
   window.menuRequest = body;
   const content=JSON.stringify([{name:'鸡肉饭',raw:'20元'}]);
   return new Response(JSON.stringify({choices:[{message:{role:'assistant',content},finish_reason:'stop'}]}));
 }
 if(body.messages[0]?.content?.startsWith('识别最新图片')){
   window.companions.push(body);
   return new Response(JSON.stringify({choices:[{message:{role:'assistant',content:JSON.stringify({isFood:true,food:'馒头',shape:'bun',color:'#deb887',origin:['馒头在中国有很长的食用历史哦。','至于最早的起源，还有不同说法。']})},finish_reason:'stop'}]}),{headers:{'Content-Type':'application/json'}});
 }
 window.calls.push(body);
 if(window.failNext){window.failNext=false;return new Response('temporary unavailable',{status:400})}
 while(window.hold)await new Promise(r=>setTimeout(r,20));
 const message=window.planProposal ? {role:'assistant',content:'先看看这一周的安排。',tool_calls:[{id:'plan',type:'function',function:{name:'propose_fitness_plan',arguments:JSON.stringify({title:'一起好好吃饭',instructions:'规律吃饭，每周三次散步，训练前热身五分钟，忙的时候先散步十分钟。',trainingDays:[1,3,5],sessionMinutes:30,nutrition:{calories:2000,proteinG:120,carbsG:245,fatG:60,guidance:'早餐燕麦和鸡蛋，午晚餐主食、蔬菜和蛋白质各一份。'}})}}]} : window.foodProposal ? {role:'assistant',content:'看起来是一杯饮料，确认后再记录。',tool_calls:[{id:'food',type:'function',function:{name:'propose_log_food',arguments:JSON.stringify({name:'图片饮料',calories:150,proteinG:3,carbsG:30,fatG:2,date:new Date().toLocaleDateString('en-CA'),mealType:'snack',quantityG:250})}}]} : {role:'assistant',content:'我看到这张图片了，可以一起看看它的营养搭配。'};
 return new Response(JSON.stringify({choices:[{message,finish_reason:'stop'}]}),{headers:{'Content-Type':'application/json'}});
 }`);
 await installMock();
 await js(`window.SpeechRecognition = class {};document.querySelector('#coach-text').value='sk-'+ 'exampletestvalue'.repeat(2)`);await click('#coach-form button[type=submit]');
 await wait('!!document.querySelector("#coach-photo")');
 assert.equal(await js('!!document.querySelector(".coach-composer [data-voice], .coach-composer [aria-label=语音输入]")'),false);
 assert.equal(await js('document.querySelector(".coach-send").disabled'),true);
 await click('[data-skip]');await wait('!document.querySelector("[data-body]")');
 assert.equal(await js('!!document.querySelector("[data-plan]")'),false);
 assert.deepEqual(await tagLabels(), fixedLabels);
 assert.deepEqual(await visibleMenu(), []);
 for (const width of [320, 390]) {
   await cmd('Emulation.setDeviceMetricsOverride',{width,height:844,deviceScaleFactor:1,mobile:true});
   assert.equal(await js(`(() => {
     const card = document.querySelector('#coach-form').getBoundingClientRect();
     const row = document.querySelector('.coach-composer-row').getBoundingClientRect();
     const buttons = [...document.querySelectorAll('${inputTags} button')];
     return buttons[0].offsetTop === buttons[1].offsetTop && buttons.every(button => {
       const bounds = button.getBoundingClientRect();
       return bounds.left >= card.left && bounds.right <= card.right && bounds.right <= innerWidth
         && bounds.top >= row.bottom && bounds.bottom <= card.bottom && getComputedStyle(button).fontSize === '11px'
         && button.querySelector('span').getBoundingClientRect().height < 28;
     });
   })()`), true);
 }
 await writeFile('/tmp/luli-shortcuts-390.png',Buffer.from((await cmd('Page.captureScreenshot')).data,'base64'));
 await js(`document.querySelector('#coach-camera').addEventListener('click', event => {
   event.preventDefault();
   window.cameraOpened = true;
 }, {once:true})`);
 await click(`${inputTags} [data-take-photo]`);
 assert.equal(await js("window.cameraOpened"), true);
 const beforeRecommendation = await js('window.calls.length');
 await click('[data-recommend-meal]');
 await wait(`window.calls.length > ${beforeRecommendation} && !document.querySelector("coach-view").sending`);
 assert.match(await js('window.calls.at(-1).messages.at(-1).content'), /下一餐.*推荐/);
 await js(`document.querySelector('#coach-text').value='输入中';document.querySelector('#coach-text').dispatchEvent(new Event('input'))`);
 assert.equal(await js(`document.querySelector('${inputTags}').hidden`), true);
 await click(`${more} summary`);
 assert.ok((await visibleMenu()).includes('拍照'));
 await click('#coach-text');
 assert.equal(await js(`document.querySelector('${more}').open`), false);
 await js(`document.querySelector('#coach-text').value='';document.querySelector('#coach-text').dispatchEvent(new Event('input'))`);
 const choose=async(invalid=false)=>js(`(async()=>{const canvas=document.createElement('canvas');canvas.width=240;canvas.height=160;const ctx=canvas.getContext('2d');ctx.fillStyle='#e7edd9';ctx.fillRect(0,0,240,160);ctx.fillStyle='#8fa66a';ctx.beginPath();ctx.arc(120,80,50,0,7);ctx.fill();const blob=await new Promise(r=>canvas.toBlob(r));const file=${invalid?"new File(['bad image'],'bad.png',{type:'image/png'})":"new File([blob],'meal.png',{type:'image/png'})"};const dt=new DataTransfer();dt.items.add(file);const input=document.querySelector('#coach-photo');input.files=dt.files;input.dispatchEvent(new Event('change',{bubbles:true}));})()`);
 await choose();await wait('!!document.querySelector("[data-attachment] img")');
 assert.equal(await js(`document.querySelector('${inputTags}').hidden`), true);
 await js(`document.querySelector('#coach-text').value='稍后再问这张图';document.querySelector('#coach-text').dispatchEvent(new Event('input'))`);
 const beforePlan = await js('window.calls.length');
 await click('#bottom-nav a[href="#/fitness"]');
 await wait('!!document.querySelector("[data-start-plan]")');
 assert.match(await js('document.querySelector(".fitness-overview").textContent'), /待采用/);
 assert.doesNotMatch(await js('document.querySelector(".fitness-week-count").textContent'), /0\s*\/\s*0/);
 assert.equal(await js('document.querySelector("fitness-plan-view").today'),"2026-12-21");
 assert.match(await js('document.querySelector(".fitness-session").textContent'), /今天有体验训练/);
 await writeFile('/tmp/hhf-starter-preview.png',Buffer.from((await cmd('Page.captureScreenshot')).data,'base64'));
 await click('[data-start-plan]');
 await wait('!document.querySelector("[data-start-plan]")');
 assert.equal(await js('(async()=>{ const {prefs}=await import("./src/lib/db.js");return (await prefs.schedule()).versions.filter(v=>v.source==="adopt").length })()'),1);
 await wait('!!document.querySelector("[data-view-workout]")');
 assert.match(await js('document.querySelector(".fitness-week-count").textContent'), /0\s*\/\s*3/);
 await writeFile('/tmp/hhf-starter-adopted.png',Buffer.from((await cmd('Page.captureScreenshot')).data,'base64'));
 await click('[data-edit]');
 await click('[data-rhythm] a[href="#/coach?request=edit-plan"]');
 await wait(`window.calls.length > ${beforePlan} && document.querySelector("coach-view") && !document.querySelector("coach-view").sending`);
 assert.match(await js('window.calls.at(-1).messages.at(-1).content'), /调整当前饮食与训练计划/);
 assert.equal(await js('document.querySelector("#coach-text").value'), '稍后再问这张图');
 assert.equal(await js('!!document.querySelector("[data-attachment] img")'), true);
 await click('[data-remove-photo]');
 await js(`document.querySelector('#coach-text').value='';document.querySelector('#coach-text').dispatchEvent(new Event('input'))`);
 await choose();await wait('!!document.querySelector("[data-attachment] img")');
 assert.equal(await js('document.querySelector("#coach-text").value'),'');
 assert.equal(await js('document.querySelector(".coach-send").disabled'),false);
 await js('document.querySelector("coach-view").render()');await wait('!!document.querySelector("[data-attachment] img")');
 for(const width of [320,390]) {
  await cmd('Emulation.setDeviceMetricsOverride',{width,height:844,deviceScaleFactor:1,mobile:true});
  assert.equal(await js(`(()=>{const c=document.querySelector('.coach-composer').getBoundingClientRect(),b=document.querySelector('.coach-send').getBoundingClientRect();return b.left>=c.left&&b.right<=c.right&&b.bottom<=c.bottom&&b.width>=44&&b.right<=innerWidth})()`),true);
 }
 await writeFile('/tmp/hhf-photo-composer.png',Buffer.from((await cmd('Page.captureScreenshot')).data,'base64'));
 await js('window.hold=true');await click('.coach-send');await wait('document.querySelector("coach-view").sending');
 assert.equal(await js('document.querySelector(".coach-send").disabled'),true);
 await js('window.hold=false');await wait('!document.querySelector("coach-view").sending');
 assert.equal(await js('!!document.querySelector("[data-attachment]")'),false);
 assert.equal(await js(`window.calls.at(-1).messages.at(-1).content.some(c=>c.type==='image_url'&&c.image_url.url.startsWith('data:image/jpeg;base64,'))`),true);
 assert.equal(await js(`window.calls.at(-1).messages.at(-1).content.some(c=>c.type==='text'&&c.text.includes('这张图片'))`),true);
 assert.equal(await js('!!document.querySelector(".coach-sent-photo")'),true);
 assert.equal(await js("window.companions.length"),0);
 await js('import("./src/lib/db.js").then(({prefs})=>prefs.save({foodCompanionEnabled:true}))');
 await choose();
 await wait('!!document.querySelector("[data-attachment] img")');
 await click('.coach-send');
 await wait('!document.querySelector("coach-view").sending');
 await wait('!!document.querySelector(".food-companion__hood:not([hidden])")');
 assert.equal(await js("window.companions.length"),1);
 assert.match(await js('document.querySelector(".food-companion__origin").textContent'),/馒头在中国有很长的食用历史哦。/);
 assert.equal(await js('!!document.querySelector(".coach-bubble--assistant strong")'),false);
 assert.equal(await js(speaking), true);
 await writeFile('/tmp/luli-chat-390.png',Buffer.from((await cmd('Page.captureScreenshot')).data,'base64'));
 await wait(speechHeight + ' === 0');
 await click(replay);
 await wait(speechHeight + ' >= 76');
 assert.match(await js('document.querySelector(".food-companion__origin").innerText'), /馒头在中国/);
 assert.equal(await js("window.companions.length"),1, "Replaying speech only reuses the current result");
 await choose();await wait('!!document.querySelector("[data-attachment] img")');await js('window.failNext=true');await click('.coach-send');
 await wait('document.querySelector("#coach-status").textContent.includes("图片已保留")');
 const users=await js('document.querySelectorAll(".coach-bubble--user").length');
 assert.equal(await js('!!document.querySelector("[data-attachment] img")'),true);
 await click('.coach-send');await wait('!document.querySelector("coach-view").sending');
 assert.equal(await js('document.querySelectorAll(".coach-bubble--user").length'),users);
 await choose(true);await wait('document.querySelector("#coach-status").textContent.includes("读取失败")');
 assert.equal(await js('document.querySelector(".coach-send").disabled'),true);
 await choose();await wait('!!document.querySelector("[data-attachment] img")');await click('[data-remove-photo]');
 assert.equal(await js('!!document.querySelector("[data-attachment]")'),false);
 await choose();await wait('!!document.querySelector("[data-attachment] img")');
 await js(`document.querySelector('#coach-text').value='这杯饮料怎么样';document.querySelector('#coach-text').dispatchEvent(new Event('input'))`);
 await click('.coach-send');await wait('!document.querySelector("coach-view").sending');
 assert.equal(await js(`window.calls.at(-1).messages.at(-1).content.some(c=>c.text==='这杯饮料怎么样')`),true);
 // Leaving while a response is pending must preserve the draft and reject the late response.
 await choose();await wait('!!document.querySelector("[data-attachment] img")');
 await js(`document.querySelector('#coach-text').value='离开后重试';document.querySelector('#coach-text').dispatchEvent(new Event('input'));window.hold=true`);
 await click('.coach-send');await wait('window.calls.at(-1).messages.at(-1).content.some(c=>c.text==="离开后重试")');
 await js('window.previousCoach=document.querySelector("coach-view");true');
 await click('#bottom-nav a[href="#/home"]');await wait('!!document.querySelector("diary-view")');
 await js('window.hold=false');await sleep(150);
 await click('#bottom-nav a[href="#/coach"]');await wait('!!document.querySelector("[data-attachment] img")');
 assert.equal(await js('document.querySelector("#coach-text").value'),'离开后重试');
 assert.match(await js('document.querySelector("#coach-status").textContent'),/已暂停等待回复/);
 const beforeRetry=await js('document.querySelectorAll(".coach-bubble--user").length');
 assert.equal(await js('document.querySelector("coach-view").history.at(-1).role'),'user');
 await click('.coach-send');await wait('!document.querySelector("coach-view").sending');
 assert.equal(await js('document.querySelectorAll(".coach-bubble--user").length'),beforeRetry);
 await click('#bottom-nav a[href="#/home"]');await wait('!!document.querySelector("diary-view")');
 await click('#bottom-nav a[href="#/coach"]');await wait('!!document.querySelector("#coach-text")');
 assert.equal(await js('!!document.querySelector(".coach-sent-photo")'),true);
 // Starting plan chat must not attach or erase an unrelated photo draft.
 await choose();await wait('!!document.querySelector("[data-attachment] img")');
 await js(`document.querySelector('#coach-text').value='等下再问这张图';document.querySelector('#coach-text').dispatchEvent(new Event('input'));location.hash='#/fitness'`);
 await wait('!!document.querySelector("fitness-plan-view")');
 await js("window.planProposal=true;location.hash='#/coach?request=plan'");
 await wait('!!document.querySelector("coach-view") && !document.querySelector("coach-view").sending && window.calls.at(-1).messages.at(-1).content.includes?.("完整的饮食")');
 assert.equal(await js('document.querySelector("#coach-text").value'),'等下再问这张图');
 assert.equal(await js('!!document.querySelector("[data-attachment] img")'),true);
 await click('[data-remove-photo]');
 await js(`document.querySelector('#coach-text').value='';document.querySelector('#coach-text').dispatchEvent(new Event('input'))`);
 await wait('!!document.querySelector("[data-confirm-plan]")');
 assert.equal(await js(`(async()=>{
   const {prefs}=await import("./src/lib/db.js");
   const {savePlanDraft}=await import("./src/lib/coach-plan.js");
   const before=JSON.stringify((await prefs.load()).coachPlanDraft);
   await Promise.all([prefs.save({coachTabEnabled:false}),prefs.save({showFasting:true})]);
   const saved=await prefs.load();
   const controller=new AbortController();
   const stopped=savePlanDraft({...saved.coachPlanDraft,title:"Canceled"},controller.signal);
   controller.abort();
   try { await stopped; return false; } catch (error) { if (error.name !== "AbortError") throw error; }
   return saved.coachTabEnabled === false && saved.showFasting === true && before === JSON.stringify((await prefs.load()).coachPlanDraft);
 })()`), true);
 await click('[data-confirm-plan]');
 await wait('!document.querySelector("coach-view").planDraft && document.querySelector("#coach-status").textContent.includes("今日摄入")');
 assert.match(await js('document.querySelector("#coach-status").textContent'),/今日摄入/);
 await click('#bottom-nav a[href="#/home"]');await wait('!!document.querySelector(".calorie-ring__sub") && !document.querySelector("[data-coach-nutrition]")');
 assert.match(await js('document.querySelector(".calorie-ring__sub").textContent'),/2,?000/);
 await click('#bottom-nav a[href="#/fitness"]');await wait('!!document.querySelector("fitness-plan-view")');
 await wait('document.querySelector("fitness-plan-view").textContent.includes("一起好好吃饭")');
 assert.equal(await js('!!document.querySelector(".fitness-meal-guidance")'), false);
 assert.match(await js(`(async () => {
   const { prefs } = await import("./src/lib/db.js");
   return (await prefs.load()).fitnessPlan.nutrition.guidance;
 })()`), /早餐燕麦和鸡蛋/);
 await click('[data-edit]');
 await js(`const minutes=document.querySelector('#fitness-minutes');minutes.value='45';minutes.dispatchEvent(new Event('input'))`);
 await click('[data-rhythm] button[type="submit"]');
 await wait('!document.querySelector("[data-rhythm]") && document.querySelector("[data-duration]").textContent.includes("45")');
 // New plans cannot retroactively create a week of expected workouts.
 await click('[data-previous-week]');
 assert.equal(await js('document.querySelectorAll(".fitness-day.is-training").length'),0);
 assert.match(await js('document.querySelector(".fitness-week-count").textContent'), /历史安排未知/);
 // Supply an actual older prescription, then reopen the normal view and check its workout.
 await js(`(async () => {
   const { rawStore } = await import("./src/lib/db.js");
   const view = document.querySelector("fitness-plan-view");
   await (await rawStore("planRevisions")).put({ revision:0, validFrom:view.week, validTo:null, source:"migration",
     zone:"Asia/Shanghai", recordedAt:new Date().toISOString(), basedOn:null,
     content:{ trainingDays:[1], sessionMinutes:15, title:"上周", instructions:"上周散步" } });
   return true;
 })()`);
 await click('#bottom-nav a[href="#/home"]');
 await wait('!!document.querySelector("diary-view")');
 await click('#bottom-nav a[href="#/fitness"]');
 await click('[data-previous-week]');
 const priorWorkout=await js('[...document.querySelectorAll(".fitness-day.is-training")][0].dataset.fitnessDate');
 await click(`[data-fitness-date="${priorWorkout}"]`);
 await click('[data-view-workout]');
 assert.match(await js('document.querySelector(".fitness-actions").textContent'), /上周散步/);
 await click('[data-fitness-complete]');
 await wait('!document.querySelector(".fitness-dialog")');
 assert.match(await js(`document.querySelector('[data-fitness-date="${priorWorkout}"]').textContent`),/已练不欠/);
 await click('#bottom-nav a[href="#/home"]');await wait('!!document.querySelector("diary-view")');
 await click('#bottom-nav a[href="#/fitness"]');await click('[data-previous-week]');
 await click(`[data-fitness-date="${priorWorkout}"]`);
 await click('[data-view-workout]');
 await click('[data-fitness-complete]');
 await wait('!document.querySelector(".fitness-dialog")');
 assert.doesNotMatch(await js(`document.querySelector('[data-fitness-date="${priorWorkout}"]').textContent`),/已练不欠/);
 assert.match(await js('document.querySelector("[data-duration]").textContent'),/45/);
 assert.equal(await js(`(async()=>{
   const {prefs}=await import("./src/lib/db.js");
   const expected=(await prefs.load()).fitnessPlan;
   try {
     await prefs.updateFitnessPlan(expected,{trainingDays:expected.trainingDays,sessionMinutes:45,title:"  ",instructions:"有效训练"});
     return false;
   } catch {}
   try {
     await prefs.updateFitnessPlan(expected,{trainingDays:expected.trainingDays,sessionMinutes:45,title:"有效名称",instructions:"  "});
     return false;
   } catch {}
   return JSON.stringify((await prefs.load()).fitnessPlan) === JSON.stringify(expected);
 })()`), true);
 await click('[data-edit]');
 await js(`const blankFitnessTitle=document.querySelector('[data-rhythm] input[name="title"]');blankFitnessTitle.value='  ';blankFitnessTitle.dispatchEvent(new Event('input',{bubbles:true}))`);
 assert.equal(await js('document.querySelector("[data-rhythm] button[type=submit]").disabled'),true);
 await js(`const restoredFitnessTitle=document.querySelector('[data-rhythm] input[name="title"]');restoredFitnessTitle.value='一起好好吃饭';restoredFitnessTitle.dispatchEvent(new Event('input',{bubbles:true}))`);
 await click('[data-rhythm] button[type="submit"]');
 await wait('!document.querySelector("[data-rhythm]")');
 await click('#bottom-nav a[href="#/coach"]');await wait('!!document.querySelector("#coach-photo")');
 await js('window.planProposal=false');
 // A food suggestion must still require review, and save exactly one diary entry.
 await js('window.foodProposal=true');await choose();await wait('!!document.querySelector("[data-attachment] img")');
 await click('.coach-send');await wait('!!document.querySelector("[data-confirm]")');
 assert.equal(await js('(async()=>{const {foodEntries}=await import("./src/lib/db.js");return (await foodEntries.all()).length})()'),0);
 await click('[data-confirm="0"]');await wait('!!document.querySelector("entry-form button[type=submit]")');
 await click('entry-form button[type=submit]');await wait('!!document.querySelector("diary-view")');
 assert.equal(await js('(async()=>{const {foodEntries}=await import("./src/lib/db.js");return (await foodEntries.all()).filter(e=>e.name==="图片饮料").length})()'),1);
 await wait('!!document.querySelector(".meal-card__luli") && !!document.querySelector(".food-item__pills span")');
 await click('#bottom-nav a[href="#/coach"]');await wait('!!document.querySelector("#coach-text")');
 assert.equal(await js('!!document.querySelector("[data-confirm]")'),false);
 const beforeReload = await js('document.querySelectorAll(".coach-bubble--user").length');
 await cmd('Emulation.setEmulatedMedia',{features:[{name:'prefers-reduced-motion',value:'reduce'}]});
 await cmd('Page.reload',{ignoreCache:true});
 await wait('!!document.querySelector("welcome-view button")');
 assert.equal(await js(`[...document.querySelectorAll(".welcome-view__glyph, .welcome-view__cta")].every(
   el => getComputedStyle(el).opacity === "1" && getComputedStyle(el).animationName === "none"
 )`), true);
 await click('welcome-view button');
 await wait('!!document.querySelector("#coach-photo")');
 assert.equal(await js('document.querySelectorAll(".coach-bubble--user").length'),beforeReload);
 await installMock();
 await wait(`!!document.querySelector('${more} [data-act="week"]')`);
 assert.deepEqual(await tagLabels(), fixedLabels);
 const beforeWeekly = await js('window.calls.length');
 await click(`${more} summary`);
 await click(`${more} [data-act="week"]`);
 await wait(`window.calls.length > ${beforeWeekly} && !document.querySelector('coach-view').sending`);
 assert.match(await js('window.calls.at(-1).messages.at(-1).content'), /我这周表现如何/);
 await js(`(async () => {
   const { newMeal, commitMeal } = await import('./src/features/diary/meal-task.js');
   for (const [action, name] of [['note', '营养待补测试'], ['plan', '待吃测试'], ['save', '草稿测试']]) {
     const task = newMeal();
     task.draft.name = name;
     await commitMeal(task, action);
   }
   window.dispatchEvent(new Event('meal-update'));
 })()`);
 await wait(`document.querySelector('${more} [data-act="resume"]')?.textContent === '补营养'`);
 assert.deepEqual(await tagLabels(), fixedLabels);
 await click(`${more} summary`);
 assert.deepEqual(await visibleMenu(), ['相册选图', '记一餐', '拍菜单选餐', '补营养', '周回顾']);
 await writeFile('/tmp/luli-more-390.png',Buffer.from((await cmd('Page.captureScreenshot')).data,'base64'));
 await click(`${more} [data-act="resume"]`);
 await wait('document.querySelector(".meal-dialog[open] input[name=name]")?.value === "营养待补测试"');
 await click('.meal-dialog [data-act="close"]');
 await click('.coach-attach-menu summary');
 await click(`${more} [data-act="menu"]`);
 await wait('document.querySelector(".meal-dialog[open] header strong")?.textContent === "菜单选餐"');
 await js(`(async()=>{
   const canvas=document.createElement("canvas");
   const image=await new Promise(resolve=>canvas.toBlob(resolve));
   const files=new DataTransfer();
   files.items.add(new File([image],"menu.png",{type:"image/png"}));
   const input=document.querySelector('.meal-dialog input[name="image"]');
   input.files=files.files;
   input.dispatchEvent(new Event("input",{bubbles:true}));
 })()`);
 await click('.meal-dialog [data-act="read"]');
 await wait('document.querySelector(".meal-dialog input[name=name]")?.value==="鸡肉饭"');
 const prompt=await js("window.menuRequest.messages[0]");
 assert.equal(prompt.role,"system");
 assert.match(prompt.content,/按顺序抄录.*缺失或模糊留空.*只输出 JSON 数组/);
 assert.equal(await js('window.menuRequest.messages[1].content.some(c=>c.type==="image_url")'),true);
 assert.equal(await js("window.companions.length"),0);
 console.log('PASS fixed shortcuts below input, recommendation and camera, plus menu, pending task priority, draft and photo visibility, 320/390px.');
 console.log('PASS welcome character timing, reduced motion, returning launch welcome, Luli artwork and speech module, removed chat microphone, reset and assistant labels; single image selection; image-only and text+image requests; loading; error retry without duplicate; removal/reselect; rerender retention; 320/390px bounds. navigation cancellation, draft restoration, persisted thumbnail and photo-to-diary confirmation. Screenshot /tmp/hhf-photo-composer.png');
});
