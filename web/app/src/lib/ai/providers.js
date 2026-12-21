// @ts-check
// Fixed Beijing Bailian channel for food analysis and Coach.
import { escapeAttr } from "../ui/html.js";
import { t } from "../i18n/index.js";

/**
 * @typedef {Object} AiTool
 * @property {string} name
 * @property {string} description
 * @property {Object} inputSchema JSON Schema for the tool's input object
 */

/**
 * @typedef {Object} AiToolCall
 * @property {string} id
 * @property {string} name
 * @property {any} input
 * @property {string} [thoughtSignature]   gemini-3 signed function call (must round-trip)
 */

/**
 * @typedef {Object} AiMessage
 * @property {"user"|"assistant"} role
 * @property {string} [text]
 * @property {{mimeType: string, base64: string}} [image] single image (coach / legacy)
 * @property {{mimeType: string, base64: string}[]} [images] multi-angle meal photos
 * @property {AiToolCall[]} [toolCalls]           assistant turn requesting tool use
 * @property {{id: string, output: any}[]} [toolResults]  user turn answering tool calls
 */

/**
 * Resolve image list from a message (`images` wins; else singular `image`).
 * @param {AiMessage} m
 * @returns {{mimeType: string, base64: string}[]}
 */
export function messageImages(m) {
  if (m.images?.length) return m.images;
  if (m.image) return [m.image];
  return [];
}

/** @typedef {Object} AiResponse
 * @property {string} text
 * @property {AiToolCall[]} toolCalls
 */

/**
 * @typedef {Object} AiRequest
 * @property {string} systemPrompt
 * @property {AiMessage[]} messages
 * @property {AiTool[]} tools
 * @property {AbortSignal} [signal]
 * @property {(delta: string) => void} [onDelta] text fragments while streaming
 * @property {number} [maxTokens] response cap for providers that require one (Anthropic); default 4096
 */

/**
 * Strips inline reasoning some local models embed in content
 * (`<think>…</think>`; Qwen-class via LM Studio / Ollama — Codeberg #97).
 * Blocks span streamed chunks, so this runs on the assembled text only.
 * A trailing unterminated open tag is cut to the end: its content is
 * reasoning, never the answer. Mirrors Android
 * OpenAICompatibleClient.stripThinking.
 * @param {string} text
 * @returns {string}
 */
export function stripThinkBlocks(text) {
  const closed = text.replace(/<think(?:ing)?>[\s\S]*?<\/think(?:ing)?>/gi, "");
  const open = closed.search(/<think(?:ing)?>/i);
  if (open < 0) return closed.trim();
  return closed.slice(0, open).trim();
}

/**
 * True when a URL would send credentials over unencrypted http:// to a
 * non-loopback host. Shared by the settings save-time guard and the dispatch
 * gate. Unparsable URLs fail closed.
 * @param {string|undefined} url
 * @returns {boolean}
 */
export function isInsecureHttpUrl(url) {
  if (!url || !url.startsWith("http://")) return false;
  try {
    const host = new URL(url).hostname.toLowerCase();
    return host !== "localhost" && host !== "127.0.0.1" && host !== "::1" && host !== "[::1]";
  } catch {
    return true;
  }
}

/**
 * Cleartext gate (Android AiHttp.assertCleartextAllowed parity): an http://
 * URL to a non-loopback host would send the API key unencrypted, so dispatch
 * sites reject it unless the user enabled "Allow insecure HTTP" in Settings →
 * AI. Loopback (localhost / 127.0.0.1 / ::1) stays allowed unconditionally —
 * that is the default local LLM setup.
 * @param {string|undefined} url
 * @param {boolean} allowInsecureHttp
 */
export function assertCleartextAllowed(url, allowInsecureHttp) {
  if (allowInsecureHttp || !isInsecureHttpUrl(url)) return;
  throw new Error(t("errors.insecure_http_blocked"));
}

/**
 * @param {{apiKey: string, model?: string, baseUrl?: string, reasoningEffort?: string, visionModel?: string}} config
 * @param {AiRequest} req
 * @returns {Promise<AiResponse>}
 */
export async function openAiCompatibleSend(config, req) {
  if (req.onDelta && !req.tools.length) return openAiCompatibleSendStreaming(config, req);
  const base = BAILIAN_BASE_URL;
  const model = resolveProviderModel("bailian", config.model);
  const messages = [{ role: "system", content: req.systemPrompt }, ...req.messages.flatMap(openAiMessages)];
  const body = {
    model,
    messages,
    tools: req.tools.length ? req.tools.map((t) => ({ type: "function", function: { name: t.name, description: t.description, parameters: t.inputSchema } })) : undefined,
  };
  body.enable_thinking = false;
  body.max_tokens = req.maxTokens ?? 4096;
  const res = await fetch(`${base}/chat/completions`, {
    method: "POST",
    headers: { "content-type": "application/json", authorization: `Bearer ${config.apiKey}` },
    body: JSON.stringify(body),
    signal: req.signal ? AbortSignal.any([req.signal, AbortSignal.timeout(180000)]) : AbortSignal.timeout(180000),
    redirect: "error",
  });
  if (!res.ok) throw new Error(`百炼 API 错误 ${res.status}: ${await safeText(res)}`);
  const data = await res.json();
  if (data.choices?.[0]?.finish_reason === "length") throw new Error("Bailian response truncated");
  const msg = data.choices?.[0]?.message;
  if (!msg) throw new Error("Invalid Bailian response");
  const toolCalls = (msg.tool_calls ?? []).map((tc) => ({ id: tc.id, name: tc.function.name, input: JSON.parse(tc.function.arguments || "{}") }));
  return { text: stripThinkBlocks(msg.content ?? ""), toolCalls };
}

/**
 * @param {{apiKey: string, model?: string, baseUrl?: string, reasoningEffort?: string, visionModel?: string}} config
 * @param {AiRequest} req
 * @returns {Promise<AiResponse>}
 */
async function openAiCompatibleSendStreaming(config, req) {
  const base = BAILIAN_BASE_URL;
  const messages = [{ role: "system", content: req.systemPrompt }, ...req.messages.flatMap(openAiMessages)];
  const body = {
    model: resolveProviderModel("bailian", config.model),
    messages,
    stream: true,
  };
  body.enable_thinking = false;
  body.max_tokens = req.maxTokens ?? 4096;
  const res = await fetch(`${base}/chat/completions`, {
    method: "POST",
    headers: {
      "content-type": "application/json",
      accept: "text/event-stream",
      authorization: `Bearer ${config.apiKey}`,
    },
    body: JSON.stringify(body),
    signal: req.signal ? AbortSignal.any([req.signal, AbortSignal.timeout(180000)]) : AbortSignal.timeout(180000),
    redirect: "error",
  });
  if (!res.ok) throw new Error(`百炼 API 错误 ${res.status}: ${await safeText(res)}`);
  let text = "";
  let finished = false;
  await readSse(res, (payload) => {
    let json;
    try {
      json = JSON.parse(payload);
    } catch {
      throw new Error("Invalid Bailian stream");
    }
    if (json.error) throw new Error("Bailian stream error");
    const finish = json.choices?.[0]?.finish_reason;
    if (finish === "length") throw new Error("Bailian response truncated");
    if (finish === "stop") finished = true;
    const piece = json.choices?.[0]?.delta?.content;
    if (typeof piece === "string" && piece) {
      text += piece;
      req.onDelta?.(piece);
    }
  });
  // Thinking stripped after assembly (blocks span chunks); an empty result
  // throws so openAiCompatibleSend falls back to the non-streaming path.
  if (!finished) throw new Error("Bailian stream ended before completion");
  const cleaned = stripThinkBlocks(text);
  if (!cleaned) throw new Error("Empty streaming response");
  return { text: cleaned, toolCalls: [] };
}

/**
 * @param {AiMessage} m
 * @returns {any[]}
 */
export function openAiMessages(m) {
  if (m.role === "assistant" && m.toolCalls?.length) {
    return [{
      role: "assistant",
      content: m.text || null,
      tool_calls: m.toolCalls.map((tc) => ({ id: tc.id, type: "function", function: { name: tc.name, arguments: JSON.stringify(tc.input) } })),
    }];
  }
  if (m.role === "user" && m.toolResults?.length) {
    return m.toolResults.map((tr) => ({ role: "tool", tool_call_id: tr.id, content: JSON.stringify(tr.output) }));
  }
  const imgs = messageImages(m);
  if (imgs.length) {
    return [{
      role: m.role,
      content: [
        { type: "text", text: m.text || "" },
        ...imgs.map((img) => ({
          type: "image_url",
          image_url: { url: `data:${img.mimeType};base64,${img.base64}` },
        })),
      ],
    }];
  }
  return [{ role: m.role, content: m.text || "" }];
}

async function safeText(res) {
  try {
    return await res.text();
  } catch {
    return "(no body)";
  }
}

/**
 * Read Server-Sent Event `data:` payloads from a fetch Response.
 * @param {Response} res
 * @param {(payload: string) => void} onData
 */
async function readSse(res, onData) {
  if (!res.body) throw new Error("No response body for streaming");
  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  try {
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });
    const lines = buffer.split(/\r?\n/);
    buffer = lines.pop() ?? "";
    for (const line of lines) {
      if (!line.startsWith("data:")) continue;
      const payload = line.slice(5).trim();
      if (!payload || payload === "[DONE]") continue;
      onData(payload);
    }
  }
  if (buffer.startsWith("data:")) {
    const payload = buffer.slice(5).trim();
    if (payload && payload !== "[DONE]") onData(payload);
  }
  } finally {
    await reader.cancel().catch(() => {});
    reader.releaseLock();
  }
}

/**
 * @typedef {Object} ProviderMeta
 * @property {string} label
 * @property {(config: any, req: AiRequest) => Promise<AiResponse>} send
 * @property {string} defaultModel
 * @property {string} [defaultFallbackModel]
 * @property {string[]} models
 * @property {Object<string, string>} [modelTiers] Free-tier availability per model ("paid" | "varies"; missing = free)
 * @property {boolean} [supportsCustomModel]
 */

export const BAILIAN_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1";
/** @type {Record<string, ProviderMeta>} */
export const PROVIDERS = {
  bailian: {
    label: "阿里云百炼",
    send: openAiCompatibleSend,
    defaultModel: "qwen3.7-plus",
    models: ["qwen3.7-plus", "qwen4-max", "qwen3-vl-plus"],
  },
};

/**
 * Resolve a model id against a provider's curated list (Android-style).
 * @param {keyof typeof PROVIDERS|string} providerId
 * @param {string|null|undefined} model
 * @param {"primary"|"fallback"} [role]
 */
export function resolveProviderModel(providerId, model, role = "primary") {
  const meta = PROVIDERS[providerId];
  if (!meta) return model || "";
  const fallbackDefault = meta.defaultFallbackModel || meta.models[1] || meta.defaultModel;
  const preferred = role === "fallback" ? fallbackDefault : meta.defaultModel;
  const trimmed = (model || "").trim();
  if (!trimmed) return preferred;
  if (meta.supportsCustomModel) return trimmed;
  if (meta.models.includes(trimmed)) return trimmed;
  return preferred;
}

/**
 * Resolve the vision-model slot (upstream #195). Blank/unknown ids fall back
 * to the primary model — "same as Model" is the default behavior.
 * @param {keyof typeof PROVIDERS|string} providerId
 * @param {string|null|undefined} visionModel
 * @param {string} primaryModel already-resolved primary model id
 */
export function resolveVisionModel(providerId, visionModel, primaryModel) {
  const meta = PROVIDERS[providerId];
  const trimmed = (visionModel || "").trim();
  if (!trimmed || !meta) return primaryModel;
  if (meta.supportsCustomModel) return trimmed;
  if (meta.models.includes(trimmed)) return trimmed;
  return primaryModel;
}

/**
 * `<option>` list for the vision-model select (blank = same as Model).
 * @param {keyof typeof PROVIDERS|string} providerId
 * @param {string|null|undefined} visionModel
 * @param {string} primaryModel
 */
export function visionModelOptionsHtml(providerId, visionModel, primaryModel) {
  const meta = PROVIDERS[providerId];
  if (!meta) return "";
  const current = resolveVisionModel(providerId, visionModel, primaryModel);
  const opts = meta.models.map((id) => `<option value="${id}" ${id === current ? "selected" : ""}>${id}</option>`);
  if (meta.supportsCustomModel && visionModel && !meta.models.includes(visionModel)) {
    opts.push(`<option value="${escapeAttr(visionModel)}" selected>${escapeAttr(visionModel)} (custom)</option>`);
  }
  if (meta.supportsCustomModel) opts.push(`<option value="__custom__">Custom…</option>`);
  return opts.join("");
}

/**
 * @param {keyof typeof PROVIDERS|string} providerId
 * @param {string|null|undefined} selected
 * @param {"primary"|"fallback"} [role]
 */
export function modelSelectOptionsHtml(providerId, selected, role = "primary") {
  const meta = PROVIDERS[providerId];
  if (!meta) return "";
  const current = resolveProviderModel(providerId, selected, role);
  const tierTag = (id) => {
    const tier = meta.modelTiers?.[id];
    if (tier === "paid") return " (paid-only)";
    if (tier === "varies") return " (free tier varies)";
    return "";
  };
  const opts = meta.models.map(
    (id) => `<option value="${id}" ${id === current ? "selected" : ""}>${id}${tierTag(id)}</option>`
  );
  if (meta.supportsCustomModel && selected && !meta.models.includes(selected)) {
    opts.push(`<option value="${escapeAttr(selected)}" selected>${escapeAttr(selected)} (custom)</option>`);
  }
  if (meta.supportsCustomModel) {
    opts.push(`<option value="__custom__">Custom…</option>`);
  }
  return opts.join("");
}

