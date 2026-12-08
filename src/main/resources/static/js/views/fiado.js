// Libreta de fiado: quién le debe cuánto al negocio. Apuntar no mueve dinero; cobrar saca un código
// por todo lo que debe esa persona y, cuando lo paga, su cuenta se cierra sola.

import { $ } from '../ui.js';
import { api } from '../api.js';
import { setNumber, showNumberSkeleton, showSkeleton } from '../skeleton.js';
import { parseCentavos } from '../format.js';

/** @param {{session:()=>string, onCharge:(charge)=>void, onError:(msg)=>void}} deps */
export function createFiado({ session, onCharge, onError }) {
  let book = { totalDisplay: '$0.00', tabs: [] };
  let closing = null; // cuenta que espera el segundo toque para cerrarse
  let paying = null; // cuenta con el renglón de abono abierto
  let closingTimer = 0;
  let seen = '';
  let loaded = false;

  function row(tab) {
    const li = document.createElement('li');
    li.className = 'bill-part-row';
    const who = document.createElement('b');
    who.textContent = tab.name;
    const owes = document.createElement('span');
    owes.className = 'bill-part-amount';
    owes.textContent = tab.balanceDisplay + (tab.charging ? ' · su cobro espera pago' : '');
    const actions = document.createElement('div');
    actions.className = 'row-actions';
    const charge = document.createElement('button');
    charge.type = 'button';
    charge.className = 'btn btn-primary btn-sm';
    charge.dataset.charge = tab.id;
    charge.textContent = tab.charging ? 'Ver cobro' : 'Cobrar';
    charge.setAttribute('aria-label', `Cobrar ${tab.balanceDisplay} a ${tab.name}`);
    const clear = document.createElement('button');
    clear.type = 'button';
    clear.className = 'btn btn-ghost btn-sm';
    clear.dataset.clear = tab.id;
    clear.textContent = closing === tab.id ? '¿Cerrar su cuenta?' : 'Ya pagó';
    clear.setAttribute('aria-label', closing === tab.id ? `Confirmar: cerrar la cuenta de ${tab.name}`
      : `${tab.name} ya pagó por fuera`);
    const part = document.createElement('button');
    part.type = 'button';
    part.className = 'btn btn-ghost btn-sm';
    part.dataset.part = tab.id;
    part.textContent = 'Abono';
    part.setAttribute('aria-expanded', String(paying === tab.id));
    part.setAttribute('aria-label', `Abono a la cuenta de ${tab.name}`);
    const share = document.createElement('button');
    share.type = 'button';
    share.className = 'btn btn-ghost btn-sm';
    share.dataset.share = tab.id;
    share.textContent = 'Mandar su cuenta';
    share.setAttribute('aria-label', `Mandarle a ${tab.name} el link de su cuenta`);
    actions.append(charge, part, share, clear);
    li.append(who, owes, actions);
    if (paying === tab.id) {
      const form = document.createElement('form');
      form.className = 'fiado-part';
      form.dataset.partForm = tab.id;
      const input = document.createElement('input');
      input.className = 'field';
      input.type = 'text';
      input.inputMode = 'decimal';
      input.autocomplete = 'off';
      input.placeholder = '¿Cuánto abona?';
      input.setAttribute('aria-label', `Cuánto abona ${tab.name}, en pesos`);
      const code = document.createElement('button');
      code.type = 'submit';
      code.className = 'btn btn-primary btn-sm';
      code.textContent = 'Cobrar abono';
      const cash = document.createElement('button');
      cash.type = 'button';
      cash.className = 'btn btn-ghost btn-sm';
      cash.dataset.cash = tab.id;
      cash.textContent = 'Lo dio en efectivo';
      form.append(input, code, cash);
      li.append(form);
    }
    return li;
  }

  function render() {
    setNumber($('fiadoTotal'), book.totalDisplay);
    $('fiadoList').replaceChildren(...book.tabs.map(row));
    $('fiadoEmpty').hidden = book.tabs.length > 0;
  }

  function apply(next) {
    const signature = JSON.stringify(next);
    if (signature === seen) { return; }
    seen = signature;
    book = next;
    render();
  }

  async function refresh() {
    if (!session()) { return; }
    const sk = loaded ? null : showSkeleton($('fiadoList'), { rows: 2 });
    if (!loaded) { showNumberSkeleton($('fiadoTotal'), '$000.00'); }
    loaded = true;
    try { apply(await api.tabs(session())); } catch (e) { /* se reintenta en la siguiente vuelta */ }
    if (sk) { sk.done(); }
    if ($('fiadoTotal').classList.contains('sk-num')) { setNumber($('fiadoTotal'), book.totalDisplay); }
  }

  $('fiadoForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const name = $('fiadoName').value.trim();
    const amount = parseCentavos($('fiadoAmount').value);
    if (!name) { onError('Escribe a quién se lo apuntas.'); $('fiadoName').focus(); return; }
    if (!amount) { onError('Escribe cuánto le apuntas, en pesos.'); $('fiadoAmount').focus(); return; }
    try {
      apply(await api.addTab(session(), name, amount));
      $('fiadoName').value = '';
      $('fiadoAmount').value = '';
      $('fiadoName').focus();
    } catch (err) { onError(err.message); }
  });

  /** El monto del renglón de abono, o null (y avisa) si no sirve. */
  function partAmount(id) {
    const form = $('fiadoList').querySelector(`[data-part-form="${id}"]`);
    const input = form && form.querySelector('input');
    const amount = input ? parseCentavos(input.value) : null;
    const tab = book.tabs.find((t) => t.id === id);
    if (!amount) { onError('Escribe cuánto abona, en pesos.'); if (input) { input.focus(); } return null; }
    if (tab && amount > tab.balanceCentavos) {
      onError(`${tab.name} solo te debe ${tab.balanceDisplay}.`);
      input.focus();
      return null;
    }
    return amount;
  }

  $('fiadoList').addEventListener('submit', async (e) => {
    const form = e.target.closest('[data-part-form]');
    if (!form) { return; }
    e.preventDefault();
    const id = form.dataset.partForm;
    const amount = partAmount(id);
    if (!amount) { return; }
    try {
      const charge = await api.tabCharge(session(), id, amount);
      paying = null;
      seen = '';
      onCharge(charge);
      refresh();
    } catch (err) { onError(err.message); }
  });

  $('fiadoList').addEventListener('click', async (e) => {
    const charge = e.target.closest('[data-charge]');
    const clear = e.target.closest('[data-clear]');
    const part = e.target.closest('[data-part]');
    const cash = e.target.closest('[data-cash]');
    const share = e.target.closest('[data-share]');
    try {
      if (share) {
        // Su cuenta por link: la persona ve cuánto debe y la paga o abona. La manda el negocio, una por una.
        share.disabled = true;
        const link = await api.shareTab(session(), share.dataset.share);
        share.disabled = false;
        const warn = link.reachable ? '' : ' Ojo: ese link solo abre en este equipo hasta que publiques la app.';
        if (navigator.share) {
          try { await navigator.share({ text: link.text, url: link.url }); if (warn) { onError(warn.trim()); } return; }
          catch (err) { if (err.name === 'AbortError') { return; } /* si no se pudo compartir, se copia */ }
        }
        try {
          await navigator.clipboard.writeText(`${link.text} ${link.url}`);
          onError('Mensaje con su link copiado. Pégalo en su chat.' + warn);
        } catch (err) { onError('No se pudo copiar el link. Inténtalo otra vez.'); }
      } else if (part) {
        paying = paying === part.dataset.part ? null : part.dataset.part;
        render();
        const input = $('fiadoList').querySelector('.fiado-part input');
        if (input) { input.focus(); }
      } else if (cash) {
        const amount = partAmount(cash.dataset.cash);
        if (!amount) { return; }
        const next = await api.tabCash(session(), cash.dataset.cash, amount);
        paying = null;
        seen = '';
        apply(next);
        onError('Abono anotado.');
      } else if (charge) {
        charge.disabled = true;
        onCharge(await api.tabCharge(session(), charge.dataset.charge));
        seen = '';
        refresh();
      } else if (clear) {
        const id = clear.dataset.clear;
        clearTimeout(closingTimer);
        if (closing === id) {
          closing = null;
          apply(await api.clearTab(session(), id));
        } else {
          // Cerrar una cuenta borra la deuda: pide un segundo toque.
          closing = id;
          closingTimer = setTimeout(() => { closing = null; render(); }, 4000);
          render();
          const again = $('fiadoList').querySelector(`[data-clear="${id}"]`);
          if (again) { again.focus(); }
        }
      }
    } catch (err) {
      onError(err.message);
      if (charge) { charge.disabled = false; }
      if (share) { share.disabled = false; }
    }
  });

  // Mientras la libreta está a la vista se pone al día sola: un cobro pagado cierra la cuenta.
  setInterval(() => {
    if ($('fiadoPanel').offsetParent !== null && closing === null && paying === null) { refresh(); }
  }, 5000);

  return { refresh };
}
