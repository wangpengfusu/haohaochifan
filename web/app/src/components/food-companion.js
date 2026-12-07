// @ts-check
import { companionLoading, companionSnapshot } from '../lib/ai/food-companion.js';
import { getActiveLocale } from '../lib/i18n/index.js';

export class FoodCompanion extends HTMLElement {
  connectedCallback() {
    this.innerHTML = `<div class="food-companion__avatar"><img src="./icons/luli.png" alt="Luli" width="88" height="68"><div class="food-companion__hood" hidden></div></div><div class="food-companion__origin" aria-live="polite"></div>`;
    this.refresh = () => this.render();
    window.addEventListener('food-companion-changed', this.refresh);
    this.render();
  }

  disconnectedCallback() {
    window.removeEventListener('food-companion-changed', this.refresh);
  }

  render() {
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
  }
}
customElements.define('food-companion', FoodCompanion);
