// La pantalla del vendedor: sus ventas de hoy, al momento. Se entra con una clave propia (distinta de
// la de su código). Aquí no se genera ningún cobro ni se ve el saldo del negocio: solo lo que se pagó
// por su código, y marcar como entregados sus propios pedidos.

const $ = (id) => document.getElementById(id);
const key = new URLSearchParams(location.search).get('s') || '';
const base = `/api/seller/${encodeURIComponent(key)}`;

let desk = null;
let seen = '';
let known = null;   // ventas pagadas ya vistas; null hasta la primera vuelta, para no avisar de lo viejo
let fresh = null;   // la venta recién pagada que se destaca
let freshTimer = 0;

async function call(path, options) {
  let res;
  try { res = await fetch(base + path, options); }
  catch (e) { throw new Error('No hay conexión. Revisa tu internet.'); }
  let body = null;
  try { body = await res.json(); } catch (e) { /* sin cuerpo */ }
  if (!res.ok) {
    const error = new Error(body && body.error ? body.error : 'No se pudo completar. Inténtalo de nuevo.');
    error.status = res.status;
    throw error;
  }
  return body;
}

let toastTimer = 0;
function toast(text) {
  $('toast').textContent = text;
  $('toast').hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { $('toast').hidden = true; }, 4000);
}

const who = (sale) => [sale.place, sale.name].filter(Boolean).join(' · ');

function row(sale) {
  const paid = sale.status === 'PAID';
  const li = document.createElement('li');
  li.className = 'queue-row' + (paid ? '' : ' waiting') + (fresh === sale.id ? ' fresh' : '');
  const number = document.createElement('span');
  number.className = 'queue-number';
  number.textContent = sale.number;
  number.setAttribute('aria-label', `Pedido ${sale.number}`);
  const text = document.createElement('div');
  text.className = 'queue-text';
  const name = document.createElement('b');
  name.textContent = who(sale) || 'Sin nombre';
  const what = document.createElement('span');
  what.textContent = sale.concept;
  text.append(name, what);
  if (sale.note) {
    const note = document.createElement('em');
    note.className = 'queue-note';
    note.textContent = sale.note;
    text.append(note);
  }
  const when = document.createElement('small');
  when.textContent = `${sale.amountDisplay} · ${sale.time}`;
  text.append(when);
  li.append(number, text);
  if (paid && !sale.delivered) {
    const done = document.createElement('button');
    done.type = 'button';
    done.className = 'btn btn-primary btn-sm';
    done.dataset.done = sale.id;
    done.textContent = 'Entregado';
    done.setAttribute('aria-label', `Marcar entregado el pedido ${sale.number}${sale.name ? ` de ${sale.name}` : ''}`);
    li.append(done);
  } else {
    const chip = document.createElement('span');
    chip.className = paid ? 'chip chip-ok' : 'chip chip-wait';
    chip.textContent = paid ? 'Entregado' : 'Sin pagar';
    li.append(chip);
  }
  return li;
}

function render() {
  $('vdDemo').hidden = !desk.demo;
  $('vdName').textContent = desk.name;
  document.title = `Ventas de ${desk.name} · SaySo`;
  $('vdClosed').hidden = desk.open;
  $('vdTotal').textContent = desk.todayDisplay;
  $('vdCount').textContent = desk.todayCount === 0 ? 'Hoy: sin ventas'
    : `en ${desk.todayCount} ${desk.todayCount === 1 ? 'venta pagada' : 'ventas pagadas'}`;
  $('vdSales').replaceChildren(...desk.sales.map(row));
  $('vdEmpty').hidden = desk.sales.length > 0;
  $('vdNote').textContent = desk.reachable ? ''
    : 'Este código solo abre en este equipo. Con la app publicada, lo abre cualquier teléfono.';
  const sale = desk.sales.find((s) => s.id === fresh);
  $('vdNews').hidden = !sale;
  if (sale) {
    $('vdNewsAmount').textContent = sale.amountDisplay;
    $('vdNewsWho').textContent = [who(sale), `pedido ${sale.number}`, sale.concept].filter(Boolean).join(' · ');
  }
}

function apply(next) {
  const paid = next.sales.filter((s) => s.status === 'PAID');
  const news = known === null ? [] : paid.filter((s) => !known.has(s.id));
  known = new Set(paid.map((s) => s.id));
  if (news.length > 0) {
    // La lista viene con lo más nuevo primero.
    fresh = news[0].id;
    clearTimeout(freshTimer);
    freshTimer = setTimeout(() => { fresh = null; seen = ''; render(); }, 30000);
    if (navigator.vibrate) { navigator.vibrate([200, 100, 200]); }
  }
  const signature = JSON.stringify(next) + fresh;
  if (signature === seen) { return; }
  seen = signature;
  desk = next;
  render();
}

async function tick() {
  try { apply(await call('')); }
  catch (e) {
    // Si el negocio dio de baja al vendedor, la pantalla deja de mostrar sus ventas.
    if (e.status === 404) { location.reload(); }
  }
}

$('vdSales').addEventListener('click', async (e) => {
  const done = e.target.closest('[data-done]');
  if (!done) { return; }
  done.disabled = true;
  try { apply(await call(`/orders/${encodeURIComponent(done.dataset.done)}/delivered`, { method: 'POST' })); }
  catch (err) { toast(err.message); done.disabled = false; }
});

(async () => {
  try {
    if (!key) { throw new Error('A este link le falta la clave. Pide al negocio que te lo mande de nuevo.'); }
    apply(await call(''));
    $('vdQr').src = `${base}/qr.png`;
    $('vdLoading').hidden = true;
    $('vdMain').hidden = false;
    setInterval(() => { if (!document.hidden) { tick(); } }, 3000);
    // Al volver a la pantalla (el teléfono estaba bloqueado) se pone al día de inmediato.
    document.addEventListener('visibilitychange', () => { if (!document.hidden) { tick(); } });
  } catch (e) {
    $('vdLoading').hidden = true;
    $('vdMissing').hidden = false;
    $('vdMissing').textContent = e.message;
  }
})();
