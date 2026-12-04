// Página de presentación: la consola de la portada (decirlo o escribirlo y ver el ticket) y las escenas
// que se mueven con el scroll. Nada de aquí habla con la API de cobros: el ticket es una muestra local.

import { canListen, listenOnce } from './speech.js';

document.documentElement.classList.add('js');

const $ = (id) => document.getElementById(id);
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const clamp = (v, lo = 0, hi = 1) => Math.min(hi, Math.max(lo, v));
const still = window.matchMedia('(prefers-reduced-motion: reduce)');

// ------------------------------------------------------------------ barras de voz
for (const eq of document.querySelectorAll('.eq')) {
  const bars = window.innerWidth < 700 ? 26 : 54;
  for (let i = 0; i < bars; i++) {
    const bar = document.createElement('i');
    const wave = Math.abs(Math.sin(i * 0.47) * Math.cos(i * 0.13 + 1));
    bar.style.setProperty('--h', (0.14 + wave * 0.86).toFixed(2));
    bar.style.setProperty('--t', `${(1.1 + Math.random() * 1.5).toFixed(2)}s`);
    bar.style.setProperty('--d', `${(-Math.random() * 2).toFixed(2)}s`);
    eq.append(bar);
  }
}

// ------------------------------------------------------------------ de la frase al ticket
const money = new Intl.NumberFormat('es-MX', { style: 'currency', currency: 'MXN' });
const WORDS = { dos: 2, tres: 3, cuatro: 4, cinco: 5, seis: 6, siete: 7, ocho: 8, nueve: 9, diez: 10 };
const cap = (s) => s.charAt(0).toUpperCase() + s.slice(1);
const tidy = (s) => s.replace(/^(?:de\s+)?pesos?\s*/i, '').replace(/[.?!¿¡]+$/, '').trim().slice(0, 44);

function firstAmount(text) {
  const m = text.match(/(\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?/);
  return m ? Number(m[1].replace(/,/g, '') + (m[2] ? `.${m[2]}` : '')) : null;
}

/** Una lectura sencilla de la frase, solo para la muestra. En la app la entienden la IA y las reglas. */
function read(raw) {
  const text = raw.trim().replace(/\s+/g, ' ');
  const amount = firstAmount(text);
  if (amount === null || amount <= 0) {
    return { kind: 'duda', title: 'Falta el monto', state: 'Sin cobro', amount: '¿Cuánto?', detail: 'Prueba con «cobra 150 pesos por tacos».' };
  }
  if (amount > 999999) {
    return { kind: 'duda', title: 'Muy grande', state: 'Sin cobro', amount: 'Es mucho', detail: 'Para la muestra, prueba con un monto menor a un millón.' };
  }
  const to = (text.match(/\sal?\s+(?!\d)(.+)$/i) || [])[1];

  const parts = text.match(/\bentre\s+(\d+|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez)\b/i);
  if (parts) {
    const n = Number(parts[1]) || WORDS[parts[1].toLowerCase()];
    if (n >= 2 && n <= 50) {
      const tip = Number((text.match(/(\d+)\s*(?:por ciento|%)/i) || [])[1] || 0);
      const each = amount * (1 + tip / 100) / n;
      return { kind: 'cobro', title: 'Cuenta dividida', state: `${n} partes`, amount: money.format(each),
        detail: `Por persona, de una cuenta de ${money.format(amount)}${tip ? ` más ${tip}% de propina` : ''}` };
    }
  }
  if (/transfi|env[ií]a|deposit|p[aá]sale/i.test(text) || /m[aá]nda(le)?\s+\d/i.test(text)) {
    return { kind: 'envio', title: 'Envío', state: 'Falta tu voz', amount: money.format(amount),
      detail: to ? `A ${tidy(to)}. Se confirma diciendo:` : 'Se confirma diciendo:' };
  }
  if (/ap[uú]nta|f[ií]a(le|me)?\b|an[oó]ta/i.test(text)) {
    return { kind: 'fiado', title: 'Fiado', state: 'En la libreta', amount: money.format(amount),
      detail: to ? `Se le apunta a ${tidy(to)}. Lo cobras cuando quieras.` : 'Queda apuntado. Lo cobras cuando quieras.' };
  }
  if (/junta|cooperacha|coopera|vaquita/i.test(text)) {
    const what = (text.match(/\bpara\s+(.+)$/i) || [])[1];
    return { kind: 'cobro', title: 'Cooperacha', state: 'Meta', amount: money.format(amount),
      detail: what ? `${cap(tidy(what))}. Un link para que todos pongan.` : 'Un link para que todos pongan.' };
  }
  const concept = (text.match(/\bpor\s+(?!ciento)(.+)$/i) || text.match(/\bde\s+(?!\d)(.+)$/i) || [])[1];
  return { kind: 'cobro', title: 'Cobro', state: 'Esperando pago', amount: money.format(amount),
    detail: concept && tidy(concept) ? cap(tidy(concept)) : 'Sin concepto' };
}

/** Un dibujo con cara de código QR, distinto para cada frase. No es un código real. */
function codePath(seed) {
  let h = 2166136261;
  for (const ch of seed) { h = Math.imul(h ^ ch.codePointAt(0), 16777619); }
  const rnd = () => {
    h = Math.imul(h ^ (h >>> 15), 2246822507); h = Math.imul(h ^ (h >>> 13), 3266489909); h ^= h >>> 16;
    return (h >>> 0) / 4294967296;
  };
  const eye = (x, y) => {
    for (const [cx, cy] of [[0, 0], [18, 0], [0, 18]]) {
      const lx = x - cx; const ly = y - cy;
      if (lx >= -1 && lx <= 7 && ly >= -1 && ly <= 7) {
        if (lx < 0 || ly < 0 || lx > 6 || ly > 6) { return false; }
        return lx === 0 || lx === 6 || ly === 0 || ly === 6 || (lx >= 2 && lx <= 4 && ly >= 2 && ly <= 4);
      }
    }
    return null;
  };
  let d = '';
  for (let y = 0; y < 25; y++) {
    for (let x = 0; x < 25; x++) {
      const fixed = eye(x, y);
      if (fixed === null ? rnd() < 0.48 : fixed) { d += `M${x} ${y}h1v1h-1z`; }
    }
  }
  return d;
}

const ticket = $('ticket');
function show(phrase) {
  const t = read(phrase);
  ticket.dataset.kind = t.kind;
  $('tkKind').textContent = t.title;
  $('tkState').textContent = t.state;
  $('tkAmount').textContent = t.amount;
  $('tkDetail').textContent = t.detail;
  $('tkPhrase').hidden = t.kind !== 'envio';
  if (t.kind === 'cobro') { $('tkCodePath').setAttribute('d', codePath(phrase.toLowerCase())); }
  for (const chip of $('sayChips').children) { chip.setAttribute('aria-pressed', String(chip.textContent === phrase)); }
  ticket.classList.remove('is-printing');
  void ticket.offsetWidth; // reinicia la animación de «recién impreso»
  ticket.classList.add('is-printing');
}

// ------------------------------------------------------------------ la consola
const hero = $('inicio');
const input = $('sayInput');
const demos = [...$('sayChips').children].map((b) => b.textContent);
let auto = !still.matches;   // mientras nadie toque, las frases de ejemplo se dictan solas
let heroInView = true;
let loudTimer = 0;

function loud(ms) {
  hero.classList.add('is-loud');
  clearTimeout(loudTimer);
  loudTimer = setTimeout(() => hero.classList.remove('is-loud'), ms);
}

function stopAuto() {
  if (!auto) { return; }
  auto = false;
  input.value = '';
  hero.classList.remove('is-loud');
}

async function dictate() {
  await wait(1900);
  for (let i = 0; auto; i++) {
    while (auto && (!heroInView || document.hidden)) { await wait(500); }
    const phrase = demos[i % demos.length];
    hero.classList.add('is-loud');
    for (let n = 1; n <= phrase.length && auto; n++) {
      input.value = phrase.slice(0, n);
      await wait(34 + Math.random() * 46);
    }
    if (!auto) { break; }
    hero.classList.remove('is-loud');
    show(phrase);
    await wait(3600);
    if (auto) { input.value = ''; }
  }
}

$('sayForm').addEventListener('submit', (e) => {
  e.preventDefault();
  const phrase = input.value.trim();
  auto = false;
  if (!phrase) { input.focus(); return; }
  show(phrase);
  loud(700);
});
input.addEventListener('focus', stopAuto);
input.addEventListener('pointerdown', stopAuto);
$('sayChips').addEventListener('click', (e) => {
  const chip = e.target.closest('button');
  if (!chip) { return; }
  stopAuto();
  input.value = chip.textContent;
  show(chip.textContent);
  loud(700);
});

if (canListen) {
  const mic = $('sayMic');
  mic.hidden = false;
  mic.addEventListener('click', async () => {
    if (hero.classList.contains('is-listening')) { return; }
    stopAuto();
    input.value = '';
    input.placeholder = 'Te escucho…';
    clearTimeout(loudTimer);
    hero.classList.add('is-listening', 'is-loud');
    const said = await listenOnce((partial) => { input.value = partial; });
    hero.classList.remove('is-listening', 'is-loud');
    input.placeholder = 'cobra 150 pesos por tacos';
    if (said) {
      input.value = said;
      show(said);
    } else {
      $('consoleLabel').textContent = 'No te escuché. Escríbelo aquí:';
      input.focus();
    }
  });
}

$('tkCodePath').setAttribute('d', codePath(demos[0].toLowerCase()));
if (auto) { dictate(); }

// ------------------------------------------------------------------ escenas con scroll
const scenes = [...document.querySelectorAll('[data-scene]')];
const stage = $('beatsStage');
const steps = [...$('beatsSteps').children];
const shots = [...stage.querySelectorAll('.phone img')];
const reel = $('dia');
const track = $('reelTrack');
const lines = [...$('creedLines').children];
const canPin = window.matchMedia('(min-width: 900px) and (min-height: 600px)');
let reelDistance = 0;
let beat = -1;

function setBeat(next) {
  if (next === beat) { return; }
  beat = next;
  stage.dataset.beat = String(beat);
  steps.forEach((li, i) => li.classList.toggle('is-on', i === beat));
  shots.forEach((img, i) => img.classList.toggle('is-on', i === beat));
}

/** La tira del día a día: fija y horizontal si hay espacio; si no, se desliza con el dedo. */
function measure() {
  const pin = canPin.matches && !still.matches;
  reel.classList.toggle('is-pinned', pin);
  if (pin) {
    reelDistance = Math.max(0, track.scrollWidth - window.innerWidth);
    reel.style.height = `${window.innerHeight + reelDistance}px`;
  } else {
    reelDistance = 0;
    reel.style.height = '';
    reel.style.removeProperty('--x');
  }
}

function paint() {
  const vh = window.innerHeight;
  for (const el of scenes) {
    const r = el.getBoundingClientRect();
    if (r.bottom < -vh || r.top > vh * 2) { continue; }
    let p;
    if (el.dataset.scene === 'pin') {
      p = r.height > vh ? clamp(-r.top / (r.height - vh)) : 0;      // lo recorrido mientras está fija
    } else if (el.dataset.scene === 'exit') {
      p = clamp(-r.top / r.height);                                  // cuánto se ha ido por arriba
    } else {
      p = clamp((vh - r.top) / (vh + r.height));                     // de que asoma a que se va
    }
    el.style.setProperty('--p', p.toFixed(4));
    if (el.id === 'como') {
      setBeat(p < 0.3 ? 0 : p < 0.66 ? 1 : 2);
    } else if (el === reel && reelDistance) {
      el.style.setProperty('--x', (p * reelDistance).toFixed(1));
    } else if (el.id === 'voz') {
      lines.forEach((li, i) => li.style.setProperty('--on', still.matches ? '1' : clamp(p * 3.6 - i * 1.05 + 0.75).toFixed(3)));
    }
  }
}

let queued = false;
function onScroll() {
  if (queued) { return; }
  queued = true;
  requestAnimationFrame(() => { queued = false; paint(); });
}

measure();
paint();
window.addEventListener('scroll', onScroll, { passive: true });
window.addEventListener('resize', () => { measure(); paint(); });
window.addEventListener('load', () => { measure(); paint(); });
still.addEventListener('change', () => { measure(); paint(); });
// Las fotos de la tira cargan tarde y la ensanchan: se vuelve a medir.
for (const img of track.querySelectorAll('img')) { img.addEventListener('load', () => { measure(); paint(); }, { once: true }); }

const seen = new IntersectionObserver((entries) => {
  for (const entry of entries) {
    if (entry.target === hero) { heroInView = entry.isIntersecting; continue; }
    if (entry.isIntersecting) { entry.target.classList.add('in'); seen.unobserve(entry.target); }
  }
}, { threshold: 0.18 });
seen.observe(hero);
for (const el of document.querySelectorAll('.rise')) { seen.observe(el); }

// ------------------------------------------------------------------ quien ya entró va directo a la app
try {
  const me = await (await fetch('/api/auth/me')).json();
  if (me.signedIn || me.required === false) {
    for (const link of document.querySelectorAll('[data-cta]')) {
      if (link.dataset.cta === 'enter' && link.closest('.end')) { link.hidden = true; continue; }
      link.textContent = 'Abrir la app';
      link.href = './';
    }
  }
} catch (e) {
  // sin servidor la página sigue sirviendo: los botones llevan a entrar
}
