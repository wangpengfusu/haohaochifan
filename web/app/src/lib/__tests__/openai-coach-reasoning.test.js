import { test } from "node:test";
import assert from "node:assert/strict";
import { openAiCompatibleSend, openAiMessages, BAILIAN_BASE_URL } from "../ai/providers.js";
const req = {systemPrompt:"test",messages:[{role:"user",text:"饭"}],tools:[]};
test("Bailian pins endpoint, normalizes old model and disables thinking for tool calls", async t => {
  let captured;
  t.mock.method(globalThis,"fetch",async (url,init) => {
    captured={url,init,body:JSON.parse(init.body)};
    return Response.json({choices:[{finish_reason:"tool_calls",message:{content:null,tool_calls:[{id:"t1",function:{name:"read_diary",arguments:'{"day":"today"}'}}]}}]});
  });
  const result = await openAiCompatibleSend({apiKey:"test",baseUrl:"https://old.example/v1",model:"gpt-old",reasoningEffort:"high"}, {...req,tools:[{name:"read_diary",description:"read",inputSchema:{type:"object"}}]});
  assert.equal(captured.url, BAILIAN_BASE_URL+"/chat/completions");
  assert.equal(captured.init.redirect,"error");
  assert.equal(captured.body.model,"qwen3.7-plus");
  assert.equal(captured.body.enable_thinking,false);
  assert.equal(captured.body.max_tokens,4096);
  assert.equal(captured.body.reasoning,undefined);
  assert.equal(captured.body.reasoning_effort,undefined);
  assert.deepEqual(result.toolCalls,[{id:"t1",name:"read_diary",input:{day:"today"}}]);
  assert.deepEqual(openAiMessages({role:"user",toolResults:[{id:"t1",output:{calories:200}}]}),[{role:"tool",tool_call_id:"t1",content:'{"calories":200}'}]);
});
test("Bailian stream accepts usage-only chunk and rejects truncated or interrupted output", async t => {
  let payload = 'data: {"choices":[{"delta":{"content":"你好"}}]}\n\ndata: {"choices":[{"delta":{},"finish_reason":"stop"}]}\n\ndata: {"choices":[],"usage":{"total_tokens":5}}\n\ndata: [DONE]\n';
  let calls=0;
  t.mock.method(globalThis,"fetch",async()=>{calls++;return new Response(payload)});
  let delta="";
  const result=await openAiCompatibleSend({apiKey:"test"},{...req,onDelta:x=>delta+=x});
  assert.equal(result.text,"你好");assert.equal(delta,"你好");
  payload='data: {"choices":[{"delta":{"content":"partial"},"finish_reason":"length"}]}\n';
  await assert.rejects(openAiCompatibleSend({apiKey:"test"},{...req,onDelta:()=>{}}),/truncated/);
  payload='data: {"choices":[{"delta":{"content":"partial"}}]}\n';
  await assert.rejects(openAiCompatibleSend({apiKey:"test"},{...req,onDelta:()=>{}}),/before completion/);
  assert.equal(calls,3); // no implicit replay after partial output
});
test("Bailian HTTP errors propagate without switching channels",async t=>{
  let calls=0;t.mock.method(globalThis,"fetch",async()=>{calls++;return new Response("limited",{status:429})});
  await assert.rejects(openAiCompatibleSend({apiKey:"test"},req),/429/);assert.equal(calls,1);
});
