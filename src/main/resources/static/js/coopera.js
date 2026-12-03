// La cooperacha por link: lo que ve cada persona del grupo. Elige cuánto pone, paga con CoDi y todos
// ven cuánto se lleva juntado. El dinero llega a quien abrió la cooperacha.

import { money, parseCentavos, secondsUntil, clock } from './format.js';
import { saveReceipt } from './receipt.js';

const $ = (id) => document.getElementById(id);
const token = new URLSearchParams(location.search).get('k') || '';
const base = `/api/pool/${encodeURIComponent(token)}`;
const SUGGESTED = [5000, 10000, 20000, 50000];

let pool = null;
let picked = 0;      // centavos del monto sugerido elegido (0 = ninguno)
let number = null;   // número de mi aportación
let payment = null;  // PaymentDto de mi aportación

async function call(path, options) {
  let res;
  try { res = await fetch(base + path, options); }
  catch (e) { throw new Error('No hay conexión. Revisa tu internet e inténtalo de nuevo.'); }
  let body = null;
  try { body = await res.json(); } catch (e) { /* sin cuerpo */ }
  if (!res.ok) { throw new Error(body && body.error ? body.error : 'No se pudo completar. Inténtalo de nuevo.'); }
  return body;
}

let toastTimer = 0;
function toast(text) {
  $('toast').textContent = text;
  $('toast').hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { $('toast').hidden = true; }, 4000);
}

// ------------------------------------------------------------------ la cooperacha
const amount = () => parseCentavos($('coCustom').value) || picked;

function renderAmounts() {
  const left = pool.goalCentavos - pool.raisedCentavos;
  const options = SUGGESTED.filter((c) => c <= pool.maxCentavos).map((c) => ({ cents: c, label: money(c).replace('.00', '') }));
  // Cerrar la meta de un toque, si lo que falta no es uno de los montos de siempre.
  if (pool.raisedCentavos > 0 && left > 0 && left <= pool.maxCentavos && !SUGGESTED.includes(left)) {
    options.push({ cents: left, label: `Lo que falta: ${money(left)}` });
  }
  const typed = Boolean(parseCentavos($('coCustom').value));
  $('coAmounts').replaceChildren(...options.map((o) => {
    const b = document.createElement('button');
    b.type = 'button';
    b.setAttribute('role', 'radio');
    b.dataset.amount = o.cents;
    b.setAttribute('aria-checked', String(!typed && picked === o.cents));
    b.textContent = o.label;
    return b;
  }));
}

function renderPool() {
  $('coTitle').textContent = pool.title;
  const got = document.createElement('b');
  got.textContent = pool.raisedDisplay;
  $('coRaised').replaceChildren(got, ` de ${pool.goalDisplay}`);
  $('coBar').style.width = `${pool.percent}%`;
  const left = pool.goalCentavos - pool.raisedCentavos;
  const people = pool.count === 0 ? 'Sé la primera persona en aportar.'
    : `${pool.count === 1 ? 'Ya aportó 1 persona' : `Ya aportaron ${pool.count} personas`}.`;
  $('coProgress').textContent = left <= 0 ? `¡Meta lograda! ${people} Todavía puedes aportar.`
    : `Faltan ${money(left)}. ${people}`;
  $('coGifts').replaceChildren(...pool.gifts.map((g) => {
    const li = document.createElement('li');
    const who = document.createElement('span');
    who.textContent = g.name || 'Alguien';
    const gave = document.createElement('b');
    gave.textContent = g.amountDisplay;
    li.append(who, gave);
    return li;
  }));
  renderAmounts();
  renderPay();
}

function renderPay() {
  const cents = amount();
  const typed = $('coCustom').value.trim();
  const bad = typed && !parseCentavos(typed) ? 'Escribe el monto solo con números, por ejemplo 150.'
    : cents > pool.maxCentavos ? `El máximo por aportación es ${money(pool.maxCentavos)}.` : '';
  $('coError').textContent = bad;
  $('coPay').disabled = cents === 0 || Boolean(bad);
  $('coPay').textContent = cents === 0 || bad ? 'Elige cuánto pones' : `Aportar ${money(cents)} con CoDi`;
}

$('coAmounts').addEventListener('click', (e) => {
  const b = e.target.closest('[data-amount]');
  if (!b) { return; }
  picked = Number(b.dataset.amount);
  $('coCustom').value = '';
  renderAmounts();
  renderPay();
});
$('coCustom').addEventListener('input', () => { renderAmounts(); renderPay(); });

// ------------------------------------------------------------------ mi aportación
function renderPayment() {
  const paid = payment.status === 'PAID';
  const pending = payment.status === 'PENDING' && secondsUntil(payment.expiresAt) > 0;
  $('coPayment').classList.toggle('paid', paid);
  $('coStatus').textContent = paid ? 'Pagado' : pending ? 'Esperando pago' : 'Vencido';
  $('coStatus').className = paid ? 'chip chip-ok' : pending ? 'chip chip-wait' : 'chip chip-bad';
  $('coAmount').textContent = payment.amountDisplay;
  $('coConcept').textContent = pool.title;
  const link = Boolean(payment.payUrl);
  $('coCode').hidden = link || !pending || !payment.code;
  $('coLink').hidden = !(link && pending);
  if (link) { $('coLink').href = payment.payUrl; }
  if (!link && pending && payment.code) {
    $('coCodeLabel').textContent = payment.demo ? 'Código de demostración · no es un QR de CoDi'
      : 'Escanéalo con la app de tu banco, en la sección CoDi';
    const src = `${base}/gifts/${number}/qr.png`;
    if (!$('coQr').src.endsWith(src)) { $('coQr').src = src; }
    $('coQr').alt = payment.demo ? 'Código de demostración' : `Código QR de CoDi por ${payment.amountDisplay}`;
  }
  $('coSimulate').hidden = !(payment.demo && pending);
  $('coReceipt').hidden = !paid;
  $('coBack').textContent = paid ? 'Ver la cooperacha' : pending ? 'Cambiar monto' : 'Intentar de nuevo';
  $('coHelp').textContent = paid
    ? (payment.demo ? 'Pago simulado: no se movió dinero. Tu aportación ya cuenta.' : 'Pago recibido. Tu aportación ya cuenta. ¡Gracias!')
    : pending ? `Esta página se actualiza sola cuando pagues. Vence en ${clock(secondsUntil(payment.expiresAt))}.`
      : 'El cobro venció sin pagarse. Regresa y elige el monto otra vez.';
}

async function tick() {
  try {
    if (number !== null) {
      payment = await call(`/gifts/${number}`);
      renderPayment();
    } else if (document.activeElement !== $('coCustom') && document.activeElement !== $('coName')) {
      pool = await call('');
      renderPool();
    }
  } catch (e) { /* se reintenta en la siguiente vuelta */ }
}

$('coPay').addEventListener('click', async () => {
  $('coPay').disabled = true;
  try {
    // En un teléfono no se puede escanear la propia pantalla: se pide la página de pago.
    const phone = window.matchMedia('(pointer: coarse)').matches;
    const created = await call('/gifts', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ amountCentavos: amount(), name: $('coName').value.trim(), mode: phone ? 'link' : 'qr' })
    });
    number = created.number;
    payment = created.payment;
    $('coPool').hidden = true;
    $('coPayment').hidden = false;
    renderPayment();
    window.scrollTo(0, 0);
  } catch (e) {
    toast(e.message);
    renderPay();
  }
});

$('coSimulate').addEventListener('click', async () => {
  $('coSimulate').disabled = true;
  try { payment = await call(`/gifts/${number}/simulate-payment`, { method: 'POST' }); }
  catch (e) { toast(e.message); }
  $('coSimulate').disabled = false;
  renderPayment();
});

$('coReceipt').addEventListener('click', async () => {
  $('coReceipt').disabled = true;
  await saveReceipt(() => call(`/gifts/${number}/receipt`), toast);
  $('coReceipt').disabled = false;
});

$('coBack').addEventListener('click', async () => {
  if (payment && payment.status === 'PAID') { picked = 0; $('coCustom').value = ''; }
  number = null;
  payment = null;
  $('coPayment').hidden = true;
  $('coPool').hidden = false;
  await tick();
});

// ------------------------------------------------------------------ arranque
(async () => {
  try {
    if (!token) { throw new Error('A este link le falta la clave de la cooperacha. Pide que te lo compartan de nuevo.'); }
    pool = await call('');
    // Un link de anticipo abierto aquí va a su página.
    if (pool.fixedCentavos > 0) { location.replace(`aparta.html?k=${encodeURIComponent(token)}`); return; }
    $('coDemo').hidden = !pool.demo;
    document.title = `Cooperacha: ${pool.title} · SaySo`;
    $('coLoading').hidden = true;
    $('coPool').hidden = false;
    renderPool();
    setInterval(tick, 3000);
  } catch (e) {
    $('coLoading').hidden = true;
    $('coMissing').hidden = false;
    $('coMissing').textContent = e.message;
  }
})();
