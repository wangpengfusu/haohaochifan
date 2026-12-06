import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PROVIDERS, resolveProviderModel } from "../ai/providers.js";
test("Bailian is the only selectable channel and matches Android models", () => {
  assert.deepEqual(Object.keys(PROVIDERS), ["bailian"]);
  const kotlin = readFileSync(new URL("../../../../../android/app/src/main/java/app/chompass/models/Bailian.kt", import.meta.url), "utf8");
  for (const model of PROVIDERS.bailian.models) assert.ok(kotlin.includes('"' + model + '"'));
  assert.equal(resolveProviderModel("bailian", "gpt-5.4-mini"), "qwen3.7-plus");
  assert.equal(resolveProviderModel("bailian", null), "qwen3.7-plus");
});
