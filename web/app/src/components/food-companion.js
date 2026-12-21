// @ts-check
import { companionLoading, companionSnapshot } from '../lib/ai/food-companion.js';
import { getActiveLocale } from '../lib/i18n/index.js';

export class FoodCompanion extends HTMLElement {
  connectedCallback() {
    const chinese = getActiveLocale().startsWith('zh');
    this.innerHTML = `
      <button type="button" class="food-companion__replay"
          aria-label="${chinese ? '重播 Luli 的话' : 'Show Luli’s message again'}">
        <span class="food-companion__avatar">
          <img src="./icons/luli.png" alt="">
          <span class="food-companion__hood" hidden></span>
        </span>
      </button>
      <div class="food-companion__wrap">
        <div class="food-companion__frame">
          <div class="food-companion__origin" aria-live="polite"></div>
        </div>
      </div>`;
    this.querySelector('button').onclick = () => this.speak();
    this.refresh = () => this.render();
    window.addEventListener('food-companion-changed', this.refresh);
    this.render(true);
  }

  disconnectedCallback() {
    window.clearTimeout(this.hideTimer);
    window.removeEventListener('food-companion-changed', this.refresh);
  }

  speak() {
    window.clearTimeout(this.hideTimer);
    this.setAttribute('speaking', '');
    this.hideTimer = window.setTimeout(() => this.removeAttribute('speaking'), 3000);
  }

  render(initial = false) {
    const data = companionSnapshot();
    const hood = /** @type {HTMLElement} */ (this.querySelector('.food-companion__hood'));
    const content = this.querySelector('.food-companion__origin');
    hood.hidden = !data;
    if (data) {
      hood.dataset.shape = data.shape;
      hood.style.setProperty('--hood', data.color);
      hood.title = data.food;
    }
    const chinese = getActiveLocale().startsWith('zh');
    const speech = data ? data.origin : companionLoading()
      ? [chinese ? '让我看看这是什么好吃的…' : 'Let me take a closer look…']
      : [chinese ? '今天吃了什么呀？给我看看吧！' : 'What did you eat today? Show me!'];
    content.replaceChildren(...speech.map(sentence => {
      const p = document.createElement('p');
      p.textContent = sentence;
      return p;
    }));
    if (initial || data || companionLoading()) {
      this.speak();
    } else {
      // Clearing an old photo or receiving a non-food result is silent.
      window.clearTimeout(this.hideTimer);
      this.removeAttribute('speaking');
    }
  }
}
customElements.define('food-companion', FoodCompanion);
