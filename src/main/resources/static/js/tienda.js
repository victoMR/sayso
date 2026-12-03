// La tienda pública: lo que ve quien paga. No hay cuenta ni registro: se elige, se ve el total y se
// paga con CoDi. Los precios los pone el servidor; esta página solo manda productos y cantidades.

import { money, parseCentavos, secondsUntil, clock } from './format.js';
import { canListen, listenOnce } from './speech.js';
import { saveReceipt } from './receipt.js';

const $ = (id) => document.getElementById(id);
const params = new URLSearchParams(location.search);
const token = params.get('t') || '';
const seller = params.get('v') || '';
// El código de una mesa (o puesto, o cuarto) trae su nombre: el pedido le llega al negocio marcado con ella.
const place = (params.get('m') || '').trim().slice(0, 24);
const base = `/api/store/${encodeURIComponent(token)}`;
// La tarjeta de sellos es una clave guardada en este teléfono: sin cuenta y sin datos personales.
const CARD_KEY = `sayso-sellos-${token}`;
const NAME_KEY = 'sayso-nombre';

function remember(key, value) {
  try { if (value) { localStorage.setItem(key, value); } else { localStorage.removeItem(key); } } catch (e) { /* modo privado */ }
}
function recall(key) {
  try { return localStorage.getItem(key) || ''; } catch (e) { return ''; }
}

let store = null;
let tip = 0;
let order = null;
let poll = 0;
let card = null; // la tarjeta de sellos de este teléfono, si ya tiene
let redeeming = false;
let redeemTimer = 0;
const cart = new Map();

/** Lo más que se puede pedir de un producto: lo que queda, si el negocio lleva la cuenta. */
const room = (p) => (p.stock === null || p.stock === undefined ? 99 : Math.min(99, p.stock));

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

// ------------------------------------------------------------------ elegir
function totals() {
  const products = store.products.reduce((sum, p) => sum + p.priceCentavos * (cart.get(p.id) || 0), 0);
  const custom = parseCentavos($('stCustom').value) || 0;
  const subtotal = products + custom;
  const tipAmount = Math.round(subtotal * tip / 100);
  return { subtotal, tipAmount, total: subtotal + tipAmount, custom };
}

function row(p) {
  const qty = cart.get(p.id) || 0;
  const max = room(p);
  const li = document.createElement('li');
  li.className = (qty > 0 ? 'picked' : '') + (max === 0 ? ' out' : '');
  const name = document.createElement('span');
  name.className = 'store-name';
  const b = document.createElement('b');
  b.textContent = p.name;
  const price = document.createElement('small');
  price.textContent = p.priceDisplay;
  name.append(b, price);
  if (max === 0) {
    const out = document.createElement('small');
    out.className = 'store-out';
    out.textContent = 'Agotado';
    name.append(out);
    li.append(name);
    return li;
  }
  if (max <= 5) {
    const few = document.createElement('small');
    few.className = 'store-out';
    few.textContent = max === 1 ? 'Queda 1' : `Quedan ${max}`;
    name.append(few);
  }
  const stepper = document.createElement('div');
  stepper.className = 'stepper';
  const less = document.createElement('button');
  less.type = 'button';
  less.textContent = '−';
  less.dataset.less = p.id;
  less.disabled = qty === 0;
  less.setAttribute('aria-label', `Uno menos de ${p.name}`);
  const count = document.createElement('output');
  count.textContent = qty;
  const more = document.createElement('button');
  more.type = 'button';
  more.textContent = '+';
  more.dataset.more = p.id;
  more.disabled = qty >= max;
  more.setAttribute('aria-label', `Uno más de ${p.name}`);
  stepper.append(less, count, more);
  li.append(name, stepper);
  return li;
}

function render() {
  $('stProducts').replaceChildren(...store.products.map(row));
  $('stProducts').hidden = store.products.length === 0;
  for (const b of $('stTips').children) { b.setAttribute('aria-checked', String(Number(b.dataset.tip) === tip)); }
  const t = totals();
  const tooMuch = t.total > store.maxCentavos;
  $('stBreakdown').textContent = t.total === 0 ? ''
    : tooMuch ? `El máximo por pago es ${money(store.maxCentavos)}.`
      : t.tipAmount > 0 ? `${money(t.subtotal)} + ${money(t.tipAmount)} de propina` : '';
  // Cerrada, se puede ver el menú pero no pagar: el servidor tampoco lo aceptaría.
  $('stClosed').hidden = !store.closed;
  $('stPay').disabled = t.total === 0 || tooMuch || store.closed;
  $('stPay').textContent = store.closed ? 'Tienda cerrada'
    : t.total === 0 ? 'Elige qué vas a pagar' : `Pagar ${money(t.total)} con CoDi`;
}

$('stProducts').addEventListener('click', (e) => {
  const more = e.target.closest('[data-more]');
  const less = e.target.closest('[data-less]');
  if (!more && !less) { return; }
  const id = (more || less).dataset.more || (more || less).dataset.less;
  const product = store.products.find((p) => p.id === id);
  const next = Math.max(0, Math.min(product ? room(product) : 0, (cart.get(id) || 0) + (more ? 1 : -1)));
  if (next > 0) { cart.set(id, next); } else { cart.delete(id); }
  render();
  const again = $('stProducts').querySelector(`[data-${more ? 'more' : 'less'}="${id}"]`);
  if (again && !again.disabled) { again.focus(); }
});
$('stCustom').addEventListener('input', render);

// Pedido dictado: el servidor dice qué productos del menú entendió; aquí solo se suman al pedido.
async function understand(text) {
  if (!text) { return; }
  try {
    const heard = await call('/say', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ text })
    });
    if (heard.length === 0) {
      $('stHeard').textContent = `No encontré “${text}” en el menú. Di el producto como aparece abajo.`;
      return;
    }
    const added = [];
    const short = [];
    for (const h of heard) {
      const product = store.products.find((p) => p.id === h.id);
      const max = product ? room(product) : 0;
      const now = cart.get(h.id) || 0;
      const take = Math.min(h.quantity, max - now);
      if (take > 0) { cart.set(h.id, now + take); added.push(`${take} ${h.name}`); }
      if (take < h.quantity) { short.push(max === 0 ? `${h.name} está agotado` : `de ${h.name} solo quedan ${max}`); }
    }
    $('stHeard').textContent = (added.length > 0 ? `Agregué ${added.join(', ')}. ` : '')
      + (short.length > 0 ? `Ojo: ${short.join('; ')}.` : '');
    $('stSay').value = '';
    render();
  } catch (e) { toast(e.message); }
}

$('stSayForm').addEventListener('submit', (e) => {
  e.preventDefault();
  understand($('stSay').value.trim());
});
$('stMic').addEventListener('click', async () => {
  if ($('stMic').getAttribute('aria-pressed') === 'true') { return; }
  $('stMic').setAttribute('aria-pressed', 'true');
  $('stHeard').textContent = 'Te escucho…';
  const text = await listenOnce((partial) => { $('stSay').value = partial; });
  $('stMic').setAttribute('aria-pressed', 'false');
  if (text) { await understand(text); }
  else { $('stHeard').textContent = 'No te escuché. Toca el micrófono otra vez o escríbelo.'; }
});
$('stTips').addEventListener('click', (e) => {
  const b = e.target.closest('[data-tip]');
  if (b) { tip = Number(b.dataset.tip); render(); }
});

// ------------------------------------------------------------------ sellos
function renderStamps() {
  const program = store.loyalty;
  $('stStamps').hidden = !program;
  if (!program) { return; }
  const stamps = card ? card.stamps : 0;
  const goal = card ? card.goal : program.goal;
  const reward = card ? card.reward : program.reward;
  const ready = Boolean(card && card.ready);
  $('stStamps').classList.toggle('ready', ready);
  $('stStampsTitle').textContent = ready ? `¡Ya tienes tu premio: ${reward}!` : `Junta ${goal} sellos y llévate ${reward}`;
  $('stStampRow').replaceChildren(...Array.from({ length: goal }, (_, i) => {
    const li = document.createElement('li');
    if (i < Math.min(stamps, goal)) { li.className = 'on'; }
    return li;
  }));
  $('stStampsText').textContent = ready
    ? 'Canjéalo frente al negocio: al tocar el botón se gastan tus sellos y la pantalla muestra la hora.'
    : !card ? 'Tu primer sello llega con tu primera compra de un producto. Se guarda en este teléfono.'
      : `Llevas ${stamps} de ${goal}. Cada compra pagada de un producto suma un sello.`
        + (card.redeemedAt ? ` Último premio canjeado: ${card.redeemedAt}.` : '');
  $('stRedeem').hidden = !ready;
  $('stRedeem').textContent = redeeming ? 'Sí, estoy frente al negocio: canjear' : 'Canjear mi premio';
}

async function loadCard() {
  const saved = recall(CARD_KEY);
  if (!store.loyalty || !saved) { card = null; return; }
  try { card = await call(`/cards/${encodeURIComponent(saved)}`); }
  catch (e) { card = null; } // el negocio cambió de tarjeta o esta ya no existe: se saca otra al comprar
}

$('stRedeem').addEventListener('click', async () => {
  clearTimeout(redeemTimer);
  if (!redeeming) {
    // Canjear gasta los sellos: pide un segundo toque.
    redeeming = true;
    redeemTimer = setTimeout(() => { redeeming = false; renderStamps(); }, 5000);
    renderStamps();
    return;
  }
  redeeming = false;
  try {
    card = await call(`/cards/${encodeURIComponent(card.token)}/redeem`, { method: 'POST' });
    renderStamps();
    $('stStampsTitle').textContent = `Premio canjeado: ${card.reward}`;
    $('stStampsText').textContent = `Canjeado ${card.redeemedAt}. Enséñale esta pantalla al negocio.`;
    $('stStamps').classList.add('ready');
  } catch (e) { toast(e.message); renderStamps(); }
});

// ------------------------------------------------------------------ pagar
function renderOrder() {
  const paid = order.status === 'PAID';
  const pending = order.status === 'PENDING' && secondsUntil(order.expiresAt) > 0;
  // «Listo»: el negocio avisó que ya se puede pasar por el pedido.
  const ready = paid && Boolean(order.ready) && !order.delivered;
  $('stOrder').classList.toggle('paid', paid);
  $('stOrder').classList.toggle('ready', ready);
  $('stStatus').textContent = order.delivered ? 'Entregado' : ready ? 'Listo' : paid ? 'Pagado'
    : pending ? 'Esperando pago' : 'Vencido';
  $('stStatus').className = paid ? 'chip chip-ok' : pending ? 'chip chip-wait' : 'chip chip-bad';
  $('stAmount').textContent = order.amountDisplay;
  // El número de pedido es lo que se dice al recoger: solo aparece ya pagado.
  $('stNumber').hidden = !(paid && order.number > 0);
  if (paid && order.number > 0) {
    const small = document.createElement('small');
    small.textContent = order.delivered ? 'Entregado. ¡Gracias!'
      : ready ? (order.place ? `Para ${order.place}. Si no te lo llevan, pasa por él.` : 'Ya está listo. Di tu número al recoger.')
        : `Tu número de pedido${order.name ? `, a nombre de ${order.name}` : ''}${order.place ? ` · ${order.place}` : ''}. Dilo al recoger.`;
    const headline = !ready ? `Pedido ${order.number}`
      : order.place ? `Tu pedido ${order.number} está listo` : `Pasa por tu pedido ${order.number}`;
    $('stNumber').replaceChildren(headline, small);
    document.title = ready ? `¡${headline}! · SaySo` : 'Paga aquí · SaySo';
  }
  $('stConcept').textContent = order.concept || '';
  const link = Boolean(order.payUrl);
  $('stCode').hidden = link || !pending;
  $('stLink').hidden = !(link && pending);
  if (link) { $('stLink').href = order.payUrl; }
  if (!link && pending) {
    $('stCodeLabel').textContent = order.demo ? 'Código de demostración · no es un QR de CoDi'
      : 'Escanéalo con la app de tu banco, en la sección CoDi';
    const src = `${base}/orders/${encodeURIComponent(order.id)}/qr.png`;
    if (!$('stQr').src.endsWith(src)) { $('stQr').src = src; }
    $('stQr').alt = order.demo ? 'Código de demostración' : `Código QR de CoDi por ${order.amountDisplay}`;
  }
  $('stSimulate').hidden = !(order.demo && pending);
  $('stReceipt').hidden = !paid;
  $('stAgain').textContent = paid ? 'Hacer otro pago' : pending ? 'Cambiar pedido' : 'Intentar de nuevo';
  $('stHelp').textContent = paid
    ? (order.demo ? 'Pago simulado: no se movió dinero. El negocio ya recibió el aviso.' : 'Pago recibido. El negocio ya tiene el aviso. ¡Gracias!')
    : pending ? `Esta página se actualiza sola cuando pagues. Vence en ${clock(secondsUntil(order.expiresAt))}.`
      : 'El código venció sin pagarse. Genera uno nuevo.';
  $('stStampNews').hidden = !(paid && card);
  if (paid && card) {
    $('stStampNews').textContent = card.ready ? `Juntaste tus ${card.goal} sellos: ya puedes canjear ${card.reward}.`
      : `Sellos: llevas ${card.stamps} de ${card.goal} para ${card.reward}.`;
  }
  // Ya pagado, la página sigue al tanto hasta que el negocio lo marque entregado.
  const waiting = paid && order.number > 0 && !order.delivered;
  if (!pending && !waiting) { clearInterval(poll); }
}

async function refresh() {
  const was = order.status;
  const wasReady = Boolean(order.ready);
  try { order = await call(`/orders/${encodeURIComponent(order.id)}`); } catch (e) { /* se reintenta */ }
  if (was !== 'PAID' && order.status === 'PAID') { await loadCard(); }
  // El aviso de «listo» también se siente: el teléfono puede estar en la mesa o en la bolsa.
  if (!wasReady && order.ready && !order.delivered && navigator.vibrate) { navigator.vibrate([220, 120, 220]); }
  renderOrder();
}

$('stPay').addEventListener('click', async () => {
  $('stPay').disabled = true;
  try {
    const t = totals();
    const phone = window.matchMedia('(pointer: coarse)').matches;
    const name = $('stName').value.trim();
    remember(NAME_KEY, name);
    // La tarjeta de sellos se saca hasta la primera compra de un producto, no al abrir la página.
    if (store.loyalty && cart.size > 0 && !card) {
      try {
        card = await call('/cards', { method: 'POST' });
        remember(CARD_KEY, card.token);
      } catch (e) { card = null; } // sin tarjeta también se puede pagar
    }
    order = await call('/orders', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        items: [...cart].map(([id, quantity]) => ({ id, quantity })),
        customCentavos: t.custom, note: $('stNote').value.trim(), tipPercent: tip,
        name, seller, card: card ? card.token : null,
        place, comment: $('stComment').value.trim(),
        // En un teléfono no se puede escanear la propia pantalla: se abre la página de pago.
        mode: store.payLinks && phone ? 'link' : 'qr'
      })
    });
    $('stPick').hidden = true;
    $('stOrder').hidden = false;
    renderOrder();
    clearInterval(poll);
    poll = setInterval(refresh, 2500);
    $('stOrder').scrollIntoView({ block: 'start' });
  } catch (e) {
    toast(e.message);
    render();
  }
});

$('stSimulate').addEventListener('click', async () => {
  $('stSimulate').disabled = true;
  try {
    order = await call(`/orders/${encodeURIComponent(order.id)}/simulate-payment`, { method: 'POST' });
    await loadCard();
  } catch (e) { toast(e.message); }
  $('stSimulate').disabled = false;
  renderOrder();
});

$('stReceipt').addEventListener('click', async () => {
  $('stReceipt').disabled = true;
  await saveReceipt(() => call(`/orders/${encodeURIComponent(order.id)}/receipt`), toast);
  $('stReceipt').disabled = false;
});

$('stAgain').addEventListener('click', async () => {
  clearInterval(poll);
  // Lo que se acaba de vender ya no está: el menú se vuelve a pedir.
  try { store = await call(seller ? `?v=${encodeURIComponent(seller)}` : ''); } catch (e) { /* se queda el anterior */ }
  for (const [id, qty] of [...cart]) {
    const p = store.products.find((x) => x.id === id);
    const max = p ? room(p) : 0;
    if (max <= 0) { cart.delete(id); } else if (qty > max) { cart.set(id, max); }
  }
  if (order && order.status === 'PAID') {
    cart.clear();
    $('stCustom').value = '';
    $('stNote').value = '';
    $('stComment').value = '';
    tip = 0;
  }
  order = null;
  document.title = 'Paga aquí · SaySo';
  $('stOrder').hidden = true;
  $('stPick').hidden = false;
  render();
  renderStamps();
});

// ------------------------------------------------------------------ arranque
(async () => {
  try {
    if (!token) { throw new Error('A este link le falta la clave de la tienda. Pide que te lo compartan de nuevo.'); }
    store = await call(seller ? `?v=${encodeURIComponent(seller)}` : '');
    await loadCard();
    const where = [place, store.seller ? `Te atiende ${store.seller}` : ''].filter(Boolean).join(' · ');
    $('stSeller').hidden = !where;
    $('stSeller').textContent = where;
    $('stName').value = recall(NAME_KEY);
    $('stDemo').hidden = !store.demo;
    // El código de un producto abre la tienda con ese producto ya elegido; se pueden agregar más.
    const preset = params.get('p');
    if (preset && store.products.some((p) => p.id === preset && room(p) > 0)) { cart.set(preset, 1); }
    $('stLoading').hidden = true;
    $('stPick').hidden = false;
    $('stSayForm').hidden = store.products.length === 0;
    $('stMic').hidden = !canListen;
    render();
    renderStamps();
  } catch (e) {
    $('stLoading').hidden = true;
    $('stMissing').hidden = false;
    $('stMissing').textContent = e.message;
  }
})();
