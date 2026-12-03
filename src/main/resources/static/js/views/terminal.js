// Modo Cobrar: la app funciona como terminal punto de venta.
// Teclado estilo terminal (los dígitos entran por la derecha, en centavos) y ticket del cobro.

import { $ } from '../ui.js';
import { api } from '../api.js';
import { money, secondsUntil, clock } from '../format.js';

const STATUS = {
  PENDING:   { label: 'Esperando pago', cls: 'chip chip-wait' },
  PAID:      { label: 'Pagado',         cls: 'chip chip-ok' },
  EXPIRED:   { label: 'Vencido',        cls: 'chip chip-bad' },
  CANCELLED: { label: 'Cancelado',      cls: 'chip chip-bad' }
};
const MAX_DIGITS = 9;

/**
 * @param {{session:()=>string, demoPayments:()=>boolean, realCharges:()=>boolean, onPaid:(charge)=>void,
 *          onError:(msg)=>void, onCash:(sale)=>Promise<boolean>}} deps
 */
export function createTerminal({ session, demoPayments, realCharges, onPaid, onError, onCash }) {
  let digits = '';
  let charge = null;
  let poll = 0;

  const cents = () => Number(digits || '0');

  function renderAmount() {
    $('posAmount').textContent = money(cents());
    $('posAmount').classList.toggle('empty', cents() === 0);
    $('posCharge').disabled = cents() === 0;
    $('posCash').disabled = cents() === 0;
  }

  function press(key) {
    if (key === 'back') { digits = digits.slice(0, -1); }
    else if (digits.length + key.length <= MAX_DIGITS) { digits = (digits + key).replace(/^0+/, ''); }
    renderAmount();
  }

  /** Cuenta dividida a la que todavía le faltan pagos y no ha vencido. */
  const splitOpen = (c) => Boolean(c && c.split && c.status === 'PAID'
    && c.split.paid < c.split.people && secondsUntil(c.expiresAt) > 0);
  /** Todavía se puede pagar: el código sigue a la vista y se sigue consultando. */
  const payable = (c) => Boolean(c) && (c.status === 'PENDING' || splitOpen(c));

  function renderSplit() {
    const split = charge.split;
    $('tkSplit').hidden = !split;
    if (!split) { return; }
    const marks = [];
    for (let i = 0; i < split.people; i++) {
      const mark = document.createElement('i');
      if (i < split.paid) { mark.className = 'done'; }
      marks.push(mark);
    }
    $('tkSplitMarks').replaceChildren(...marks);
    $('tkSplitCount').textContent = split.paid === split.people
      ? `Pagaron las ${split.people} personas`
      : `${split.paid} de ${split.people} ${split.paid === 1 ? 'pagó' : 'pagaron'}`;
    $('tkSplitTotal').textContent = `Cuenta de ${split.totalDisplay} · ${charge.amountDisplay} por persona`;
  }

  function renderLink(real) {
    const hasUrl = Boolean(charge.url);
    $('tkLinkText').textContent = hasUrl
      ? charge.url
      : (real ? 'El link de pago no está disponible. Genera un cobro nuevo.'
        : 'Demostración: aquí saldría el link de pago. No se generó ninguno.');
    $('tkLinkActions').hidden = !hasUrl;
    $('tkShare').hidden = !(hasUrl && navigator.share);
  }

  function renderTicket() {
    const pending = payable(charge);
    const settled = charge.status === 'PAID' && !pending;
    // A una cuenta dividida con pagos pendientes no se le dice «Pagado»: sigue esperando.
    const st = (charge.status === 'PAID' && pending ? STATUS.PENDING : STATUS[charge.status])
      || { label: charge.status, cls: 'chip' };
    $('tkStatus').textContent = st.label;
    $('tkStatus').className = st.cls;
    $('tkAmount').textContent = charge.amountDisplay;
    $('tkConcept').textContent = charge.concept || '';
    $('ticket').classList.toggle('paid', settled);
    renderSplit();
    const real = realCharges();
    const push = charge.channel === 'PUSH';
    const link = charge.channel === 'LINK';
    // El código solo se muestra mientras se puede pagar: uno de CoDi admite más de un pago hasta que vence.
    $('tkCode').hidden = push || link || !pending;
    $('tkPush').hidden = !push;
    $('tkLink').hidden = !(link && pending);
    if (link) { renderLink(real); }
    if (push) {
      $('tkPush').textContent = real
        ? `Solicitud de cobro enviada al celular terminado en ${charge.phoneTail}. Quien paga la aprueba en la app de su banco.`
        : `Demostración: aquí se enviaría la solicitud al celular terminado en ${charge.phoneTail}. No se envió nada.`;
    } else if (pending && !link) {
      $('tkCodeLabel').textContent = real
        ? 'Código QR de CoDi · se paga desde la app del banco'
        : 'Código de demostración · no es un QR de CoDi';
      const src = `/api/sessions/${session()}/charges/${encodeURIComponent(charge.id)}/qr.png`;
      const img = $('tkQr');
      if (img.dataset.charge !== charge.id) {
        img.dataset.charge = charge.id;
        img.src = src;
        img.alt = real ? `Código QR de CoDi para cobrar ${charge.amountDisplay}` : 'Código de demostración';
      }
      img.hidden = false;
      $('tkPayload').hidden = real;
      $('tkPayload').textContent = real ? '' : charge.payload;
    }
    $('tkSimulate').hidden = !(pending && demoPayments());
    $('tkReceipt').hidden = charge.status !== 'PAID';
    if (pending) {
      $('tkExpires').textContent = `Vence en ${clock(secondsUntil(charge.expiresAt))}`;
    } else if (settled) {
      $('tkExpires').textContent = real
        ? 'Pago recibido por CoDi. El dinero llega a tu cuenta bancaria.'
        : 'El dinero ya está en tu saldo.';
    } else {
      $('tkExpires').textContent = 'Genera un cobro nuevo si el cliente aún quiere pagar.';
    }
  }

  function update(next) {
    const same = Boolean(charge) && charge.id === next.id;
    const wasPaid = same && charge.status === 'PAID';
    const paidBefore = same && charge.split ? charge.split.paid : 0;
    charge = next;
    renderTicket();
    if (!payable(charge)) { clearInterval(poll); }
    // En una cuenta dividida se avisa cada pago, no solo el primero.
    const anotherPaid = same && Boolean(charge.split) && charge.split.paid > paidBefore;
    if (charge.status === 'PAID' && (!wasPaid || anotherPaid)) { onPaid(charge); }
  }

  async function refresh() {
    try {
      update(await api.getCharge(session(), charge.id));
    } catch (e) {
      clearInterval(poll);
      onError(e.message);
    }
  }

  /** Muestra un cobro (creado aquí o por voz) y empieza a vigilar su estado. */
  function show(next) {
    charge = null;
    $('entry').hidden = true;
    $('billCodes').hidden = true;
    $('ticket').hidden = false;
    update(next);
    clearInterval(poll);
    if (payable(next)) { poll = setInterval(refresh, 2500); }
  }

  function reset() {
    clearInterval(poll);
    charge = null;
    digits = '';
    $('posConcept').value = '';
    $('ticket').hidden = true;
    $('entry').hidden = false;
    renderAmount();
  }

  document.querySelector('.keypad').addEventListener('click', (e) => {
    const key = e.target.closest('[data-key]');
    if (key) { press(key.dataset.key); }
  });

  $('posCharge').addEventListener('click', async () => {
    $('posCharge').disabled = true;
    try {
      show(await api.createCharge(session(), cents(), $('posConcept').value.trim()));
    } catch (e) {
      onError(e.message);
      renderAmount();
    }
  });

  // Efectivo: el mismo monto, pero solo se anota para el corte. No sale ningún código.
  $('posCash').addEventListener('click', async () => {
    $('posCash').disabled = true;
    if (await onCash({ amountCentavos: cents(), concept: $('posConcept').value.trim() })) {
      digits = '';
      $('posConcept').value = '';
    }
    renderAmount();
  });

  $('tkSimulate').addEventListener('click', async () => {
    $('tkSimulate').disabled = true;
    try { update(await api.simulatePayment(session(), charge.id)); }
    catch (e) { onError(e.message); }
    finally { $('tkSimulate').disabled = false; }
  });

  $('tkCopy').addEventListener('click', async () => {
    if (!charge || !charge.url) { return; }
    try {
      await navigator.clipboard.writeText(charge.url);
      onError('Link copiado.');
    } catch (e) {
      onError('No se pudo copiar. Mantén presionado el link para copiarlo.');
    }
  });

  $('tkShare').addEventListener('click', async () => {
    if (!charge || !charge.url || !navigator.share) { return; }
    const what = charge.concept ? ` por ${charge.concept}` : '';
    try {
      await navigator.share({ title: 'Link de cobro', text: `Cobro de ${charge.amountDisplay}${what}`, url: charge.url });
    } catch (e) { /* la persona cerró la hoja de compartir */ }
  });

  // Comprobante: lo redacta el servidor (solo de cobros pagados) y aquí se comparte o se copia.
  $('tkReceipt').addEventListener('click', async () => {
    if (!charge) { return; }
    $('tkReceipt').disabled = true;
    try {
      const receipt = await api.receipt(session(), charge.id);
      if (navigator.share) {
        try { await navigator.share({ title: 'Comprobante de pago', text: receipt.text }); return; }
        catch (e) { if (e.name === 'AbortError') { return; } /* si no se pudo compartir, se copia */ }
      }
      await navigator.clipboard.writeText(receipt.text);
      onError('Comprobante copiado. Pégalo en un mensaje para tu cliente.');
    } catch (e) {
      onError(e.message || 'No se pudo generar el comprobante.');
    } finally {
      $('tkReceipt').disabled = false;
    }
  });

  $('tkNew').addEventListener('click', reset);

  /** Teclado físico: útil en una laptop que funciona como caja. */
  function onKey(e) {
    if (!$('entry').hidden && !$('posForm').hidden && document.activeElement === document.body) {
      if (/^\d$/.test(e.key)) { press(e.key); }
      else if (e.key === 'Backspace') { press('back'); }
      else if (e.key === 'Enter' && cents() > 0) { $('posCharge').click(); }
    }
  }

  renderAmount();
  return { show, reset, onKey };
}
