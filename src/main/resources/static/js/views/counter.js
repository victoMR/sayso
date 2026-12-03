// Modo mostrador: la app se queda a la vista en el negocio y anuncia cada pago en voz alta, con un
// timbre. Pensado para quien no puede mirar el teléfono mientras atiende, o no ve la pantalla.

import { $ } from '../ui.js';
import { api } from '../api.js';
import { speak, isMuted } from '../speech.js';

const EVERY_MS = 4000;

/** Dos notas cortas. Sin archivos de audio: se generan aquí. Respeta el silencio de la app. */
function chime() {
  if (isMuted()) { return; }
  const Ctx = window.AudioContext || window.webkitAudioContext;
  if (!Ctx) { return; }
  try {
    const ctx = new Ctx();
    [[880, 0], [1318.5, 0.16]].forEach(([freq, at]) => {
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = 'sine';
      osc.frequency.value = freq;
      gain.gain.setValueAtTime(0.0001, ctx.currentTime + at);
      gain.gain.exponentialRampToValueAtTime(0.35, ctx.currentTime + at + 0.02);
      gain.gain.exponentialRampToValueAtTime(0.0001, ctx.currentTime + at + 0.5);
      osc.connect(gain).connect(ctx.destination);
      osc.start(ctx.currentTime + at);
      osc.stop(ctx.currentTime + at + 0.55);
    });
    setTimeout(() => ctx.close(), 1200);
  } catch (e) { /* sin audio: queda la voz y la pantalla */ }
}

/**
 * @param {{session:()=>string, onOther:(insight)=>void, onPaid:()=>void}} deps
 *        onOther recibe los avisos que no son pagos, para que no se pierdan; onPaid, cada pago anunciado.
 */
export function createCounter({ session, onOther, onPaid }) {
  let timer = 0;
  let lock = null;
  let seen = 0;
  let busy = false;

  async function totals() {
    try {
      const t = await api.counter(session());
      $('ctToday').textContent = t.salesCount === 0
        ? 'Hoy todavía no hay ventas'
        : `Hoy: ${t.salesCount} ${t.salesCount === 1 ? 'venta' : 'ventas'} · ${t.totalDisplay}`;
      $('ctPending').textContent = t.pendingCount === 0
        ? 'Ningún cobro esperando pago'
        : `${t.pendingCount} ${t.pendingCount === 1 ? 'cobro espera' : 'cobros esperan'} pago · ${t.pendingDisplay}`;
    } catch (e) { /* se reintenta en la siguiente vuelta */ }
  }

  async function tick() {
    if (busy) { return; }
    busy = true;
    try {
      const insight = await api.insight(session());
      if (insight && insight.kind === 'PAYMENT_RECEIVED') {
        seen += 1;
        $('ctLast').textContent = insight.text;
        $('ctCount').textContent = seen === 1 ? '1 pago anunciado' : `${seen} pagos anunciados`;
        $('counter').classList.remove('flash');
        void $('counter').offsetWidth; // reinicia la animación
        $('counter').classList.add('flash');
        chime();
        onPaid();
        await totals();
        await speak(insight.text);
      } else if (insight) {
        onOther(insight);
      } else {
        await totals();
      }
    } catch (e) {
      $('ctPending').textContent = 'Sin conexión con el servidor. Reintentando…';
    } finally {
      busy = false;
    }
  }

  async function keepAwake() {
    try { lock = navigator.wakeLock ? await navigator.wakeLock.request('screen') : null; }
    catch (e) { lock = null; }
    $('ctAwake').textContent = lock
      ? 'La pantalla se queda encendida y cada pago se anuncia en voz alta.'
      : 'Cada pago se anuncia en voz alta. Este navegador no puede mantener la pantalla encendida: ajusta el bloqueo del teléfono.';
  }

  function open() {
    seen = 0;
    $('ctLast').textContent = 'Esperando pagos…';
    $('ctCount').textContent = '';
    $('ctMuted').hidden = !isMuted();
    $('counter').hidden = false;
    $('counterClose').focus();
    keepAwake();
    totals();
    clearInterval(timer);
    timer = setInterval(tick, EVERY_MS);
  }

  function close() {
    clearInterval(timer);
    timer = 0;
    if (lock) { lock.release().catch(() => {}); lock = null; }
    $('counter').hidden = true;
    $('counterOpen').focus();
  }

  $('counterOpen').addEventListener('click', open);
  $('counterClose').addEventListener('click', close);
  document.addEventListener('keydown', (e) => { if (e.key === 'Escape' && timer) { close(); } });
  // El sistema suelta el bloqueo de pantalla al cambiar de pestaña: se vuelve a pedir al regresar.
  document.addEventListener('visibilitychange', () => {
    if (timer && document.visibilityState === 'visible') { keepAwake(); }
  });

  return { isOpen: () => Boolean(timer) };
}
