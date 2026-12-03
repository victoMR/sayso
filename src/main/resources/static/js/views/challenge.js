// Tarjeta del reto de confirmación por voz: frase con código, cuenta regresiva e intentos.

import { $ } from '../ui.js';
import { secondsUntil, clock } from '../format.js';

let timer = 0;
let totalSeconds = 90;

/** "confirmo, código 4 7 1 9" -> texto con los dígitos resaltados. */
function renderPhrase(el, phrase) {
  el.textContent = '';
  const m = /^(.*?)([\d\s]+)$/.exec(phrase || '');
  if (!m) { el.textContent = `“${phrase}”`; return; }
  el.append(`“${m[1].trimEnd()} `);
  const digits = document.createElement('span');
  digits.className = 'digits';
  digits.textContent = m[2].trim().replace(/\s+/g, ' ');
  el.append(digits, '”');
}

function renderAttempts(left, max = 3) {
  const el = $('chAttempts');
  el.textContent = '';
  for (let i = 0; i < max; i++) {
    const dot = document.createElement('i');
    if (i >= left) { dot.className = 'used'; }
    el.appendChild(dot);
  }
  el.append(` ${left} ${left === 1 ? 'intento' : 'intentos'}`);
  el.setAttribute('aria-label', `Intentos restantes: ${left}`);
}

/**
 * Muestra u oculta el reto.
 * @param {object|null} pending PendingDto del backend
 * @param {{typed:boolean, onExpire:()=>void}} opts
 */
export function showChallenge(pending, { typed, onExpire }) {
  const card = $('challenge');
  clearInterval(timer);
  if (!pending) { card.hidden = true; return; }

  const isNew = card.hidden || card.dataset.op !== pending.operationId;
  card.dataset.op = pending.operationId;
  $('chAmount').textContent = pending.amountDisplay;
  $('chRecipient').textContent = pending.recipient;
  renderPhrase($('chPhrase'), pending.challengePhrase);
  renderAttempts(pending.attemptsLeft);
  $('chTyped').hidden = !typed;
  if (isNew) {
    $('chTyped').value = '';
    totalSeconds = Math.max(1, secondsUntil(pending.expiresAt));
  }
  card.hidden = false;

  const tick = () => {
    const left = secondsUntil(pending.expiresAt);
    $('chTimer').textContent = clock(left);
    $('chTimer').classList.toggle('low', left <= 15);
    $('chBar').style.transform = `scaleX(${left / totalSeconds})`;
    if (left <= 0) { clearInterval(timer); onExpire(); }
  };
  tick();
  timer = setInterval(tick, 1000);
}

export function typedPhrase() { return $('chTyped').value.trim(); }
