// Cooperacha: una meta y un link. Cada quien entra, pone lo que quiera con CoDi y todos ven cuánto
// se lleva juntado. Aquí la abre y la sigue quien recibe el dinero.

import { $ } from '../ui.js';
import { api } from '../api.js';
import { parseCentavos } from '../format.js';
import { showSkeleton } from '../skeleton.js';

/**
 * @param {{session:()=>string, onError:(msg)=>void, deposit?:boolean}} deps
 *        deposit: true para los links de anticipo (monto fijo y quien aparta deja su nombre)
 */
export function createPool({ session, onError, deposit = false }) {
  const ids = deposit
    ? { panel: 'depositPanel', form: 'depositForm', title: 'depositTitle', amount: 'depositAmount', list: 'depositList', empty: 'depositEmpty' }
    : { panel: 'poolPanel', form: 'poolForm', title: 'poolTitle', amount: 'poolGoal', list: 'poolList', empty: 'poolEmpty' };
  let pools = [];
  let loaded = false;
  let closing = null; // cooperacha que espera el segundo toque para cerrarse
  let closingTimer = 0;
  let seen = '';

  const shareText = (pool) => (deposit ? `Aparta ${pool.title} con ${pool.fixedDisplay} de anticipo. Paga con CoDi:`
    : cooperachaText(pool));
  const cooperachaText = (pool) => `Cooperacha para ${pool.title}: `
    + (pool.raisedCentavos > 0 ? `llevamos ${pool.raisedDisplay} de ${pool.goalDisplay}. ` : `la meta es ${pool.goalDisplay}. `)
    + 'Pon lo que quieras con CoDi:';

  function button(label, dataset, primary) {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = `btn ${primary ? 'btn-primary' : 'btn-ghost'} btn-sm`;
    b.textContent = label;
    Object.assign(b.dataset, dataset);
    return b;
  }

  function card(pool) {
    const li = document.createElement('li');
    li.className = 'store-card pool-card';
    const qr = new Image(132, 132);
    qr.src = `/api/sessions/${session()}/pools/${pool.token}/qr.png`;
    qr.alt = deposit ? `Código QR con el link para apartar ${pool.title}`
      : `Código QR con el link de la cooperacha para ${pool.title}`;
    const text = document.createElement('div');
    text.className = 'store-card-text';
    const title = document.createElement('h3');
    title.textContent = pool.title;
    const raised = document.createElement('p');
    raised.className = 'pool-raised';
    const got = document.createElement('b');
    got.textContent = pool.raisedDisplay;
    if (deposit) {
      got.textContent = pool.fixedDisplay;
      raised.append(got, ' de anticipo');
    } else {
      raised.append(got, ` de ${pool.goalDisplay}`);
    }
    const meter = document.createElement('div');
    meter.className = 'bill-meter';
    meter.setAttribute('role', 'img');
    meter.setAttribute('aria-label', `${pool.percent} por ciento de la meta`);
    const bar = document.createElement('span');
    bar.style.width = `${pool.percent}%`;
    meter.append(bar);
    const who = document.createElement('p');
    who.textContent = pool.count === 0 ? 'Todavía nadie aporta. Comparte el link.'
      : `${pool.count} ${pool.count === 1 ? 'aportación' : 'aportaciones'}: `
        + pool.gifts.slice(0, 5).map((g) => `${g.name || 'Alguien'} ${g.amountDisplay}`).join(', ')
        + (pool.count > 5 ? '…' : '.');
    const url = document.createElement('p');
    url.className = 'store-url';
    url.textContent = pool.url;
    if (deposit) {
      who.textContent = pool.count === 0 ? 'Todavía nadie aparta. Comparte el link.'
        : `${pool.count} ${pool.count === 1 ? 'persona apartó' : 'personas apartaron'} · ${pool.raisedDisplay} recibidos`;
      const booked = document.createElement('ul');
      booked.className = 'deposit-booked';
      booked.append(...pool.gifts.slice(0, 12).map((g) => {
        const item = document.createElement('li');
        const name = document.createElement('b');
        name.textContent = g.name || 'Sin nombre';
        item.append(name);
        if (g.note) { item.append(` · ${g.note}`); }
        return item;
      }));
      text.append(title, raised, who, booked, url);
    } else {
      text.append(title, raised, meter, who, url);
    }
    if (!pool.reachable) {
      const note = document.createElement('p');
      note.className = 'fine';
      note.textContent = 'Este link solo abre en este equipo. Con la app publicada, cada quien lo abre en su teléfono.';
      text.append(note);
    }
    const actions = document.createElement('div');
    actions.className = 'store-actions';
    actions.append(button('Copiar link', { copy: pool.token }, true));
    if (navigator.share) { actions.append(button('Compartir', { share: pool.token })); }
    const closeLabel = deposit ? (closing === pool.token ? '¿Cerrarlo? Ya nadie podrá apartar' : 'Cerrar link')
      : (closing === pool.token ? '¿Cerrarla? Ya no recibirá aportaciones' : 'Cerrar cooperacha');
    actions.append(button(closeLabel, { close: pool.token }));
    li.append(qr, text, actions);
    return li;
  }

  function render() {
    $(ids.list).replaceChildren(...pools.map(card));
    $(ids.empty).hidden = pools.length > 0;
  }

  function apply(next) {
    // La misma lista trae cooperachas y anticipos: cada pestaña se queda con los suyos.
    const mine = next.filter((p) => (p.fixedCentavos > 0) === deposit);
    const signature = JSON.stringify(mine);
    if (signature === seen) { return; }
    seen = signature;
    pools = mine;
    render();
  }

  async function refresh() {
    if (!session()) { return; }
    const sk = loaded ? null : showSkeleton($(ids.list), { rows: 2 });
    loaded = true;
    try { apply(await api.pools(session())); } catch (e) { /* se reintenta en la siguiente vuelta */ }
    if (sk) { sk.done(); }
  }

  $(ids.form).addEventListener('submit', async (e) => {
    e.preventDefault();
    const title = $(ids.title).value.trim();
    const goal = parseCentavos($(ids.amount).value);
    if (!title) {
      onError(deposit ? 'Escribe qué se aparta.' : 'Escribe para qué es la cooperacha.');
      $(ids.title).focus();
      return;
    }
    if (!goal) {
      onError(deposit ? 'Escribe de cuánto es el anticipo, en pesos.' : 'Escribe la meta en pesos.');
      $(ids.amount).focus();
      return;
    }
    try {
      await (deposit ? api.openDeposit(session(), title, goal) : api.openPool(session(), title, goal));
      $(ids.title).value = '';
      $(ids.amount).value = '';
      await refresh();
    } catch (err) { onError(err.message); }
  });

  $(ids.list).addEventListener('click', async (e) => {
    const b = e.target.closest('button');
    if (!b) { return; }
    const token = b.dataset.copy || b.dataset.share || b.dataset.close;
    const pool = pools.find((p) => p.token === token);
    if (!pool) { return; }
    try {
      if (b.dataset.copy) {
        await navigator.clipboard.writeText(`${shareText(pool)} ${pool.url}`);
        onError(deposit ? 'Link del anticipo copiado. Mándaselo a tu cliente.' : 'Link de la cooperacha copiado. Pégalo en el grupo.');
      } else if (b.dataset.share) {
        try {
          await navigator.share({ title: deposit ? `Aparta: ${pool.title}` : `Cooperacha: ${pool.title}`,
            text: shareText(pool), url: pool.url });
        }
        catch (err) { /* la persona cerró la hoja de compartir */ }
      } else if (closing === token) {
        clearTimeout(closingTimer);
        closing = null;
        apply(await api.closePool(session(), token));
      } else {
        clearTimeout(closingTimer);
        closing = token;
        closingTimer = setTimeout(() => { closing = null; render(); }, 5000);
        render();
        const again = $(ids.list).querySelector(`[data-close="${token}"]`);
        if (again) { again.focus(); }
      }
    } catch (err) {
      onError(b.dataset.copy ? 'No se pudo copiar. Mantén presionado el link para copiarlo.' : err.message);
    }
  });

  // A la vista, el avance se pone al día solo.
  setInterval(() => { if ($(ids.panel).offsetParent !== null && closing === null) { refresh(); } }, 4000);

  return { refresh };
}
