// Lo que acompaña a la tienda: un código por vendedor (la misma tienda, y cada venta queda a su nombre)
// y la tarjeta de sellos de cliente frecuente.

import { $ } from '../ui.js';
import { api } from '../api.js';
import { showSkeleton } from '../skeleton.js';

/** @param {{session:()=>string, onError:(msg)=>void}} deps */
export function createTeam({ session, onError }) {
  let sellers = [];
  let loaded = false;
  let seen = '';
  let open = null; // vendedor con su código a la vista
  let removing = null; // vendedor que espera el segundo toque para quitarse
  let removingTimer = 0;
  let loyalty = null;
  let goal = 10;

  function button(label, dataset, primary) {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = `btn ${primary ? 'btn-primary' : 'btn-ghost'} btn-sm`;
    b.textContent = label;
    Object.assign(b.dataset, dataset);
    return b;
  }

  function row(seller) {
    const li = document.createElement('li');
    li.className = 'bill-part-row team-row';
    const who = document.createElement('b');
    who.textContent = seller.name;
    const sold = document.createElement('span');
    sold.className = 'bill-part-amount';
    sold.textContent = seller.todayCount === 0 ? 'Hoy: sin ventas'
      : `Hoy: ${seller.todayDisplay} · ${seller.todayCount} ${seller.todayCount === 1 ? 'venta' : 'ventas'}`;
    const actions = document.createElement('div');
    actions.className = 'row-actions';
    const show = button(open === seller.id ? 'Ocultar código' : 'Ver código', { code: seller.id }, true);
    show.setAttribute('aria-expanded', String(open === seller.id));
    actions.append(show, button('Copiar link', { copy: seller.id }), button('Su pantalla', { desk: seller.id }),
      button(removing === seller.id ? `¿Quitar a ${seller.name}?` : 'Quitar', { remove: seller.id }));
    li.append(who, sold, actions);
    if (open === seller.id) {
      const code = document.createElement('div');
      code.className = 'team-code';
      const qr = new Image(132, 132);
      qr.src = `/api/sessions/${session()}/sellers/${encodeURIComponent(seller.id)}/qr.png`;
      qr.alt = `Código QR de la tienda a nombre de ${seller.name}`;
      const note = document.createElement('p');
      note.textContent = `Lo que se pague por este código cuenta como venta de ${seller.name}. `
        + (seller.reachable ? 'Que lo lleve en su teléfono o impreso.'
          : 'Esta dirección solo abre en este equipo: con la app publicada, lo abre cualquier teléfono.');
      const url = document.createElement('p');
      url.className = 'store-url';
      url.textContent = seller.url;
      const text = document.createElement('div');
      // Su pantalla: un link aparte, solo para esa persona. Ahí ve lo que le pagan, sin pedirle captura al cliente.
      const desk = document.createElement('p');
      desk.textContent = `Su pantalla de ventas, solo para ${seller.name}: ahí ve al momento lo que le pagan.`;
      const deskUrl = document.createElement('p');
      deskUrl.className = 'store-url';
      deskUrl.textContent = seller.deskUrl;
      text.append(note, url, desk, deskUrl);
      code.append(qr, text);
      li.append(code);
    }
    return li;
  }

  function renderSellers() {
    $('teamList').replaceChildren(...sellers.map(row));
  }

  function applySellers(next) {
    const signature = JSON.stringify(next);
    if (signature === seen) { return; }
    seen = signature;
    sellers = next;
    if (!sellers.some((s) => s.id === open)) { open = null; }
    renderSellers();
  }

  function renderLoyalty() {
    const on = Boolean(loyalty && loyalty.active);
    $('loyaltyGoal').textContent = goal;
    $('loyaltyLead').textContent = on
      ? `Activa: ${loyalty.goal} sellos = ${loyalty.reward}. `
        + `${loyalty.cards} ${loyalty.cards === 1 ? 'tarjeta' : 'tarjetas'} · `
        + `${loyalty.redeemed} ${loyalty.redeemed === 1 ? 'premio canjeado' : 'premios canjeados'}.`
      : 'Cada compra pagada en tu tienda suma un sello en el teléfono del cliente. Al juntarlos, canjea su '
        + 'premio frente a ti. No se le pide ningún dato.';
    $('loyaltySave').textContent = on ? 'Guardar cambios' : 'Activar sellos';
    $('loyaltyStop').hidden = !on;
  }

  function applyLoyalty(next, keepForm) {
    loyalty = next;
    if (!keepForm) {
      goal = next.active ? next.goal : 10;
      $('loyaltyReward').value = next.active ? next.reward : '';
    }
    renderLoyalty();
  }

  /** @param {{products:Array}} shop el catálogo: sin productos no hay tienda que repartir */
  async function refresh(shop) {
    const sid = session();
    if (!sid) { return; }
    if (shop) {
      const has = shop.products.length > 0;
      $('teamCard').hidden = !has;
      $('loyaltyCard').hidden = !has;
      if (!has) { return; }
    }
    const sk = loaded ? null : showSkeleton($('teamList'), { rows: 2 });
    loaded = true;
    try {
      applySellers(await api.sellers(sid));
      const editing = document.activeElement === $('loyaltyReward') || (loyalty && goal !== (loyalty.active ? loyalty.goal : 10));
      applyLoyalty(await api.loyalty(sid), editing);
    } catch (e) { /* se reintenta en la siguiente vuelta */ }
    if (sk) { sk.done(); }
  }

  $('teamForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const name = $('teamName').value.trim();
    if (!name) { onError('Escribe el nombre del vendedor.'); $('teamName').focus(); return; }
    try {
      const next = await api.addSeller(session(), name);
      $('teamName').value = '';
      const added = next.find((s) => !sellers.some((old) => old.id === s.id));
      if (added) { open = added.id; }
      seen = '';
      applySellers(next);
    } catch (err) { onError(err.message); }
  });

  $('teamList').addEventListener('click', async (e) => {
    const b = e.target.closest('button');
    if (!b) { return; }
    const id = b.dataset.code || b.dataset.copy || b.dataset.desk || b.dataset.remove;
    const seller = sellers.find((s) => s.id === id);
    if (!seller) { return; }
    try {
      if (b.dataset.code) {
        open = open === id ? null : id;
        renderSellers();
        const again = $('teamList').querySelector(`[data-code="${id}"]`);
        if (again) { again.focus(); }
      } else if (b.dataset.copy) {
        await navigator.clipboard.writeText(seller.url);
        onError(`Link de ${seller.name} copiado.`);
      } else if (b.dataset.desk) {
        await navigator.clipboard.writeText(seller.deskUrl);
        onError(`Pantalla de ${seller.name} copiada. Mándale ese link solo a ${seller.name}: ahí ve lo que le pagan.`);
      } else if (removing === id) {
        clearTimeout(removingTimer);
        removing = null;
        seen = '';
        applySellers(await api.removeSeller(session(), id));
      } else {
        // Quitar a un vendedor deja de contar sus ventas a su nombre: pide un segundo toque.
        clearTimeout(removingTimer);
        removing = id;
        removingTimer = setTimeout(() => { removing = null; renderSellers(); }, 4000);
        renderSellers();
        const again = $('teamList').querySelector(`[data-remove="${id}"]`);
        if (again) { again.focus(); }
      }
    } catch (err) {
      onError(b.dataset.copy || b.dataset.desk ? 'No se pudo copiar. Abre «Ver código» y mantén presionada la dirección.' : err.message);
    }
  });

  $('loyaltyLess').addEventListener('click', () => { goal = Math.max(2, goal - 1); renderLoyalty(); });
  $('loyaltyMore').addEventListener('click', () => { goal = Math.min(20, goal + 1); renderLoyalty(); });

  $('loyaltyForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const reward = $('loyaltyReward').value.trim();
    if (!reward) { onError('Escribe el premio, por ejemplo: un café gratis.'); $('loyaltyReward').focus(); return; }
    try {
      applyLoyalty(await api.setLoyalty(session(), goal, reward), false);
      onError(`Listo: ${goal} sellos = ${reward}. Tus clientes ya los juntan en tu tienda.`);
    } catch (err) { onError(err.message); }
  });

  $('loyaltyStop').addEventListener('click', async () => {
    try {
      applyLoyalty(await api.stopLoyalty(session()), false);
      onError('Sellos desactivados. Las tarjetas de tus clientes se conservan por si los vuelves a activar.');
    } catch (err) { onError(err.message); }
  });

  // A la vista, lo vendido por cada quien se pone al día solo.
  setInterval(() => {
    if ($('teamCard').offsetParent !== null && removing === null) { refresh(); }
  }, 8000);

  return { refresh };
}
