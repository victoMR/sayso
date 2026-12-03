// La cuenta de fiado por link: lo que ve quien debe. Con el link solo se ve esa cuenta (el nombre y lo
// que debe) y se paga toda o una parte con CoDi, a favor del negocio. No hay cuenta ni registro.

import { money, parseCentavos, secondsUntil, clock } from './format.js';
import { saveReceipt } from './receipt.js';

const $ = (id) => document.getElementById(id);
const token = new URLSearchParams(location.search).get('f') || '';
const base = `/api/tab/${encodeURIComponent(token)}`;

let tab = null;      // la cuenta: nombre y lo que debe
let how = 'all';     // all | part
let payment = null;  // el cobro que se está pagando
let poll = 0;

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

function view(id) {
  for (const main of ['dbForm', 'dbPayment', 'dbSettled']) { $(main).hidden = main !== id; }
  window.scrollTo(0, 0);
}

// ------------------------------------------------------------------ cuánto debo y cuánto pago
/** Lo que se va a pagar, en centavos; null si el abono escrito no sirve. */
function amount() {
  if (how === 'all') { return tab.balanceCentavos; }
  const part = parseCentavos($('dbPart').value);
  return part && part <= tab.balanceCentavos ? part : null;
}

function renderForm() {
  $('dbName').textContent = tab.name;
  const owed = document.createElement('b');
  owed.textContent = tab.balanceDisplay;
  $('dbBalance').replaceChildren(owed, ' por pagar');
  for (const b of $('dbHow').children) { b.setAttribute('aria-checked', String(b.dataset.how === how)); }
  $('dbPartRow').hidden = how !== 'part';
  const cents = amount();
  const typed = $('dbPart').value.trim() !== '';
  $('dbError').textContent = how === 'part' && typed && !cents
    ? `Escribe un monto de hasta ${tab.balanceDisplay}.` : '';
  $('dbPay').disabled = !cents;
  $('dbPay').textContent = !cents ? 'Escribe cuánto abonas'
    : how === 'all' ? `Pagar ${money(cents)} con CoDi` : `Abonar ${money(cents)} con CoDi`;
}

$('dbHow').addEventListener('click', (e) => {
  const b = e.target.closest('[data-how]');
  if (!b) { return; }
  how = b.dataset.how;
  renderForm();
  if (how === 'part') { $('dbPart').focus(); }
});
$('dbPart').addEventListener('input', renderForm);

// ------------------------------------------------------------------ pagar
function renderPayment() {
  const paid = payment.status === 'PAID';
  const pending = payment.status === 'PENDING' && secondsUntil(payment.expiresAt) > 0;
  $('dbPayment').classList.toggle('paid', paid);
  $('dbStatus').textContent = paid ? 'Pagado' : pending ? 'Esperando pago' : 'Vencido';
  $('dbStatus').className = paid ? 'chip chip-ok' : pending ? 'chip chip-wait' : 'chip chip-bad';
  $('dbPaid').textContent = payment.amountDisplay;
  $('dbConcept').textContent = `Cuenta de ${tab.name}`;
  const link = Boolean(payment.payUrl);
  $('dbCode').hidden = link || !pending || !payment.code;
  $('dbLink').hidden = !(link && pending);
  if (link) { $('dbLink').href = payment.payUrl; }
  if (!link && pending && payment.code) {
    $('dbCodeLabel').textContent = payment.demo ? 'Código de demostración · no es un QR de CoDi'
      : 'Escanéalo con la app de tu banco, en la sección CoDi';
    const src = `${base}/payments/${encodeURIComponent(payment.id)}/qr.png`;
    if (!$('dbQr').src.endsWith(src)) { $('dbQr').src = src; }
    $('dbQr').alt = payment.demo ? 'Código de demostración' : `Código QR de CoDi por ${payment.amountDisplay}`;
  }
  $('dbSimulate').hidden = !(payment.demo && pending);
  $('dbReceipt').hidden = !paid;
  // Ya pagado, «regresar» solo tiene sentido si todavía queda algo por pagar.
  const left = paid && !tab.settled && tab.balanceCentavos > 0;
  // Mientras un cobro espera pago no se saca otro: así un pago nunca se cuenta dos veces.
  $('dbBack').hidden = pending || (paid && !left);
  $('dbBack').textContent = paid ? 'Ver mi cuenta' : 'Intentar de nuevo';
  const sim = payment.demo ? 'Pago simulado: no se movió dinero. ' : '';
  $('dbHelp').textContent = paid
    ? sim + (left ? `Abono recibido. Te quedan ${tab.balanceDisplay} por pagar.` : 'Tu cuenta quedó saldada. ¡Gracias!')
    : pending ? `Esta página se actualiza sola cuando pagues. Vence en ${clock(secondsUntil(payment.expiresAt))}; `
        + 'para pagar otro monto, espera a que venza.'
      : 'El cobro venció sin pagarse. Inténtalo otra vez.';
  if (!pending) { clearInterval(poll); }
}

/** Al pagarse, la cuenta se vuelve a pedir: así se sabe cuánto queda. */
async function settle(before) {
  if (before !== 'PAID' && payment.status === 'PAID') {
    try { tab = await call(''); } catch (e) { /* se muestra lo que ya se sabía */ }
  }
}

async function tick() {
  const before = payment.status;
  try { payment = await call(`/payments/${encodeURIComponent(payment.id)}`); } catch (e) { /* se reintenta */ }
  await settle(before);
  renderPayment();
}

function show(next) {
  payment = next;
  view('dbPayment');
  renderPayment();
  clearInterval(poll);
  poll = setInterval(tick, 2500);
}

$('dbPay').addEventListener('click', async () => {
  const cents = amount();
  if (!cents) { return; }
  $('dbPay').disabled = true;
  try {
    // En un teléfono no se puede escanear la propia pantalla: se pide la página de pago.
    const phone = window.matchMedia('(pointer: coarse)').matches;
    show(await call('/payments', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ amountCentavos: how === 'part' ? cents : null, mode: phone ? 'link' : 'qr' })
    }));
  } catch (e) {
    toast(e.message);
    renderForm();
  }
});

$('dbSimulate').addEventListener('click', async () => {
  $('dbSimulate').disabled = true;
  const before = payment.status;
  try {
    payment = await call(`/payments/${encodeURIComponent(payment.id)}/simulate-payment`, { method: 'POST' });
    await settle(before);
  } catch (e) { toast(e.message); }
  $('dbSimulate').disabled = false;
  renderPayment();
});

$('dbReceipt').addEventListener('click', async () => {
  $('dbReceipt').disabled = true;
  await saveReceipt(() => call(`/payments/${encodeURIComponent(payment.id)}/receipt`), toast);
  $('dbReceipt').disabled = false;
});

$('dbBack').addEventListener('click', async () => {
  clearInterval(poll);
  payment = null;
  try { tab = await call(''); } catch (e) { /* se queda lo que ya se sabía */ }
  open();
});

// ------------------------------------------------------------------ arranque
function open() {
  $('dbDemo').hidden = !tab.demo;
  if (tab.settled) {
    $('dbSettledTitle').textContent = `${tab.name}, tu cuenta ya quedó saldada`;
    view('dbSettled');
    return;
  }
  document.title = `Cuenta de ${tab.name} · SaySo`;
  // Si ya hay un cobro esperando pago (lo generó el negocio o se quedó a medias), se paga ese.
  if (tab.payment) { show(tab.payment); return; }
  how = 'all';
  $('dbPart').value = '';
  renderForm();
  view('dbForm');
}

(async () => {
  try {
    if (!token) { throw new Error('A este link le falta la clave. Pide que te lo manden de nuevo.'); }
    tab = await call('');
    $('dbLoading').hidden = true;
    open();
  } catch (e) {
    $('dbLoading').hidden = true;
    $('dbMissing').hidden = false;
    $('dbMissing').textContent = e.message;
  }
})();
