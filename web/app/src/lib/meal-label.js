// @ts-check
import { t } from "./i18n/index.js";

/** Built-in meal ids with i18n keys under `meal.*`. */
export const MEAL_ORDER = ["breakfast", "lunch", "dinner", "late_snack", "snack", "other"];

/** Localized meal label; unknown ids fall back to the raw value. */
export function mealLabel(mealType) {
  if (mealType === "late_snack") return "夜宵";
  if (mealType === "auto") return "按用餐时间归类";
  if (mealType === "snack") return "零食";
  return MEAL_ORDER.includes(mealType) ? t(`meal.${mealType}`) : mealType;
}
