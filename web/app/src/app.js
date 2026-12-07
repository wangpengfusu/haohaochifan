// @ts-check
import "./components/diary-view.js";
import "./components/entry-form.js";
import "./components/settings-view.js";
import "./components/coach-view.js";
import "./components/barcode-scanner.js";
import "./components/progress-view.js";
import "./components/analyze-view.js";
import "./components/onboarding-view.js";
import "./components/welcome-view.js";
import "./components/fitness-plan-view.js";
import "./components/measurements-view.js";
import "./components/add-meal-view.js";
import { removeFillGapsBanner } from "./components/fill-gaps-view.js";
import { maybeSeedFromUrl } from "./lib/dev-seed.js";
import { prefs, profile } from "./lib/db.js";
import { initInstallPrompt, maybeShowInstallBanner } from "./lib/install-prompt.js";
import { initUpdatePrompt } from "./lib/update-prompt.js";
import { activateFromPrefs, getActiveLocale, t } from "./lib/i18n/index.js";
import { maybeAutoSyncWebDav } from "./lib/sync.js";
import { refreshGoalJournal } from "./lib/goal-journal-store.js";

const view = document.getElementById("view");
const nav = document.getElementById("bottom-nav");
const navLinks = () => document.querySelectorAll(".bottom-nav a");

function applyNavLabels() {
  const labels = {
    home: getActiveLocale() === "en" ? "Daily intake" : t("nav.home"),
    coach: getActiveLocale().startsWith("zh") ? "Luli" : t("nav.coach"),
    fitness: getActiveLocale().startsWith("zh") ? "我的健身计划" : "Fitness plan",
  };
  navLinks().forEach((a) => {
    const href = a.getAttribute("href") || "";
    const tab = href.replace("#/", "");
    const label = labels[tab];
    if (!label) return;
    // Keep the M3 pill wrapper (and its icon) when relabeling the anchor.
    const pill = a.querySelector(".nav-pill");
    const icon = a.querySelector("svg");
    a.textContent = "";
    if (pill) {
      if (icon) pill.appendChild(icon);
      a.appendChild(pill);
    } else if (icon) {
      a.appendChild(icon);
    }
    a.appendChild(document.createTextNode(` ${label}`));
  });
  if (nav) nav.setAttribute("aria-label", t("a11y.primary_nav"));
}

const ROUTES = {
  home: () => "<diary-view></diary-view>",
  diary: () => "<diary-view></diary-view>",
  entry: () => "<entry-form></entry-form>",
  analyze: () => "<analyze-view></analyze-view>",
  coach: () => "<coach-view></coach-view>",
  fitness: () => "<fitness-plan-view></fitness-plan-view>",
  scan: () => "<barcode-scanner></barcode-scanner>",
  progress: () => "<progress-view></progress-view>",
  settings: () => "<settings-view></settings-view>",
  onboarding: () => "<welcome-view></welcome-view>",
  plan: () => { sessionStorage.setItem("zhouzhou-conversation-request", "plan"); location.replace("#/coach"); return ""; },
  measurements: () => "<measurements-view></measurements-view>",
  "add-meal": () => "<add-meal-view></add-meal-view>",
};

const HIDE_NAV = new Set(["entry", "analyze", "scan", "onboarding", "plan", "measurements", "add-meal"]);

function currentRoute() {
  const hash = location.hash.replace(/^#\//, "");
  const [segment] = hash.split(/[/?]/);
  if (segment === "entry" || hash.startsWith("entry/")) return "entry";
  if (segment === "add-meal") return "add-meal";
  return Object.hasOwn(ROUTES, segment) ? segment : "coach";
}

async function applyThemeAndLocale() {
  const p = await prefs.load();
  await activateFromPrefs(p);
  applyNavLabels();
  const root = document.documentElement;
  if (p.theme === "system") root.removeAttribute("data-theme");
  else root.setAttribute("data-theme", p.theme);
  // Android default accent is plum; "system" follows the palette, and the CSS default is plum.
  if (p.accent && p.accent !== "plum" && p.accent !== "system") root.setAttribute("data-accent", p.accent);
  else root.removeAttribute("data-accent");
  // Browser/PWA chrome follows the ground, not the accent: a plum status bar on
  // a cream page (or a stale teal one) is the mismatch users see first.
  const meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.setAttribute("content", getComputedStyle(root).getPropertyValue("--bg").trim() || "#170e16");
}

// A welcome greeting belongs to this page launch; persisted onboarding remains
// available for the existing profile and direct-entry flows.
let greetedThisLaunch = false;
const ordinaryStart = ["coach", "home", "diary", "fitness", "onboarding"].includes(currentRoute()) && !location.hash.includes("?");
window.addEventListener("chompass-welcome-greeted", () => { greetedThisLaunch = true; });

async function ensureOnboarding() {
  const p = await prefs.load();
  const route = currentRoute();
  if (route === "onboarding") return true;
  if ((!greetedThisLaunch && ordinaryStart) || !p.onboardingComplete) {
    if (!ordinaryStart && await profile.load()) {
      await prefs.save({ onboardingComplete: true });
      return true;
    }
    location.replace("#/onboarding");
    return false;
  }
  return true;
}

async function render() {
  await applyThemeAndLocale();
  const ok = await ensureOnboarding();
  if (!ok) return;

  const route = currentRoute();
  document.body.classList.toggle("hide-nav", HIDE_NAV.has(route));
  // The fill-gaps banner belongs to Home: left mounted, its fixed strip
  // covers the Save button of subpages (Codeberg #181).
  if (route !== "home" && route !== "diary") removeFillGapsBanner();
  view.innerHTML = ROUTES[route]();
  navLinks().forEach((a) => {
    const href = a.getAttribute("href") || "";
    const tab = href.replace("#/", "");
    const isCurrent =
      (tab === "home" && (route === "home" || route === "diary")) ||
      href === `#/${route}`;
    if (isCurrent) a.setAttribute("aria-current", "page");
    else a.removeAttribute("aria-current");
  });
  if (nav) nav.hidden = HIDE_NAV.has(route);
  if (route === "onboarding" || route === "plan" || route === "coach" || route === "fitness" || route === "home") {
    document.querySelector(".install-banner")?.remove();
  } else {
    maybeShowInstallBanner();
  }
}

window.addEventListener("hashchange", () => {
  render();
});
window.addEventListener("chompass-prefs-changed", () => {
  applyThemeAndLocale().then(() => {
    // Re-render so localized templates pick up the new locale.
    render();
  });
});

maybeSeedFromUrl()
  .then(render)
  // App-start journal trigger (#60): gap-fill days missed while the app was
  // closed; no-op while the day plan is off.
  .then(() => refreshGoalJournal().catch(() => null))
  .then(() => maybeAutoSyncWebDav().catch(() => null));

if ("serviceWorker" in navigator) {
  window.addEventListener("load", () => {
    navigator.serviceWorker
      .register("./sw.js")
      .then((registration) => initUpdatePrompt(registration))
      .catch((err) => {
        console.error("Service worker registration failed", err);
      });
  });
}

initInstallPrompt();
