// @ts-check
// Keeps a cached PWA from sitting on an old shell, in three steps:
//   1. a worker that installed in an earlier session is activated at the next
//      launch, before the user does anything, so an update never depends on
//      someone noticing a toast (sw.js waits for the same reason);
//   2. a worker that installs mid-session raises the Reload toast, so the
//      switch happens when the user chooses;
//   3. when no worker can take over, Reload retries from the network and
//      preserves the ready shells used by other windows.
import { t } from "./i18n/index.js";
import { APP_VERSION, parseSwVersion } from "./version.js";

let reloadTriggered = false;
const draftKey = "chompass.reloadText.v1";

function saveTextDraft() {
  const editor = /** @type {HTMLTextAreaElement} */ (document.querySelector("textarea#coach-text, #analyze-form textarea#note"));
  if (!editor?.value || /sk-/i.test(editor.value)) return;
  try {
    sessionStorage.setItem(draftKey, JSON.stringify({ route: location.hash, id: editor.id, text: editor.value }));
  } catch { /* session storage is optional */ }
}

/** @param {string} id */
export function takeTextDraft(id) {
  try {
    const draft = JSON.parse(sessionStorage.getItem(draftKey) ?? "null");
    if (draft?.route !== location.hash || draft.id !== id) return "";
    sessionStorage.removeItem(draftKey);
    return String(draft.text);
  } catch { return ""; }
}

function reloadPage() {
  saveTextDraft();
  location.reload();
}

export function showUpgradeNotice() {
  if (document.getElementById("refresh-release")) return;
  const button = document.createElement("button");
  button.id = "refresh-release";
  button.className = "update-toast";
  button.textContent = document.documentElement.lang.startsWith("zh")
    ? "页面需要更新。点击保留输入文字并刷新，图片请重新选择。"
    : "Update required. Reload with draft text and reselect photos.";
  button.onclick = reloadPage;
  document.body.append(button);
}

// Session key for the "already dropped the cached shell for this build" guard.
const REPAIRED_KEY = "chompass.shellRepaired";

/**
 * @param {ServiceWorkerRegistration} registration
 */
export function initUpdatePrompt(registration) {
  const announce = () => {
    const id = document.querySelector('meta[name="app-build"]')?.getAttribute("content");
    if (id) navigator.serviceWorker.controller?.postMessage({ type: "app-build", id });
  };
  navigator.serviceWorker.addEventListener("message", event => {
    if (event.data?.type === "report-build") announce();
    if (event.data?.type === "release-unavailable") showUpgradeNotice();
  });
  window.addEventListener("pageshow", announce);
  announce();
  // Step 1: apply a worker that installed while the app was closed. It runs
  // at startup, so a stale client cannot sit on the old shell forever. An
  // active worker for the scope means this is an update, not a first install.
  if (registration.waiting && registration.active) {
    reloadTriggered = true;
    const before = navigator.serviceWorker.controller;
    registration.waiting.postMessage("SKIP_WAITING");
    // A worker that never takes over (blocked install, silent messaging)
    // still must not pin the app: repair from the network instead.
    window.setTimeout(() => {
      if (navigator.serviceWorker.controller === before) void repairShell(registration);
    }, 4000);
  }

  registration.addEventListener("updatefound", () => {
    const installing = registration.installing;
    if (!installing) return;
    installing.addEventListener("statechange", () => {
      // "installed" + an existing controller means this is an update, not
      // the first-ever install (which has no controller yet).
      if (installing.state === "installed" && navigator.serviceWorker.controller) {
        showUpdateToast(registration, null);
      }
    });
  });

  navigator.serviceWorker.addEventListener("controllerchange", () => {
    if (reloadTriggered) reloadPage();
    else announce();
  });

  const checkDeployed = () => {
    // A page with no controller came from the network and cannot be stale;
    // the controller is checked per run because the first load on a fresh
    // install is claimed only after this module runs.
    if (!navigator.serviceWorker.controller) return;
    void deployedVersion().then((deployed) => {
      if (!deployed || deployed === APP_VERSION) return;
      if (repairedThisSession()) return;
      showUpdateToast(registration, deployed);
      registration.update().catch(() => {});
    });
  };
  checkDeployed();

  // Chromium only checks sw.js for changes on navigation or ~daily; nudge it
  // whenever the tab regains focus so a long-lived open tab still notices.
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState !== "visible") return;
    registration.update().catch(() => {});
    checkDeployed();
  });
}

/**
 * The version the deploy serves, read straight from its service worker so the
 * answer never depends on the cached copy. The query string is a cache miss
 * even under an older worker, and sw.js itself is never stored (see its fetch
 * handler).
 * @returns {Promise<string|null>}
 */
async function deployedVersion() {
  try {
    const res = await fetch(`./sw.js?probe=${Date.now()}`, { cache: "no-store" });
    if (!res.ok) return null;
    return parseSwVersion(await res.text());
  } catch {
    return null;
  }
}

/**
 * Ask the worker which version it caches, so the toast can name the update.
 * Resolves null when the worker cannot answer (the toast then keeps its plain
 * text).
 * @param {ServiceWorker} worker
 * @returns {Promise<string|null>}
 */
function requestVersion(worker) {
  return new Promise((resolve) => {
    /** @param {MessageEvent} event */
    const onMessage = (event) => {
      if (event.source !== worker) return;
      const data = event.data;
      if (!data || data.type !== "version") return;
      finish(typeof data.version === "string" ? data.version : null);
    };
    /** @param {string|null} value */
    const finish = (value) => {
      window.clearTimeout(timer);
      navigator.serviceWorker.removeEventListener("message", onMessage);
      resolve(value);
    };
    const timer = window.setTimeout(() => finish(null), 1500);
    navigator.serviceWorker.addEventListener("message", onMessage);
    worker.postMessage({ type: "get-version" });
  });
}

/**
 * @param {ServiceWorkerRegistration} registration
 * @param {string|null} deployed version to name in the toast, when known
 */
function showUpdateToast(registration, deployed) {
  const existing = document.querySelector(".update-toast");
  if (existing) return;

  const toast = document.createElement("div");
  toast.className = "update-toast";
  toast.setAttribute("role", "status");
  toast.innerHTML = `
    <div class="update-toast__text">
      <span>${t("update.ready")}</span>
      <span class="update-toast__version"></span>
    </div>
    <div class="update-toast__actions">
      <button type="button" class="btn btn--primary update-toast__reload">${t("update.reload")}</button>
      <button type="button" class="update-toast__dismiss" aria-label="${t("install.dismiss")}">✕</button>
    </div>
  `;

  const versionEl = toast.querySelector(".update-toast__version");
  if (versionEl) {
    const worker = registration.waiting || navigator.serviceWorker.controller;
    const shown = deployed
      ? Promise.resolve(deployed)
      : worker
        ? requestVersion(worker)
        : Promise.resolve(null);
    void shown.then((version) => {
      if (version) versionEl.textContent = `v${version}`;
    });
  }

  toast.querySelector(".update-toast__dismiss")?.addEventListener("click", () => {
    document.body.classList.remove("update-toast-open");
    toast.remove();
  });
  toast.querySelector(".update-toast__reload")?.addEventListener("click", () => {
    void applyUpdate(registration);
  });

  document.body.appendChild(toast);
  document.body.classList.add("update-toast-open");
}

/**
 * @param {ServiceWorkerRegistration} registration
 */
async function applyUpdate(registration) {
  document.body.classList.remove("update-toast-open");
  document.querySelector(".update-toast")?.remove();

  const waiting = registration.waiting;
  if (waiting) {
    reloadTriggered = true;
    const before = navigator.serviceWorker.controller;
    waiting.postMessage("SKIP_WAITING");
    window.setTimeout(() => {
      if (navigator.serviceWorker.controller === before) void repairShell(registration);
    }, 4000);
    return;
  }
  await repairShell(registration);
}

/** A repair already ran in this session for the running build. */
function repairedThisSession() {
  try {
    return sessionStorage.getItem(REPAIRED_KEY) === APP_VERSION;
  } catch {
    return false;
  }
}

/**
 * Unregister the stalled worker, then reload onto the served build.
 * This is the last resort when the cached copy is what is stale. The diary,
 * settings and keys live in IndexedDB and are left alone.
 * @param {ServiceWorkerRegistration} registration
 */
async function repairShell(registration) {
  try {
    sessionStorage.setItem(REPAIRED_KEY, APP_VERSION);
  } catch {
    // A blocked sessionStorage only costs the loop guard below.
  }
  try {
    await registration.unregister();
  } catch {
    // A failed unregister still leaves the reload below to fetch what it can.
  }
  reloadPage();
}
