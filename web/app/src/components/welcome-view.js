// @ts-check
import { prefs } from "../lib/db.js";
import { getActiveLocale } from "../lib/i18n/index.js";

function copy() {
  return getActiveLocale().startsWith("zh")
    ? { title: "舟舟只希望你", wishes: ["好好吃饭", "好好睡觉"], greet: "打个招呼", mascot: "梨子形象的舟舟正在挥手" }
    : { title: "A wish from Zhouzhou", wishes: ["Eat well", "Sleep well"], greet: "Say hello", mascot: "A pear character waving hello" };
}

export function zhouzhouPearSvg() {
  const text = copy();
  return `
  <svg viewBox="0 0 240 240" role="img" aria-label="${text.mascot}">
    <path d="M116 51c-5-7-4-15 1-23l8-10 4 20c7 2 14 0 21-6l10-8-7 17c-5 9-13 14-24 16" fill="none" stroke="#7c583e" stroke-width="7" stroke-linecap="round" stroke-linejoin="round"/>
    <path d="M143 43c15-10 31-7 41 2-11 14-26 18-41 10-6-3-8-8 0-12Z" fill="#73935b" stroke="#557847" stroke-width="2"/>
    <path d="M121 53c-16 1-27 13-31 32-5 22-3 37-16 57-12 18-19 34-13 52 7 23 30 37 64 37s57-14 64-37c6-18-1-34-13-52-13-20-11-35-16-57-4-19-15-31-31-32-3-8-3-14 1-21l-12 2c-5 8-5 14 3 19Z" fill="#d5e69a" stroke="#a9bf73" stroke-width="3" stroke-linejoin="round"/>
    <circle cx="104" cy="119" r="5" fill="#385541"/><circle cx="145" cy="119" r="5" fill="#385541"/>
    <path d="M111 135c4 6 9 9 14 9s10-3 14-9" fill="none" stroke="#80614d" stroke-width="3" stroke-linecap="round"/>
    <ellipse cx="91" cy="133" rx="8" ry="4.5" fill="#e9a995"/><ellipse cx="158" cy="133" rx="8" ry="4.5" fill="#e9a995"/>
    <g class="welcome-view__wave"><path d="M164 134c10-8 16-18 19-30l3-13c1-7 5-10 10-9 5 1 7 5 6 10l-2 14c-3 18-11 31-26 41l-9 5-9-12 8-6Z" fill="#d5e69a" stroke="#a9bf73" stroke-width="2.5"/><path d="M182 91c-4-5-3-11 1-14 5-3 9 0 11 4l3 7c5-3 10-1 12 3 2 4 0 8-5 11l-7 4-9-4-6-11Z" fill="#d5e69a" stroke="#a9bf73" stroke-width="2.2" stroke-linejoin="round"/></g>
    <path d="M77 145c-13-2-23-8-31-18-4-5-10-6-14-2-4 4-3 9 2 13l12 10c9 7 18 10 29 9" fill="#d5e69a" stroke="#a9bf73" stroke-width="2.5" stroke-linecap="round"/>
    <path d="M106 220c-1 5 0 8 4 9 5 1 10 1 13-1 2-2 2-5 1-8m18 0c-1 5 0 7 3 9 4 1 10 1 13-1 2-2 2-5 0-8" fill="#c3d882" stroke="#a9bf73" stroke-width="2"/>
  </svg>`;
}

export class WelcomeView extends HTMLElement {
  connectedCallback() {
    this.render();
  }

  render() {
    const text = copy();
    this.innerHTML = `
      <main class="welcome-view" aria-labelledby="welcome-title">
        <div class="welcome-view__copy">
          <h1 id="welcome-title"><span>${text.title}</span>${text.wishes.map(wish => `<span>${wish}</span>`).join("")}</h1>
          <div class="welcome-view__mascot">${zhouzhouPearSvg()}</div>
          <button class="btn btn--primary welcome-view__cta" type="button">${text.greet}</button>
          <span role="status"></span>
        </div>
      </main>`;

    this.querySelector(".welcome-view__cta")?.addEventListener("click", async () => {
      const button = /** @type {HTMLButtonElement|null} */ (this.querySelector(".welcome-view__cta"));
      if (button) button.disabled = true;
      try {
        await prefs.save({ onboardingComplete: true });
        location.replace("#/coach");
      } catch {
        if (button) button.disabled = false;
        this.querySelector('[role="status"]').textContent = getActiveLocale().startsWith("zh")
          ? "欢迎进度保存失败，请重试。" : "Couldn’t save your progress. Please try again.";
      }
    });
  }
}

customElements.define("welcome-view", WelcomeView);
