// La cuenta por link: lo que ve cada persona del grupo. Toca su nombre, paga su parte con CoDi y
// todos ven quién falta. El monto de cada parte lo fijó quien armó la cuenta; aquí no se cambia.

import { secondsUntil, clock } from './format.js';
import { saveReceipt } from './receipt.js';

const $ = (id) => document.getElementById(id);
const token = new URLSearchParams(location.search).get('c') || '';
const base = `/api/bill/${encodeURIComponent(token)}`;

let bill = null;
let mine = null;     // índice de la parte que esta persona está pagando
let payment = null;  // PaymentDto de esa parte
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

// ------------------------------------------------------------------ la cuenta
function renderBill() {
  const all = bill.parts.length;
  $('cuTitle').textContent = `Cuenta de ${bill.totalDisplay}`;
  $('cuSub').textContent = [bill.concept, bill.tipDisplay !== '$0.00' ? `incluye ${bill.tipDisplay} de propina` : '']
    .filter(Boolean).join(' · ');
  const missing = bill.parts.filter((p) => !p.paid).map((p) => p.name);
  $('cuProgress').textContent = missing.length === 0 ? 'Ya pagaron todos. ¡Cuenta saldada!'
    : `${bill.paidCount} de ${all} ya pagaron. ${missing.length === 1 ? 'Falta' : 'Faltan'} ${missing.join(', ')}.`;
  $('cuBar').style.width = `${Math.round(100 * bill.paidCount / all)}%`;
  document.querySelector('.cu-ask').hidden = missing.length === 0;
  $('cuParts').replaceChildren(...bill.parts.map((part) => {
    const li = document.createElement('li');
    li.className = 'bill-part-row' + (part.paid ? ' paid' : '');
    const who = document.createElement('b');
    who.textContent = part.name;
    const owes = document.createElement('span');
    owes.className = 'bill-part-amount';
    owes.textContent = part.amountDisplay;
    li.append(who, owes);
    if (part.paid) {
      const chip = document.createElement('span');
      chip.className = 'chip chip-ok';
      chip.textContent = 'Pagó';
      li.append(chip);
    } else {
      const pay = document.createElement('button');
      pay.type = 'button';
      pay.className = 'btn btn-primary btn-sm';
      pay.dataset.pay = part.index;
      pay.textContent = 'Soy yo, pagar';
      pay.setAttribute('aria-label', `Soy ${part.name}, pagar ${part.amountDisplay}`);
      li.append(pay);
    }
    return li;
  }));
}

// ------------------------------------------------------------------ mi parte
function renderPayment() {
  const paid = payment.status === 'PAID';
  const pending = payment.status === 'PENDING' && secondsUntil(payment.expiresAt) > 0;
  $('cuPay').classList.toggle('paid', paid);
  $('cuName').textContent = `La parte de ${payment.name}`;
  $('cuStatus').textContent = paid ? 'Pagado' : pending ? 'Esperando pago' : 'Vencido';
  $('cuStatus').className = paid ? 'chip chip-ok' : pending ? 'chip chip-wait' : 'chip chip-bad';
  $('cuAmount').textContent = payment.amountDisplay;
  const link = Boolean(payment.payUrl);
  $('cuCode').hidden = link || !pending || !payment.code;
  $('cuLink').hidden = !(link && pending);
  if (link) { $('cuLink').href = payment.payUrl; }
  if (!link && pending && payment.code) {
    $('cuCodeLabel').textContent = payment.demo ? 'Código de demostración · no es un QR de CoDi'
      : 'Escanéalo con la app de tu banco, en la sección CoDi';
    // El número al final evita que el navegador muestre el código de un cobro anterior ya vencido.
    $('cuQr').src = `${base}/parts/${mine}/qr.png?v=${Date.parse(payment.expiresAt)}`;
    $('cuQr').alt = payment.demo ? 'Código de demostración' : `Código QR de CoDi por ${payment.amountDisplay}`;
  }
  $('cuSimulate').hidden = !(payment.demo && pending);
  $('cuReceipt').hidden = !paid;
  $('cuBack').textContent = pending ? 'No soy yo, regresar' : 'Ver la cuenta';
  $('cuHelp').textContent = paid
    ? (payment.demo ? 'Pago simulado: no se movió dinero. Ya apareces como pagado.' : 'Pago recibido. Ya apareces como pagado. ¡Gracias!')
    : pending ? `Esta página se actualiza sola cuando pagues. Vence en ${clock(secondsUntil(payment.expiresAt))}.`
      : 'El cobro venció sin pagarse. Regresa a la cuenta y toca tu nombre otra vez.';
}

async function tick() {
  try {
    if (mine !== null) {
      payment = await call(`/parts/${mine}`);
      renderPayment();
    } else {
      bill = await call('');
      renderBill();
    }
  } catch (e) { /* se reintenta en la siguiente vuelta */ }
}

$('cuParts').addEventListener('click', async (e) => {
  const pay = e.target.closest('[data-pay]');
  if (!pay) { return; }
  pay.disabled = true;
  try {
    const index = Number(pay.dataset.pay);
    // En un teléfono no se puede escanear la propia pantalla: se pide la página de pago.
    const phone = window.matchMedia('(pointer: coarse)').matches;
    payment = await call(`/parts/${index}/pay`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ mode: phone ? 'link' : 'qr' })
    });
    mine = index;
    $('cuBill').hidden = true;
    $('cuPay').hidden = false;
    renderPayment();
    window.scrollTo(0, 0);
  } catch (err) {
    toast(err.message);
    pay.disabled = false;
  }
});

$('cuSimulate').addEventListener('click', async () => {
  $('cuSimulate').disabled = true;
  try { payment = await call(`/parts/${mine}/simulate-payment`, { method: 'POST' }); }
  catch (e) { toast(e.message); }
  $('cuSimulate').disabled = false;
  renderPayment();
});

$('cuReceipt').addEventListener('click', async () => {
  $('cuReceipt').disabled = true;
  await saveReceipt(() => call(`/parts/${mine}/receipt`), toast);
  $('cuReceipt').disabled = false;
});

$('cuBack').addEventListener('click', async () => {
  mine = null;
  payment = null;
  $('cuPay').hidden = true;
  $('cuBill').hidden = false;
  await tick();
});

// ------------------------------------------------------------------ arranque
(async () => {
  try {
    if (!token) { throw new Error('A este link le falta la clave de la cuenta. Pide que te lo compartan de nuevo.'); }
    bill = await call('');
    $('cuDemo').hidden = !bill.demo;
    $('cuLoading').hidden = true;
    $('cuBill').hidden = false;
    renderBill();
    poll = setInterval(tick, 3000);
  } catch (e) {
    $('cuLoading').hidden = true;
    $('cuMissing').hidden = false;
    $('cuMissing').textContent = e.message;
  }
})();
