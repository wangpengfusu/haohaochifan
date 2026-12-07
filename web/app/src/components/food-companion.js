// @ts-check
import { companionSnapshot } from '../lib/ai/food-companion.js';
export class FoodCompanion extends HTMLElement {
  connectedCallback(){this.refresh=()=>this.render();window.addEventListener('food-companion-changed',this.refresh);this.render();}
  disconnectedCallback(){window.removeEventListener('food-companion-changed',this.refresh);}
  render(){
    const data=companionSnapshot();
    this.innerHTML='<div class="food-companion__avatar"><img src="./icons/zhouzhou.svg" alt="舟舟" width="68" height="59"><div class="food-companion__hood" hidden></div></div><div class="food-companion__origin" aria-live="polite"></div>';
    if(!data)return;
    const hood=/** @type {HTMLElement} */(this.querySelector('.food-companion__hood'));
    hood.hidden=false;hood.dataset.shape=data.shape;hood.style.setProperty('--hood',data.color);hood.title=data.food+'头套';
    const content=this.querySelector('.food-companion__origin');
    for(const sentence of data.origin){const p=document.createElement('p');p.textContent=sentence;content.append(p);}
  }
}
customElements.define('food-companion',FoodCompanion);
