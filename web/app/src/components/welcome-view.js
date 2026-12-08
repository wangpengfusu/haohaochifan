// @ts-check
import { prefs } from "../lib/db.js";
import { getActiveLocale } from "../lib/i18n/index.js";

const CHARACTER_INTERVAL_MS = 150;
const CHARACTER_FADE_MS = 240;
const LINE_PAUSE_MS = 180;

function copy() {
  return getActiveLocale().startsWith("zh")
    ? { title: "Luli只希望你", wishes: ["好好吃饭", "好好睡觉"], greet: "打个招呼" }
    : { title: "A wish from Luli", wishes: ["Eat well", "Sleep well"], greet: "Say hello" };
}

export function luliMascot() {
  return '<img src="./icons/luli.png" alt="Luli" width="240" height="186" loading="eager" decoding="async" fetchpriority="high">';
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
          <h1 id="welcome-title"></h1>
          <div class="welcome-view__mascot">${luliMascot()}</div>
          <button class="btn btn--primary welcome-view__cta" type="button">${text.greet}</button>
          <span role="status"></span>
        </div>
      </main>`;

    const heading = this.querySelector("#welcome-title");
    heading.setAttribute("aria-label", [text.title, ...text.wishes].join("，"));
    const segmenter = typeof Intl.Segmenter === "function"
      ? new Intl.Segmenter(getActiveLocale(), { granularity: "grapheme" })
      : null;
    let nextCharacterStart = 0;
    let lastCharacterEnd = 0;
    // Keep every character in the layout from the first frame.
    for (const textLine of [text.title, ...text.wishes]) {
      const line = document.createElement("span");
      line.className = "welcome-view__line";
      line.setAttribute("aria-hidden", "true");
      const characters = segmenter
        ? Array.from(segmenter.segment(textLine), ({ segment }) => segment)
        : Array.from(textLine);
      for (const character of characters) {
        if (!character.trim()) {
          line.append(character);
          continue;
        }
        const glyph = document.createElement("span");
        glyph.className = "welcome-view__glyph";
        glyph.textContent = character;
        glyph.style.setProperty("--welcome-delay", `${nextCharacterStart}ms`);
        line.append(glyph);
        lastCharacterEnd = nextCharacterStart + CHARACTER_FADE_MS;
        nextCharacterStart += CHARACTER_INTERVAL_MS;
      }
      heading.append(line);
      nextCharacterStart += LINE_PAUSE_MS;
    }

    const button = /** @type {HTMLButtonElement} */ (this.querySelector(".welcome-view__cta"));
    button.style.setProperty("--welcome-delay", `${lastCharacterEnd}ms`);
    button.addEventListener("click", async () => {
      button.disabled = true;
      try {
        const chinese = getActiveLocale().startsWith("zh");
        await prefs.completeWelcome({
          trainingDays: [1, 3, 5],
          sessionMinutes: 20,
          title: chinese ? "入门健身计划" : "Starter fitness plan",
          instructions: chinese
            ? "热身：原地轻松走。\n徒手训练：交替做椅子坐站和靠墙俯卧撑，累了就休息。\n放松：慢走和轻柔拉伸。"
            : "Warm up by walking in place.\nAlternate chair sit-to-stands and wall push-ups, with rests as needed.\nFinish with easy walking and gentle stretching.",
        });
        window.dispatchEvent(new Event("chompass-welcome-greeted"));
        location.replace("#/coach");
      } catch {
        button.disabled = false;
        this.querySelector('[role="status"]').textContent = getActiveLocale().startsWith("zh")
          ? "欢迎进度保存失败，请重试。" : "Couldn’t save your progress. Please try again.";
      }
    });
  }
}

customElements.define("welcome-view", WelcomeView);
