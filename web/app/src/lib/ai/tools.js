// @ts-check
// Tool schema register for the coach's tool-calling loop.

/** @type {import('./providers.js').AiTool[]} */
export const AI_TOOLS = [
  {
    name: "get_diary_context",
    description: "Read logged food entries, running totals, and calorie/macro targets for a date. Read-only.",
    inputSchema: {
      type: "object",
      properties: { date: { type: "string", description: "ISO date YYYY-MM-DD, defaults to today" } },
    },
  },
  {
    name: "get_data_summary",
    description: "High-level summary: profile targets, recent weight, body-fat count, diary day count. Read-only.",
    inputSchema: { type: "object", properties: {} },
  },
  {
    name: "get_weight_history",
    description: "List recent weight entries (newest first). Read-only.",
    inputSchema: {
      type: "object",
      properties: { limit: { type: "number", description: "Max entries, default 30" } },
    },
  },
  {
    name: "get_body_fat_history",
    description: "List recent body-fat entries (newest first). Read-only.",
    inputSchema: {
      type: "object",
      properties: { limit: { type: "number", description: "Max entries, default 30" } },
    },
  },
  {
    name: "get_calorie_totals",
    description:
      "Daily calorie totals for a date range. Returns totals[], days_with_data, and average_kcal_logged_days (mean of complete days with food; ignores today and empty days). Read-only.",
    inputSchema: {
      type: "object",
      properties: {
        startDate: { type: "string", description: "ISO YYYY-MM-DD" },
        endDate: { type: "string", description: "ISO YYYY-MM-DD" },
      },
    },
  },
  {
    name: "get_food_entries",
    description: "Food entries for a specific date. Read-only.",
    inputSchema: {
      type: "object",
      properties: { date: { type: "string", description: "ISO YYYY-MM-DD" } },
    },
  },
  {
    name: "propose_log_food",
    description: "Propose logging a food entry. Does NOT save. Opens a review card the user must confirm.",
    inputSchema: {
      type: "object",
      required: ["name", "mealType", "date", "calories"],
      properties: {
        name: { type: "string" },
        mealType: { type: "string", enum: ["breakfast", "lunch", "dinner", "snack"] },
        date: { type: "string", description: "ISO date YYYY-MM-DD" },
        time: { type: "string", description: "HH:mm, defaults to now" },
        quantityG: { type: "number" },
        calories: { type: "number" },
        proteinG: { type: "number" },
        carbsG: { type: "number" },
        fatG: { type: "number" },
        fiberG: { type: "number" },
        sugarG: { type: "number" },
        addedSugarG: { type: "number" },
        sodiumMg: { type: "number" },
        saturatedFatG: { type: "number" },
        potassiumMg: { type: "number" },
        calciumMg: { type: "number" },
        ironMg: { type: "number" },
        vitaminCMg: { type: "number" },
        vitaminDMcg: { type: "number" },
        note: { type: "string" },
      },
    },
  },
  {
  "name": "propose_fitness_plan",
  "description": "Submit the complete diet and fitness plan, including numeric nutrition targets when agreed, for review and confirmation.",
  "inputSchema": {
    "type": "object",
    "required": [
      "title",
      "instructions",
      "trainingDays",
      "sessionMinutes"
    ],
    "properties": {
      "paused": {"type":"boolean","description":"Pause or resume exercise while keeping nutrition and content."},
      "nutrition": {"type": "object", "required": ["calories", "proteinG", "carbsG", "fatG", "guidance"], "properties": {"calories": {"type": "integer", "minimum": 1, "maximum": 10000}, "proteinG": {"type": "integer", "minimum": 0, "maximum": 1000}, "carbsG": {"type": "integer", "minimum": 0, "maximum": 2000}, "fatG": {"type": "integer", "minimum": 0, "maximum": 1000}, "guidance": {"type": "string", "maxLength": 5000, "description": "具体餐次、份量、替换选择和执行建议。"}}},
      "title": {
        "type": "string",
        "maxLength": 100
      },
      "instructions": {
        "type": "string",
        "maxLength": 5000,
        "description": "Full actionable program: warm-up, exercises with doses and rest, cooldown, alternatives, progression."
      },
      "trainingDays": {
        "type": "array",
        "minItems": 1,
        "maxItems": 7,
        "items": {
          "type": "integer",
          "minimum": 1,
          "maximum": 7
        }
      },
      "sessionMinutes": {
        "type": "integer",
        "minimum": 10,
        "maximum": 180
      }
    }
  }
},
  {
  "name": "propose_profile_details",
  "description": "Extract explicitly stated personal measurements for review. Omit unknowns.",
  "inputSchema": {
    "type": "object",
    "properties": {
      "heightCm": {
        "type": "number",
        "minimum": 50,
        "maximum": 260
      },
      "weightKg": {
        "type": "number",
        "minimum": 20,
        "maximum": 500
      },
      "fatPercent": {
        "type": "number",
        "minimum": 3,
        "maximum": 65
      }
    }
  }
},
  {
    name: "propose_log_weight",
    description: "Propose logging a body weight measurement. Does not save. The user must confirm.",
    inputSchema: { type: "object", required: ["weightKg"], properties: { weightKg: { type: "number" } } },
  },
  {
    name: "propose_log_water",
    description: "Propose logging a water intake amount. Does not save. The user must confirm.",
    inputSchema: {
      type: "object",
      required: ["amountMl"],
      properties: { amountMl: { type: "number" }, date: { type: "string" } },
    },
  },
];

export const READ_ONLY_TOOLS = new Set([
  "get_diary_context",
  "get_data_summary",
  "get_weight_history",
  "get_body_fat_history",
  "get_calorie_totals",
  "get_food_entries",
]);
export const WRITE_TOOLS = new Set(["propose_fitness_plan", "propose_profile_details", "propose_log_food", "propose_log_weight", "propose_log_water"]);
