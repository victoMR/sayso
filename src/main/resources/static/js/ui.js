import { setNumber } from './skeleton.js';
// Utilidades de interfaz compartidas por todas las vistas.

export const $ = (id) => document.getElementById(id);

const logEl = () => $('log');

/** Agrega un mensaje a la conversación. who: bot | me | err | ok */
export function addMsg(text, who = 'bot', note = '') {
  if (!text) { return; }
  const li = document.createElement('li');
  li.className = `msg ${who}`;
  li.textContent = text;
  if (note) {
    const small = document.createElement('small');
    small.className = 'msg-note';
    small.textContent = note;
    li.appendChild(small);
  }
  logEl().appendChild(li);
  logEl().scrollTop = logEl().scrollHeight;
}

let toastTimer = 0;
export function toast(text, ms = 3800) {
  const el = $('toast');
  el.textContent = text;
  el.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { el.hidden = true; }, ms);
}

/** Estado visual del sello de voz: idle | listening | confirm | busy */
export function setSeal(seal, state, label) {
  seal.dataset.state = state;
  if (label !== undefined) { $('micLabel').textContent = label; }
}

export function setBalance(display, note) {
  if (!display) { return; }
  const el = $('balance');
  const loading = el.classList.contains('sk-num'); // la primera vez llega sin brinco
  if (!loading && el.textContent !== display && el.textContent !== '—') {
    el.classList.remove('bump');
    void el.offsetWidth; // reinicia la animación
    el.classList.add('bump');
  }
  setNumber(el, display);
  if (note !== undefined) { $('balanceNote').textContent = note; }
}
