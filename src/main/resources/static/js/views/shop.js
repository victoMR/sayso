// Productos: el catálogo del negocio como botones. Se toca para armar el carrito y sale un solo código
// por todo. También la «tienda»: la dirección que el cliente abre por link, QR o etiqueta NFC para
// elegir y pagar por su cuenta.

import { $ } from '../ui.js';
import { api } from '../api.js';
import { money, parseCentavos } from '../format.js';
import { showSkeleton } from '../skeleton.js';

/**
 * @param {{session:()=>string, onCharge:(charge)=>void, onError:(msg)=>void, onShop?:(shop)=>void,
 *          onCash:(sale)=>Promise<boolean>}} deps
 */
export function createShop({ session, onCharge, onError, onShop, onCash }) {
  let shop = null;
  let loaded = false;
  let editing = false;
  const cart = new Map(); // id de producto -> cantidad

  const total = () => (shop ? shop.products : [])
    .reduce((sum, p) => sum + p.priceCentavos * (cart.get(p.id) || 0), 0);

  /** Lo más que se puede llevar de un producto: lo que queda, si el negocio lleva la cuenta. */
  const room = (p) => (p.stock === null || p.stock === undefined ? 99 : Math.min(99, p.stock));

  // Al editar, cada producto es un renglón: cuántos quedan y quitarlo del catálogo.
  function editTile(p) {
    const li = document.createElement('li');
    li.className = 'shop-tile shop-edit-tile';
    const name = document.createElement('b');
    name.textContent = p.name;
    const price = document.createElement('span');
    price.textContent = p.priceDisplay;
    const label = document.createElement('label');
    label.textContent = 'Quedan';
    const input = document.createElement('input');
    input.className = 'field';
    input.type = 'text';
    input.inputMode = 'numeric';
    input.maxLength = 4;
    input.placeholder = '—';
    input.title = 'Vacío: no se lleva la cuenta';
    input.value = p.stock === null || p.stock === undefined ? '' : p.stock;
    input.dataset.stock = p.id;
    input.setAttribute('aria-label', `Cuántos quedan de ${p.name}`);
    label.append(input);
    const remove = document.createElement('button');
    remove.type = 'button';
    remove.className = 'btn btn-ghost btn-sm';
    remove.dataset.remove = p.id;
    remove.textContent = 'Quitar';
    remove.setAttribute('aria-label', `Quitar ${p.name} del catálogo`);
    li.append(name, price, label, remove);
    return li;
  }

  function tile(p) {
    if (editing) { return editTile(p); }
    const qty = cart.get(p.id) || 0;
    const out = p.stock === 0;
    const li = document.createElement('li');
    li.className = 'shop-tile' + (qty > 0 ? ' picked' : '') + (out ? ' out' : '');
    const add = document.createElement('button');
    add.type = 'button';
    add.className = 'shop-add-one';
    add.dataset.add = p.id;
    const name = document.createElement('b');
    name.textContent = p.name;
    const price = document.createElement('span');
    price.textContent = p.priceDisplay;
    add.append(name, price);
    let left = '';
    if (p.stock !== null && p.stock !== undefined) {
      const stock = document.createElement('small');
      stock.className = 'shop-stock';
      left = out ? 'Agotado' : `${p.stock === 1 ? 'Queda' : 'Quedan'} ${p.stock}`;
      stock.textContent = left;
      add.append(stock);
    }
    add.disabled = out;
    add.setAttribute('aria-label', out ? `${p.name}, agotado`
      : `Agregar ${p.name}, ${p.priceDisplay}${left ? `. ${left}` : ''}${qty > 0 ? `. Llevas ${qty}` : ''}`);
    li.append(add);
    if (qty > 0) {
      const less = document.createElement('button');
      less.type = 'button';
      less.className = 'shop-less';
      less.dataset.less = p.id;
      less.textContent = '−';
      less.setAttribute('aria-label', `Uno menos de ${p.name}`);
      const count = document.createElement('i');
      count.textContent = qty;
      count.setAttribute('aria-hidden', 'true');
      li.append(count, less);
    }
    return li;
  }

  function render() {
    const products = shop ? shop.products : [];
    $('shopGrid').replaceChildren(...products.map(tile));
    $('shopGrid').classList.toggle('editing', editing);
    $('shopEmpty').hidden = products.length > 0;
    $('shopEdit').hidden = products.length === 0;
    $('shopEdit').textContent = editing ? 'Listo' : 'Editar catálogo';
    $('shopEdit').setAttribute('aria-pressed', String(editing));
    $('shopForm').hidden = !(editing || products.length === 0);
    const sum = total();
    const items = [...cart.values()].reduce((a, b) => a + b, 0);
    $('shopTotal').textContent = money(sum);
    $('shopCount').textContent = items === 0 ? 'Toca los productos que se lleva'
      : `${items} ${items === 1 ? 'producto' : 'productos'}`;
    $('shopClear').hidden = items === 0;
    $('shopCharge').disabled = sum === 0 || editing;
    $('shopCharge').textContent = sum === 0 ? 'Generar cobro' : `Generar cobro de ${money(sum)}`;
    $('shopCash').disabled = sum === 0 || editing;
    $('storeCard').hidden = products.length === 0;
    if (shop) {
      $('storeUrl').textContent = shop.storeUrl;
      $('storeNote').textContent = shop.reachable ? ''
        : 'Esta dirección solo abre en este equipo. Con la app publicada, tus clientes la abren desde su teléfono.';
      const img = $('storeQr');
      const src = `/api/sessions/${session()}/shop/qr.png`;
      if (!img.src.endsWith(src)) { img.src = src; }
      $('storeShare').hidden = !navigator.share;
      $('storeNfc').hidden = !('NDEFReader' in window);
      const open = shop.open !== false;
      $('storeClosed').hidden = open;
      $('storeCard').classList.toggle('closed', !open);
      $('storeOpen').textContent = open ? 'Cerrar tienda' : 'Abrir tienda';
      $('storeOpen').className = `btn ${open ? 'btn-ghost' : 'btn-primary'} btn-sm`;
    }
  }

  async function refresh() {
    if (!session()) { return; }
    const sk = loaded ? null : showSkeleton($('shopGrid'), { rows: 4, kind: 'tile' });
    loaded = true;
    try {
      shop = await api.shop(session());
      trim();
      render();
      if (onShop) { onShop(shop); }
    } catch (e) { onError(e.message); }
    if (sk) { sk.done(); }
  }

  // El carrito nunca lleva más de lo que queda ni productos que ya no están.
  function trim() {
    for (const [id, qty] of [...cart]) {
      const p = shop.products.find((x) => x.id === id);
      const max = p ? room(p) : 0;
      if (max <= 0) { cart.delete(id); } else if (qty > max) { cart.set(id, max); }
    }
  }

  $('shopGrid').addEventListener('click', async (e) => {
    const add = e.target.closest('[data-add]');
    const less = e.target.closest('[data-less]');
    const remove = e.target.closest('[data-remove]');
    if (remove) {
      try { shop = await api.removeProduct(session(), remove.dataset.remove); cart.delete(remove.dataset.remove); }
      catch (err) { onError(err.message); }
      render();
      return;
    }
    if (add) {
      const p = shop.products.find((x) => x.id === add.dataset.add);
      const max = p ? room(p) : 0;
      const now = cart.get(add.dataset.add) || 0;
      if (now >= max) { onError(max === 0 ? `${p.name} está agotado.` : `Solo quedan ${max} de ${p.name}.`); return; }
      cart.set(add.dataset.add, now + 1);
    } else if (less) {
      const left = (cart.get(less.dataset.less) || 0) - 1;
      if (left > 0) { cart.set(less.dataset.less, left); } else { cart.delete(less.dataset.less); }
    } else { return; }
    const focus = (add || less).dataset.add || (add || less).dataset.less;
    render();
    const again = $('shopGrid').querySelector(`[data-add="${focus}"]`);
    if (again && !again.disabled) { again.focus(); }
  });

  // Existencias: se guardan al salir del campo. Vacío deja de llevar la cuenta.
  $('shopGrid').addEventListener('change', async (e) => {
    const input = e.target.closest('[data-stock]');
    if (!input) { return; }
    const raw = input.value.trim();
    if (raw !== '' && !/^\d{1,4}$/.test(raw)) {
      onError('Escribe cuántos quedan con números, o déjalo vacío para no llevar la cuenta.');
      render();
      return;
    }
    try {
      shop = await api.setStock(session(), input.dataset.stock, raw === '' ? null : Number(raw));
      trim();
      onError(raw === '' ? 'Ya no llevo la cuenta de ese producto.' : 'Existencias guardadas.');
    } catch (err) { onError(err.message); }
    render();
  });

  $('shopClear').addEventListener('click', () => { cart.clear(); render(); });
  $('shopEdit').addEventListener('click', () => { editing = !editing; render(); });

  $('shopForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const name = $('shopName').value.trim();
    const price = parseCentavos($('shopPrice').value);
    if (!name || !price) { onError('Escribe el nombre y el precio, por ejemplo: Café y 35.'); return; }
    const many = $('shopStock').value.trim();
    if (many !== '' && !/^\d{1,4}$/.test(many)) { onError('Escribe cuántos hay con números, o déjalo vacío.'); return; }
    try {
      shop = await api.addProduct(session(), name, price, many === '' ? null : Number(many));
      $('shopName').value = '';
      $('shopPrice').value = '';
      $('shopStock').value = '';
      render();
      $('shopName').focus();
    } catch (err) { onError(err.message); }
  });

  $('shopCharge').addEventListener('click', async () => {
    $('shopCharge').disabled = true;
    try {
      const items = [...cart].map(([id, quantity]) => ({ id, quantity }));
      const charge = await api.cart(session(), items);
      cart.clear();
      render();
      onCharge(charge);
    } catch (e) {
      onError(e.message);
      render();
    }
  });

  // Efectivo: lo mismo que el carrito, pero solo se anota. Si el negocio lleva existencias, bajan ya.
  $('shopCash').addEventListener('click', async () => {
    $('shopCash').disabled = true;
    const items = [...cart].map(([id, quantity]) => ({ id, quantity }));
    if (await onCash({ items })) { cart.clear(); await refresh(); } else { render(); }
  });

  // ---------------------------------------------------------------- la tienda: link, QR, NFC, impresión
  // Cerrada, el código sigue abriendo la tienda, pero no deja pagar. No se abre sola.
  $('storeOpen').addEventListener('click', async () => {
    const open = shop.open !== false;
    $('storeOpen').disabled = true;
    try {
      shop = await api.setShopOpen(session(), !open);
      onError(open ? 'Tienda cerrada: nadie puede pagar hasta que la abras.' : 'Tienda abierta: ya pueden pedir y pagar.');
    } catch (e) { onError(e.message); }
    $('storeOpen').disabled = false;
    render();
  });

  function printCard(title, sub, src) {
    const fig = document.createElement('figure');
    const img = new Image();
    img.src = src;
    img.alt = '';
    const cap = document.createElement('figcaption');
    const b = document.createElement('b');
    b.textContent = title;
    const s = document.createElement('span');
    s.textContent = sub;
    cap.append(b, s);
    fig.append(img, cap);
    return fig;
  }

  async function print(cards) {
    $('printSheet').replaceChildren(...cards);
    try { await Promise.all(cards.map((c) => c.querySelector('img').decode())); } catch (e) { /* se imprime lo que cargó */ }
    window.print();
  }

  // Un código por mesa (o puesto, o cuarto): es la misma tienda, y el pedido llega marcado con ella.
  $('tablesForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const word = $('tablesWord').value.trim() || 'Mesa';
    const raw = $('tablesCount').value.trim();
    const many = /^\d{1,2}$/.test(raw) ? Number(raw) : 0;
    if (many < 1 || many > 40) { onError('Escribe cuántas son, de 1 a 40.'); $('tablesCount').focus(); return; }
    const sid = session();
    const cards = [];
    for (let n = 1; n <= many; n++) {
      const place = `${word} ${n}`;
      cards.push(printCard(place, 'Escanea, pide y paga con CoDi',
        `/api/sessions/${sid}/shop/qr.png?place=${encodeURIComponent(place)}`));
    }
    await print(cards);
  });

  $('storeCopy').addEventListener('click', async () => {
    try { await navigator.clipboard.writeText(shop.storeUrl); onError('Link de tu tienda copiado.'); }
    catch (e) { onError('No se pudo copiar. Mantén presionada la dirección para copiarla.'); }
  });

  $('storeShare').addEventListener('click', async () => {
    try {
      await navigator.share({ title: 'Paga aquí', text: 'Elige lo que llevas y paga con CoDi:', url: shop.storeUrl });
    } catch (e) { /* la persona cerró la hoja de compartir */ }
  });

  // Etiqueta NFC: guarda la dirección de la tienda. Quien acerque su teléfono la abre sin escanear nada.
  $('storeNfc').addEventListener('click', async () => {
    try {
      const writer = new window.NDEFReader();
      onError('Acerca la etiqueta NFC a la parte de atrás del teléfono…');
      await writer.write({ records: [{ recordType: 'url', data: shop.storeUrl }] });
      onError('Etiqueta grabada. Pégala en tu mostrador: al acercar un teléfono se abre tu tienda.');
    } catch (e) {
      onError('No se pudo grabar la etiqueta. Revisa que el NFC esté encendido e inténtalo de nuevo.');
    }
  });

  $('storePrint').addEventListener('click', async () => {
    const sid = session();
    const cards = [printCard('Escanea, elige y paga', 'Con CoDi, desde la app de tu banco', `/api/sessions/${sid}/shop/qr.png`)]
      .concat(shop.products.map((p) =>
        printCard(p.name, p.priceDisplay, `/api/sessions/${sid}/shop/qr.png?product=${encodeURIComponent(p.id)}`)));
    cards[0].classList.add('main');
    await print(cards);
  });

  return { refresh };
}
