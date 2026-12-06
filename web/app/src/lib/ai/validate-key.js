// @ts-check
/** Bailian authentication probe; lists models without a billable generation request. */
import { t } from "../i18n/index.js";

import { BAILIAN_BASE_URL } from "./providers.js";

/**
 * @typedef {{ ok: true } | { ok: false, message: string }} ValidateKeyResult
 */

/**
 * @param {string} apiKey
 * @returns {Promise<ValidateKeyResult>}
 */
export async function validateBailianApiKey(apiKey) {
  const key = String(apiKey || "").trim();
  if (!key) return { ok: false, message: t("errors.paste_key_first") };

  let res;
  try {
    res = await fetch(`${BAILIAN_BASE_URL}/models`, {
      method: "GET",
      headers: { authorization: `Bearer ${key}` },
      redirect: "error",
      signal: AbortSignal.timeout(15000),
    });
  } catch {
    return { ok: false, message: t("errors.network_check") };
  }

  if (res.ok) return { ok: true };

  if (res.status === 400 || res.status === 401 || res.status === 403) {
    return { ok: false, message: t("errors.key_rejected") };
  }

  const detail = await res.text().catch(() => "");
  return {
    ok: false,
    message: detail?.trim()
      ? t("errors.key_unverified", { status: res.status })
      : t("errors.key_unverified_retry", { status: res.status }),
  };
}
