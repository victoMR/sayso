// El link de anticipo: lo que ve quien aparta. El monto lo fijó el negocio; aquí solo se deja el nombre
// (y una nota), se paga con CoDi y el negocio ve quién apartó. No hay lista pública de quién ya apartó.

import { secondsUntil, clock } from './format.js';
import { saveReceipt } from './receipt.js';

const $ = (id) => document.getElementById(id);
const token = new URLSearchParams(location.search).get('k') || '';
const base = `/api/pool/${encodeURIComponent(token)}`;
const NAME_KEY = 'sayso-nombre';

let deposit = null;
let number = null;   // número de mi anticipo
let payment = null;  // PaymentDto de mi anticipo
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

function recall() {
  try { return localStorage.getItem(NAME_KEY) || ''; } catch (e) { return ''; }
}
function remember(name) {
  try { localStorage.setItem(NAME_KEY, name); } catch (e) { /* modo privado */ }
}

// ------------------------------------------------------------------ mi anticipo
function renderPayment() {
  const paid = payment.status === 'PAID';
  const pending = payment.status === 'PENDING' && secondsUntil(payment.expiresAt) > 0;
  $('apPayment').classList.toggle('paid', paid);
  $('apStatus').textContent = paid ? 'Apartado' : pending ? 'Esperando pago' : 'Vencido';
  $('apStatus').className = paid ? 'chip chip-ok' : pending ? 'chip chip-wait' : 'chip chip-bad';
  $('apPaid').textContent = payment.amountDisplay;
  $('apConcept').textContent = `${deposit.title}${payment.name ? ` · a nombre de ${payment.name}` : ''}`;
  const link = Boolean(payment.payUrl);
  $('apCode').hidden = link || !pending || !payment.code;
  $('apLink').hidden = !(link && pending);
  if (link) { $('apLink').href = payment.payUrl; }
  if (!link && pending && payment.code) {
    $('apCodeLabel').textContent = payment.demo ? 'Código de demostración · no es un QR de CoDi'
      : 'Escanéalo con la app de tu banco, en la sección CoDi';
    const src = `${base}/gifts/${number}/qr.png`;
    if (!$('apQr').src.endsWith(src)) { $('apQr').src = src; }
    $('apQr').alt = payment.demo ? 'Código de demostración' : `Código QR de CoDi por ${payment.amountDisplay}`;
  }
  $('apSimulate').hidden = !(payment.demo && pending);
  $('apReceipt').hidden = !paid;
  $('apBack').hidden = paid;
  $('apBack').textContent = pending ? 'Regresar' : 'Intentar de nuevo';
  $('apHelp').textContent = paid
    ? (payment.demo ? 'Pago simulado: no se movió dinero. El negocio ya ve tu apartado.'
      : 'Anticipo recibido. El negocio ya ve tu apartado. Guarda tu comprobante.')
    : pending ? `Esta página se actualiza sola cuando pagues. Vence en ${clock(secondsUntil(payment.expiresAt))}.`
      : 'El cobro venció sin pagarse. Regresa e inténtalo otra vez.';
  if (!pending) { clearInterval(poll); }
}

async function tick() {
  try { payment = await call(`/gifts/${number}`); } catch (e) { /* se reintenta en la siguiente vuelta */ }
  renderPayment();
}

$('apPay').addEventListener('click', async () => {
  const name = $('apName').value.trim();
  if (!name) {
    $('apError').textContent = 'Escribe tu nombre para apartar.';
    $('apName').focus();
    return;
  }
  $('apError').textContent = '';
  $('apPay').disabled = true;
  try {
    remember(name);
    // En un teléfono no se puede escanear la propia pantalla: se pide la página de pago.
    const phone = window.matchMedia('(pointer: coarse)').matches;
    const created = await call('/gifts', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name, note: $('apNote').value.trim(), mode: phone ? 'link' : 'qr' })
    });
    number = created.number;
    payment = created.payment;
    $('apForm').hidden = true;
    $('apPayment').hidden = false;
    renderPayment();
    clearInterval(poll);
    poll = setInterval(tick, 2500);
    window.scrollTo(0, 0);
  } catch (e) { toast(e.message); }
  $('apPay').disabled = false;
});

$('apName').addEventListener('input', () => { $('apError').textContent = ''; });

$('apSimulate').addEventListener('click', async () => {
  $('apSimulate').disabled = true;
  try { payment = await call(`/gifts/${number}/simulate-payment`, { method: 'POST' }); }
  catch (e) { toast(e.message); }
  $('apSimulate').disabled = false;
  renderPayment();
});

$('apReceipt').addEventListener('click', async () => {
  $('apReceipt').disabled = true;
  await saveReceipt(() => call(`/gifts/${number}/receipt`), toast);
  $('apReceipt').disabled = false;
});

$('apBack').addEventListener('click', () => {
  clearInterval(poll);
  number = null;
  payment = null;
  $('apPayment').hidden = true;
  $('apForm').hidden = false;
});

// ------------------------------------------------------------------ arranque
(async () => {
  try {
    if (!token) { throw new Error('A este link le falta la clave. Pide que te lo compartan de nuevo.'); }
    deposit = await call('');
    // Un link de cooperacha abierto aquí va a su página.
    if (!deposit.fixedCentavos) { location.replace(`coopera.html?k=${encodeURIComponent(token)}`); return; }
    $('apDemo').hidden = !deposit.demo;
    document.title = `Aparta: ${deposit.title} · SaySo`;
    $('apTitle').textContent = deposit.title;
    const amount = document.createElement('b');
    amount.textContent = deposit.fixedDisplay;
    $('apAmount').replaceChildren(amount, ' de anticipo');
    $('apPay').textContent = `Apartar con ${deposit.fixedDisplay}`;
    $('apName').value = recall();
    $('apLoading').hidden = true;
    $('apForm').hidden = false;
  } catch (e) {
    $('apLoading').hidden = true;
    $('apMissing').hidden = false;
    $('apMissing').textContent = e.message.includes('cooperacha') ? 'Este link de anticipo no existe o ya cerró.' : e.message;
  }
})();
