// @ts-check
// Resolve against this module so offline and versioned builds load their own artwork.
const luli = new URL("../../icons/luli.png", import.meta.url).href;

/**
 * @param {{ intro?: boolean, idle?: boolean, label?: string, className?: string }} [options]
 * @returns {string}
 */
export function brandMark(options = {}) {
  const { intro = false, idle = true, label = "", className = "" } = options;
  const classes = ["brand-mark", intro ? "brand-mark--intro" : "", idle ? "brand-mark--idle" : "", className]
    .filter(Boolean)
    .join(" ");
  return `<img class="${escapeAttr(classes)}" src="${escapeAttr(luli)}" alt="${escapeAttr(label)}">`;
}

/** @param {string} [className] */
export function brandWordmark(className = "") {
  const classes = ["wordmark", className].filter(Boolean).join(" ");
  return `<span class="${escapeAttr(classes)}">好好吃饭</span>`;
}

/**
 * Escape a value for a quoted attribute.
 * @param {unknown} value
 * @returns {string}
 */
function escapeAttr(value) {
  return String(value ?? "").replace(/[&<>"']/g, (c) =>
    /** @type {Record<string, string>} */ ({
      "&": "&amp;",
      "<": "&lt;",
      ">": "&gt;",
      '"': "&quot;",
      "'": "&#39;",
    })[c]
  );
}
