// @ts-check
import { PROVIDERS, resolveProviderModel } from "../lib/ai/providers.js";
import { saveProviderKey, loadProviderKey } from "../lib/ai/key-storage.js";
import { prefs } from "../lib/db.js";

export const bailianKey = /^sk-[a-z0-9_-]{12,}$/i;

export async function connectCoachKey(key, signal) {
  if (!bailianKey.test(key)) throw new Error("请单独发我百炼 Key。");
  const previous = await loadProviderKey("bailian");
  const model = resolveProviderModel("bailian", previous?.model, "primary");
  const response = await PROVIDERS.bailian.send({ apiKey: key, model }, {
    systemPrompt: "Reply OK.", messages: [{ role: "user", text: "Connection test. Reply OK." }],
    tools: [], maxTokens: 32, signal: AbortSignal.any([signal, AbortSignal.timeout(25000)])
  });
  signal.throwIfAborted();
  if (!response.text?.trim()) throw new Error("验证失败");
  await saveProviderKey("bailian", key, { model });
  await prefs.save({ aiFeaturesEnabled: true });
}
