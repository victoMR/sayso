// La barra del negocio: los pedidos de la tienda que ya se pagaron y falta entregar, y las ventas en una
// hoja de cálculo. Un pedido aparece aquí solo cuando la pasarela dice que se pagó.

import { $ } from '../ui.js';
import { api } from '../api.js';

/** @param {{session:()=>string, onError:(msg)=>void}} deps */
export function createDesk({ session, onError }) {
  let orders = [];
  let seen = '';
  let known = null; // ids ya vistos; null hasta la primera vuelta, para no avisar de lo que ya estaba

  function row(order) {
    const li = document.createElement('li');
    li.className = 'queue-row';
    const number = document.createElement('span');
    number.className = 'queue-number';
    number.textContent = order.number;
    number.setAttribute('aria-label', `Pedido ${order.number}`);
    const text = document.createElement('div');
    text.className = 'queue-text';
    const who = document.createElement('b');
    who.textContent = [order.place, order.name].filter(Boolean).join(' · ') || 'Sin nombre';
    const what = document.createElement('span');
    what.textContent = order.concept;
    text.append(who, what);
    if (order.note) {
      const note = document.createElement('em');
      note.className = 'queue-note';
      note.textContent = order.note;
      text.append(note);
    }
    const when = document.createElement('small');
    when.textContent = `${order.amountDisplay} pagado · `
      + (order.minutes < 1 ? 'ahora' : order.minutes < 60 ? `hace ${order.minutes} min`
        : `hace ${Math.floor(order.minutes / 60)} h`)
      + (order.ready ? ' · ya le avisaste' : '');
    text.append(when);
    const whose = `el pedido ${order.number}${order.name ? ` de ${order.name}` : ''}`;
    const actions = document.createElement('div');
    actions.className = 'queue-actions';
    if (!order.ready) {
      // «Listo» le avisa al cliente en su pantalla; el pedido sigue en la fila hasta entregarlo.
      const ready = document.createElement('button');
      ready.type = 'button';
      ready.className = 'btn btn-primary btn-sm';
      ready.dataset.ready = order.id;
      ready.textContent = 'Listo';
      ready.setAttribute('aria-label', `Avisar que ya está listo ${whose}`);
      actions.append(ready);
    }
    const done = document.createElement('button');
    done.type = 'button';
    done.className = `btn ${order.ready ? 'btn-primary' : 'btn-ghost'} btn-sm`;
    done.dataset.done = order.id;
    done.textContent = 'Entregado';
    done.setAttribute('aria-label', `Marcar entregado ${whose}`);
    actions.append(done);
    li.append(number, text, actions);
    return li;
  }

  function render() {
    $('queue').hidden = orders.length === 0;
    $('queueCount').textContent = orders.length === 1 ? '1 pagado' : `${orders.length} pagados`;
    $('queueList').replaceChildren(...orders.map(row));
  }

  function apply(next) {
    const fresh = known === null ? [] : next.filter((o) => !known.has(o.id));
    known = new Set(next.map((o) => o.id));
    if (fresh.length > 0) {
      const o = fresh[fresh.length - 1];
      onError(`Pedido nuevo: el ${o.number}${o.name ? `, de ${o.name}` : ''}. ${o.concept}.`);
    }
    const signature = JSON.stringify(next);
    if (signature === seen) { return; }
    seen = signature;
    orders = next;
    render();
  }

  async function refresh() {
    const sid = session();
    if (!sid) { return; }
    $('salesToday').href = `/api/sessions/${sid}/sales.csv?period=today`;
    $('salesMonth').href = `/api/sessions/${sid}/sales.csv?period=month`;
    try { apply(await api.orders(sid)); } catch (e) { /* se reintenta en la siguiente vuelta */ }
  }

  $('queueList').addEventListener('click', async (e) => {
    const ready = e.target.closest('[data-ready]');
    const done = e.target.closest('[data-done]');
    const button = ready || done;
    if (!button) { return; }
    button.disabled = true;
    try {
      if (ready) {
        const order = orders.find((o) => o.id === ready.dataset.ready);
        apply(await api.orderReady(session(), ready.dataset.ready));
        onError(`Le avisé en su pantalla que pase por el pedido ${order ? order.number : ''}.`);
      } else {
        apply(await api.delivered(session(), done.dataset.done));
      }
    } catch (err) { onError(err.message); button.disabled = false; }
  });

  // Con la app abierta, un pedido recién pagado aparece solo.
  setInterval(() => { if (session() && !document.hidden) { refresh(); } }, 5000);

  return { refresh };
}
