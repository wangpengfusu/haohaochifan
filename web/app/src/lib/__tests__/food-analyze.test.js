// @ts-check
import { test } from "node:test";
import assert from "node:assert/strict";
import {
  ANALYSIS_PHASE,
  ANALYSIS_PHASE_STEPS,
  analyzeFoodEntry,
  isAbortError,
  phaseLabel,
} from "../ai/food-analyze.js";
import {
  PROVIDERS,
  resolveVisionModel,
  stripThinkBlocks,
} from "../ai/providers.js";

test("analysisPhases_matchAndroidCloudEntry", () => {
  assert.deepEqual(
    [...ANALYSIS_PHASE_STEPS],
    ["preparing", "looking_up_barcode", "calling_ai", "parsing"]
  );
  assert.equal(phaseLabel(ANALYSIS_PHASE.PREPARING), "Preparing request…");
  assert.equal(phaseLabel(ANALYSIS_PHASE.LOOKING_UP_BARCODE), "Checking barcodes…");
  assert.equal(phaseLabel(ANALYSIS_PHASE.CALLING_AI), "Calling AI…");
  assert.equal(phaseLabel(ANALYSIS_PHASE.PARSING), "Reading result…");
});

test("isAbortError_detectsAbortErrorName", () => {
  const err = new Error("aborted");
  err.name = "AbortError";
  assert.equal(isAbortError(err), true);
  assert.equal(isAbortError(new Error("boom")), false);
  assert.equal(isAbortError(null), false);
});

test("analyzeFoodEntry_emitsCallingAiThenParsing", async () => {
  const original = PROVIDERS.bailian.send;
  /** @type {string[]} */
  const phases = [];
  PROVIDERS.bailian.send = async () => ({
    text: JSON.stringify({
      name: "Oatmeal",
      mealType: "breakfast",
      calories: 300,
      proteinG: 10,
      carbsG: 50,
      fatG: 8,
    }),
    toolCalls: [],
  });
  try {
    const result = await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key" },
      text: "oatmeal",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
      onPhase: (p) => phases.push(p),
    });
    assert.deepEqual(phases, [ANALYSIS_PHASE.CALLING_AI, ANALYSIS_PHASE.PARSING]);
    assert.equal(result.name, "Oatmeal");
    assert.equal(result.calories, 300);
    assert.equal(result.source, "ai_estimated");
  } finally {
    PROVIDERS.bailian.send = original;
  }
});


test("analyzeFoodEntry_sendsAllImagesOnMessage", async () => {
  const original = PROVIDERS.bailian.send;
  /** @type {any} */
  let capturedReq = null;
  PROVIDERS.bailian.send = async (_config, req) => {
    capturedReq = req;
    return {
      text: JSON.stringify({
        name: "Salad",
        mealType: "lunch",
        calories: 250,
        proteinG: 12,
        carbsG: 20,
        fatG: 10,
      }),
      toolCalls: [],
    };
  };
  const imgA = { mimeType: "image/jpeg", base64: "aaa" };
  const imgB = { mimeType: "image/jpeg", base64: "bbb" };
  const imgC = { mimeType: "image/jpeg", base64: "ccc" };
  try {
    await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key" },
      images: [imgA, imgB, imgC],
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
    });
    assert.ok(capturedReq);
    const msg = capturedReq.messages[0];
    assert.deepEqual(msg.images, [imgA, imgB, imgC]);
    assert.equal(msg.image, undefined);
    assert.match(msg.text, /3 photos/);
    assert.doesNotMatch(msg.text, /first image included/);
  } finally {
    PROVIDERS.bailian.send = original;
  }
});

test("companion is opt-in and only receives the last image, even if it fails", async () => {
  const original = PROVIDERS.bailian.send;
  const images = ["first", "last"].map(base64 => ({ mimeType: "image/jpeg", base64 }));
  const decorations = [];
  PROVIDERS.bailian.send = async (_config, request) => {
    if (request.systemPrompt.includes("头套")) {
      decorations.push(request.messages[0].image);
      throw new Error("Simulated decoration failure");
    }
    assert.deepEqual(request.messages[0].images, images);
    return {
      text: JSON.stringify({ name: "Salad", calories: 250, proteinG: 12, carbsG: 20, fatG: 10 }),
      toolCalls: [],
    };
  };
  try {
    for (const enabled of [undefined, false, true]) {
      const result = await analyzeFoodEntry({
        providerId: "bailian",
        config: { apiKey: "test-key" },
        images,
        prefsOverride: /** @type {any} */ ({ foodCompanionEnabled: enabled }),
      });
      assert.equal(result.calories, 250);
      assert.deepEqual(decorations, enabled ? [images[1]] : []);
    }
  } finally {
    PROVIDERS.bailian.send = original;
  }
});

test("analyzeFoodEntry_singleImageUsesSingularField", async () => {
  const original = PROVIDERS.bailian.send;
  /** @type {any} */
  let capturedReq = null;
  PROVIDERS.bailian.send = async (_config, req) => {
    capturedReq = req;
    return {
      text: JSON.stringify({
        name: "Apple",
        mealType: "snack",
        calories: 95,
        proteinG: 0,
        carbsG: 25,
        fatG: 0,
      }),
      toolCalls: [],
    };
  };
  const img = { mimeType: "image/jpeg", base64: "xyz" };
  try {
    await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key" },
      image: img,
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
    });
    assert.ok(capturedReq);
    const msg = capturedReq.messages[0];
    assert.deepEqual(msg.image, img);
    assert.equal(msg.images, undefined);
  } finally {
    PROVIDERS.bailian.send = original;
  }
});


test("analyzeFoodEntry_parsesAndReconcilesConstituents", async () => {
  const original = PROVIDERS.bailian.send;
  /** @type {string|undefined} */
  let systemSeen;
  PROVIDERS.bailian.send = async (_config, req) => {
    systemSeen = req.systemPrompt;
    return ({
    text: JSON.stringify({
      name: "Eggs and toast",
      mealType: "breakfast",
      calories: 200,
      proteinG: 14,
      carbsG: 18,
      fatG: 8,
      quantityG: 120,
      fiberG: 2,
      constituents: [
        {
          name: "Egg",
          calories: 100,
          protein: 8,
          carbs: 2,
          fat: 6,
          serving_size_grams: 60,
          emoji: "🥚",
          sugar: 0.4,
          cholesterol: 160,
          omega_3: 0.5,
          vitamin_b12: 0.4,
          unit_options: [{ unit: "piece", quantity: 1, grams_per_unit: 60 }],
        },
        {
          name: "Toast",
          calories: 100,
          protein: 6,
          carbs: 16,
          fat: 2,
          serving_size_grams: 60,
          unit_options: [{ unit: "slice", quantity: 1, grams_per_unit: 60 }],
        },
      ],
    }),
    toolCalls: [],
  });
  };
  try {
    const result = await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key", model: "claude-sonnet-5" },
      text: "eggs and toast",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
    });
    assert.equal(result.name, "Eggs and toast");
    assert.equal(result.fiberG, 2);
    // Constituents gate (enabled): the system prompt requests per-ingredient
    // micros and the ±20% micro-sum rule (benchmark production_text_constituents_micro).
    assert.ok(systemSeen);
    assert.ok(systemSeen.includes("added_sugar"));
    assert.ok(systemSeen.includes("vitamin_b12"));
    assert.ok(systemSeen.includes("±20%"));
    assert.ok(Array.isArray(result.constituents));
    assert.equal(result.constituents.length, 2);
    // Constituent rows sum exactly, so micros ride through unscaled.
    assert.equal(result.constituents[0].sugarG, 0.4);
    assert.equal(result.constituents[0].omega3G, 0.5);
    assert.equal(result.constituents[0].vitaminB12Mcg, 0.4);
    assert.equal(result.constituents[1].sugarG, null);
    const sumCal = result.constituents.reduce((a, c) => a + c.calories, 0);
    const sumG = result.constituents.reduce((a, c) => a + c.servingSizeGrams, 0);
    assert.equal(sumCal, 200);
    assert.equal(Math.round(sumG * 10) / 10, 120);
    assert.equal(result.constituents[0].selectedServingUnit, "piece");
  } finally {
    PROVIDERS.bailian.send = original;
  }
});

test("analyzeFoodEntry_respectsMealConstituentsOptOut", async () => {
  const original = PROVIDERS.bailian.send;
  /** @type {string|undefined} */
  let systemSeen;
  PROVIDERS.bailian.send = async (_config, req) => {
    systemSeen = req.systemPrompt;
    return {
      text: JSON.stringify({
        name: "Eggs and toast",
        mealType: "breakfast",
        calories: 200,
        proteinG: 14,
        carbsG: 18,
        fatG: 8,
        quantityG: 120,
        constituents: [
          {
            name: "Egg",
            calories: 100,
            protein: 7,
            carbs: 1,
            fat: 7,
            serving_size_grams: 60,
          },
          {
            name: "Toast",
            calories: 100,
            protein: 7,
            carbs: 17,
            fat: 1,
            serving_size_grams: 60,
          },
        ],
      }),
      toolCalls: [],
    };
  };
  try {
    const result = await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key" },
      text: "eggs and toast",
      prefsOverride: /** @type {any} */ ({
        aiFallbackEnabled: false,
        mealConstituentsEnabled: false,
      }),
    });
    assert.ok(systemSeen);
    assert.equal(systemSeen.includes("constituents"), false);
    assert.equal(systemSeen.includes("added_sugar"), false);
    assert.deepEqual(result.constituents, []);
  } finally {
    PROVIDERS.bailian.send = original;
  }
});

test("analyzeFoodEntry_migratesOldModelsAndRespectsConstituentsSwitch", async () => {
  const original = PROVIDERS.bailian.send;
  /** @type {string[]} */
  const systems = [];
  PROVIDERS.bailian.send = async (_config, req) => {
    systems.push(req.systemPrompt);
    return {
      text: JSON.stringify({ name: "Meal", calories: 100, proteinG: 1, carbsG: 1, fatG: 1 }),
      toolCalls: [],
    };
  };
  try {
    await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key", model: "claude-sonnet-5" },
      text: "meal",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
    });
    await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key", model: "claude-haiku-4-5" },
      text: "meal",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
    });
    await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key", model: "claude-sonnet-5" },
      text: "meal",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false, mealConstituentsEnabled: false }),
    });
  } finally {
    PROVIDERS.bailian.send = original;
  }
  assert.equal(systems[0].includes("constituents"), true);
  assert.equal(systems[0].includes("added_sugar"), true);
  assert.equal(systems[0].includes("Each constituent micronutrient MUST sum"), true);
  assert.equal(systems[1].includes("constituents"), true);
  assert.equal(systems[1].includes("added_sugar"), true);
  assert.equal(systems[1].includes("Each constituent micronutrient MUST sum"), true);
  assert.equal(systems[2].includes("constituents"), false);
});


test("analyzeFoodEntry_dropsFarConstituentsKeepsMicros", async () => {
  const original = PROVIDERS.bailian.send;
  PROVIDERS.bailian.send = async () => ({
    text: JSON.stringify({
      name: "Meal",
      mealType: "lunch",
      calories: 600,
      proteinG: 40,
      carbsG: 50,
      fatG: 20,
      quantityG: 400,
      sodiumMg: 500,
      constituents: [
        {
          name: "Crumb",
          calories: 5,
          protein: 0.1,
          carbs: 1,
          fat: 0,
          serving_size_grams: 2,
        },
      ],
    }),
    toolCalls: [],
  });
  try {
    const result = await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key" },
      text: "meal",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
    });
    assert.deepEqual(result.constituents, []);
    assert.equal(result.calories, 600);
    assert.equal(result.sodiumMg, 500);
  } finally {
    PROVIDERS.bailian.send = original;
  }
});





test("analyzeFoodEntry_leavesCapToProviderDefault", async () => {
  const original = PROVIDERS.bailian.send;
  /** @type {Array<number|undefined>} */
  const maxTokensSeen = [];
  PROVIDERS.bailian.send = async (_config, req) => {
    maxTokensSeen.push(req.maxTokens);
    return {
      text: JSON.stringify({ name: "Meal", calories: 100, proteinG: 1, carbsG: 1, fatG: 1 }),
      toolCalls: [],
    };
  };
  try {
    await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key", model: "claude-sonnet-5" },
      text: "meal",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
    });
    await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key", model: "claude-haiku-4-5" },
      text: "meal",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
    });
    await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key", model: "claude-sonnet-5" },
      text: "meal",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false, mealConstituentsEnabled: false }),
    });
  } finally {
    PROVIDERS.bailian.send = original;
  }
  // The client no longer forces a response-token floor: analyze requests
  // leave maxTokens unset so the provider default applies, regardless of
  // prompt kind or constituents toggle.
  assert.equal(maxTokensSeen[0], undefined);
  assert.equal(maxTokensSeen[1], undefined);
  assert.equal(maxTokensSeen[2], undefined);
});


test("stripThinkBlocks_matchesAndroidStripThinking", () => {
  // #97: local reasoning models inline <think> in content; blocks span
  // streamed chunks so the strip runs on assembled text only.
  assert.equal(stripThinkBlocks('<think>reasoning</think>{"calories":200}'), '{"calories":200}');
  assert.equal(stripThinkBlocks('<thinking>\nline one\nline two\n</thinking>\n{"name":"toast"}'), '{"name":"toast"}');
  assert.equal(stripThinkBlocks('{"calories":200}<think>half-finished reasoning that never'), '{"calories":200}');
  assert.equal(stripThinkBlocks("<think>only reasoning {\"calories\":9999} more"), "");
  assert.equal(stripThinkBlocks("```json\n{\"calories\":200}\n```"), "```json\n{\"calories\":200}\n```");
  assert.equal(stripThinkBlocks('<think>a</think>{"a":1}<think>b</think>'), '{"a":1}');
});

test("analyzeFoodEntry_microsSendFailure_retriesOnceWithMacrosPrompt", async () => {
  const original = PROVIDERS.bailian.send;
  /** @type {string[]} */
  const systems = [];
  /** @type {Array<number|undefined>} */
  const maxTokens = [];
  let calls = 0;
  PROVIDERS.bailian.send = async (_config, req) => {
    calls += 1;
    systems.push(req.systemPrompt);
    maxTokens.push(req.maxTokens);
    if (calls === 1) throw new Error("provider 500");
    return {
      text: JSON.stringify({
        name: "Meal",
        calories: 200,
        proteinG: 14,
        carbsG: 18,
        fatG: 8,
        quantityG: 120,
        constituents: [
          { name: "Egg", calories: 100, protein: 8, carbs: 2, fat: 6, serving_size_grams: 60 },
        ],
      }),
      toolCalls: [],
    };
  };
  try {
    const result = await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key", model: "claude-sonnet-5" },
      text: "meal",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
    });
    assert.equal(result.name, "Meal");
    // #97: one micros attempt, one macros retry — never more.
    assert.equal(calls, 2);
    assert.ok(systems[0].includes("Each constituent micronutrient MUST sum"));
    assert.ok(systems[1].includes("constituents"));
    assert.ok(!systems[1].includes("Each constituent micronutrient MUST sum"));
    assert.equal(maxTokens[0], undefined);
    assert.equal(maxTokens[1], undefined);
  } finally {
    PROVIDERS.bailian.send = original;
  }
});

test("analyzeFoodEntry_microsParseFailure_retriesOnceWithMacros", async () => {
  const original = PROVIDERS.bailian.send;
  let calls = 0;
  PROVIDERS.bailian.send = async () => {
    calls += 1;
    if (calls === 1) return { text: '{"name":"Meal","calories":200,', toolCalls: [] };
    return {
      text: JSON.stringify({ name: "Meal", calories: 200, proteinG: 14, carbsG: 18, fatG: 8 }),
      toolCalls: [],
    };
  };
  try {
    const result = await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key", model: "claude-sonnet-5" },
      text: "meal",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
    });
    assert.equal(result.name, "Meal");
    assert.equal(calls, 2);
  } finally {
    PROVIDERS.bailian.send = original;
  }
});

test("analyzeFoodEntry_microsSuccess_singleSend", async () => {
  const original = PROVIDERS.bailian.send;
  let calls = 0;
  PROVIDERS.bailian.send = async () => {
    calls += 1;
    return {
      text: JSON.stringify({ name: "Meal", calories: 100, proteinG: 1, carbsG: 1, fatG: 1 }),
      toolCalls: [],
    };
  };
  try {
    const result = await analyzeFoodEntry({
      providerId: "bailian",
      config: { apiKey: "test-key", model: "claude-sonnet-5" },
      text: "meal",
      prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
    });
    assert.equal(result.name, "Meal");
    // Happy path stays byte-identical: no retry request.
    assert.equal(calls, 1);
  } finally {
    PROVIDERS.bailian.send = original;
  }
});

test("analyzeFoodEntry_macrosTierFailure_doesNotRetryInRunAnalyze", async () => {
  const original = PROVIDERS.bailian.send;
  let calls = 0;
  PROVIDERS.bailian.send = async () => {
    calls += 1;
    throw new Error("provider 500");
  };
  try {
    await assert.rejects(
      () =>
        analyzeFoodEntry({
          providerId: "bailian",
          config: { apiKey: "test-key", model: "claude-haiku-4-5" },
          text: "meal",
          prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false, mealConstituentsEnabled: false }),
        }),
      /provider 500/
    );
    // Without constituent micros, failures do not trigger the compact retry.
    assert.equal(calls, 1);
  } finally {
    PROVIDERS.bailian.send = original;
  }
});

test("analyzeFoodEntry_microsAbort_doesNotRetry", async () => {
  const original = PROVIDERS.bailian.send;
  let calls = 0;
  PROVIDERS.bailian.send = async () => {
    calls += 1;
    const err = new Error("The operation was aborted");
    err.name = "AbortError";
    throw err;
  };
  try {
    await assert.rejects(
      () =>
        analyzeFoodEntry({
          providerId: "bailian",
          config: { apiKey: "test-key", model: "claude-sonnet-5" },
          text: "meal",
          prefsOverride: /** @type {any} */ ({ aiFallbackEnabled: false }),
        }),
      (err) => isAbortError(err)
    );
    assert.equal(calls, 1);
  } finally {
    PROVIDERS.bailian.send = original;
  }
});
