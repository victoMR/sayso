// Ventas en efectivo: se anotan para que el corte y la hoja de ventas tengan todo el día. No generan
// ningún cobro ni mueven dinero. Un aviso deja deshacer la última por unos segundos.

import { $ } from '../ui.js';
import { api } from '../api.js';

/** @param {{session:()=>string, onError:(msg)=>void}} deps */
export function createCash({ session, onError }) {
  let last = null; // la venta que todavía se puede deshacer
  let timer = 0;

  function hide() {
    clearTimeout(timer);
    last = null;
    $('cashBar').hidden = true;
  }

  function show(text, saleId) {
    $('toast').hidden = true;
    $('cashText').textContent = text;
    $('cashUndo').hidden = !saleId;
    $('cashBar').hidden = false;
    last = saleId;
    clearTimeout(timer);
    timer = setTimeout(hide, saleId ? 9000 : 4000);
  }

  const today = (r) => (r.todayCount === 0 ? 'Hoy no llevas ventas en efectivo.'
    : `Hoy llevas ${r.todayDisplay} en efectivo, en ${r.todayCount} ${r.todayCount === 1 ? 'venta' : 'ventas'}.`);

  /**
   * Anota una venta: un monto suelto ({amountCentavos, concept}) o productos del catálogo ({items}).
   * @returns {Promise<boolean>} si quedó anotada
   */
  async function add(sale) {
    try {
      const r = await api.addCash(session(), sale);
      show(`Anotado: ${r.amountDisplay} en efectivo${r.concept ? ` · ${r.concept}` : ''}. ${today(r)}`, r.id);
      return true;
    } catch (e) {
      onError(e.message);
      return false;
    }
  }

  $('cashUndo').addEventListener('click', async () => {
    const saleId = last;
    if (!saleId) { return; }
    $('cashUndo').disabled = true;
    try {
      const r = await api.removeCash(session(), saleId);
      show(`Borré la venta de ${r.amountDisplay}. ${today(r)}`, null);
    } catch (e) {
      hide();
      onError(e.message);
    } finally {
      $('cashUndo').disabled = false;
    }
  });

  return { add };
}
