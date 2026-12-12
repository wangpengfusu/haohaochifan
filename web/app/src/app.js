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
import { initUpdatePrompt, showUpgradeNotice } from "./lib/update-prompt.js";
import { activateFromPrefs, getActiveLocale, t } from "./lib/i18n/index.js";
import { maybeAutoSyncWebDav } from "./lib/sync.js";
import { refreshGoalJournal } from "./lib/goal-journal-store.js";

const view = document.getElementById("view");
const nav = document.getElementById("bottom-nav");
const navLinks = () => document.querySelectorAll(".bottom-nav a");
const navIndicator = nav?.querySelector(".bottom-nav__indicator");
const reduceNavMotion = matchMedia("(prefers-reduced-motion: reduce)");
/** @type {Animation | undefined} */
let indicatorMotion;

function syncNavIndicator(animate = false) {
  if (!(navIndicator instanceof HTMLElement) || !nav) return;
  const selected = nav.querySelector('[aria-current="page"]');
  if (nav.hidden || !selected) {
    indicatorMotion?.cancel();
    navIndicator.hidden = true;
    return;
  }

  const navBounds = nav.getBoundingClientRect();
  const localBounds = (/** @type {Element} */ element) => {
    const { left, top, width, height } = element.getBoundingClientRect();
    return { left: left - navBounds.left - nav.clientLeft, top: top - navBounds.top - nav.clientTop, width, height };
  };
  const pixels = ({ left, top, width, height }) => ({
    left: left + "px", top: top + "px", width: width + "px", height: height + "px",
  });
  const target = localBounds(selected);
  const targetStyle = pixels(target);
  const sameTarget = !navIndicator.hidden &&
    Object.entries(targetStyle).every(([property, value]) => navIndicator.style[property] === value);
  if (sameTarget && !reduceNavMotion.matches) return;

  // Sample the visible geometry so interrupting a slide starts from that frame.
  const start = navIndicator.hidden ? target : localBounds(navIndicator);
  indicatorMotion?.cancel();
  Object.assign(navIndicator.style, targetStyle);
  navIndicator.hidden = false;

  const distance = target.left + target.width / 2 - start.left - start.width / 2;
  if (!animate || reduceNavMotion.matches || Math.abs(distance) < 1) return;

  const blend = (from, to) => from + (to - from) * .54;
  const stretch = Math.min(Math.abs(distance) * .38, target.width * .26);
  const overshoot = Math.sign(distance) * Math.min(Math.abs(distance) * .08, 4);
  indicatorMotion = navIndicator.animate([
    { ...pixels(start), easing: "cubic-bezier(.28,.1,.5,.85)" },
    {
      ...pixels({
        left: blend(start.left, target.left) - (distance < 0 ? stretch : 0),
        top: blend(start.top, target.top),
        width: blend(start.width, target.width) + stretch,
        height: blend(start.height, target.height),
      }),
      offset: 145 / 425,
      easing: "cubic-bezier(.3,.4,.45,1)",
    },
    {
      ...pixels({ ...target, left: target.left + overshoot + 1.5, width: target.width - 3 }),
      offset: 280 / 425,
      easing: "cubic-bezier(0,0,.2,1)",
    },
    {
      ...pixels({ ...target, left: target.left - overshoot * .35 }),
      offset: 350 / 425,
      easing: "cubic-bezier(0,0,.2,1)",
    },
    targetStyle,
  ], 425);
}

const navResizeObserver = new ResizeObserver(() => syncNavIndicator());
navLinks().forEach((link) => navResizeObserver.observe(link));
reduceNavMotion.addEventListener("change", () => syncNavIndicator());

function applyNavLabels() {
  const labels = {
    home: getActiveLocale().startsWith("zh") ? "今日摄入" : getActiveLocale() === "en" ? "Daily intake" : t("nav.home"),
    coach: "Luli",
    fitness: getActiveLocale().startsWith("zh") ? "健身计划" : "Fitness plan",
  };
  navLinks().forEach((a) => {
    const href = a.getAttribute("href") || "";
    const tab = href.replace("#/", "");
    const label = labels[tab];
    if (!label) return;
    a.querySelector("span").textContent = label;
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
  return p;
}

// A welcome greeting belongs to this page launch; persisted onboarding remains
// available for the existing profile and direct-entry flows.
let greetedThisLaunch = false;
const ordinaryStart = ["coach", "home", "diary", "fitness", "onboarding"].includes(currentRoute()) && !location.hash.includes("?");
window.addEventListener("chompass-welcome-greeted", () => { greetedThisLaunch = true; });

async function ensureOnboarding(p) {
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
  const p = await applyThemeAndLocale();
  const ok = await ensureOnboarding(p);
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
  syncNavIndicator(true);
  if (route === "onboarding" || route === "plan" || route === "coach" || route === "fitness" || route === "home") {
    document.querySelector(".install-banner")?.remove();
  } else {
    maybeShowInstallBanner();
  }
}

window.addEventListener("chompass-upgrade", showUpgradeNotice);
window.addEventListener("hashchange", () => {
  render();
});
window.addEventListener("chompass-prefs-changed", () => {
  // Re-render so localized templates pick up the new locale. render() already
  // loads and applies the latest preference snapshot, avoiding a duplicate
  // IndexedDB read on every preference change.
  render();
});

maybeSeedFromUrl()
  .then(render)
  // App-start journal trigger (#60): gap-fill days missed while the app was
  // closed; no-op while the day plan is off.
  .then(() => refreshGoalJournal().catch(() => null))
  .then(() => maybeAutoSyncWebDav().catch(() => null))
  .catch(error => {
    if (error.name !== "UpgradeBlockedError" && error.name !== "VersionError") throw error;
    const reload = document.createElement("button");
    reload.textContent = "关闭其他好好吃饭页面后，点此刷新并完成数据升级";
    reload.onclick = () => location.reload();
    document.querySelector("#view").replaceChildren(reload);
  });

if ("serviceWorker" in navigator) {
  window.addEventListener("load", () => {
    navigator.serviceWorker
      .register("./sw.js", { updateViaCache: "none" })
      .then((registration) => initUpdatePrompt(registration))
      .catch((err) => {
        console.error("Service worker registration failed", err);
      });
  });
}

initInstallPrompt();
