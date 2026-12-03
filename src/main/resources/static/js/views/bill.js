// Dividir cuenta: alguien pagó (o va a cobrar) y reparte el total con propina, con una parte por
// persona. Las partes se editan: si a alguien le toca menos, el resto se reparte entre los demás.
// La cuenta se comparte con un solo link: cada quien toca su nombre y paga; aquí se ve quién falta.

import { $ } from '../ui.js';
import { api } from '../api.js';
import { money, parseCentavos, secondsUntil, clock } from '../format.js';

const MIN_PEOPLE = 2;
const MAX_PEOPLE = 20;

/**
 * @param {{session:()=>string, demoPayments:()=>boolean, realCharges:()=>boolean,
 *          onPaid:(part)=>void, onError:(msg)=>void}} deps
 */
export function createBill({ session, demoPayments, realCharges, onPaid, onError }) {
  let people = 4;
  let tip = 0;
  const fixed = new Map(); // persona que paga (índice) -> centavos escritos a mano
  const names = new Map(); // persona que paga (índice) -> nombre
  let bill = null;         // cuenta ya generada (BillDto)
  let shown = null;        // { index, charge }: la parte cuyo código está a la vista
  let poll = 0;

  const amount = () => parseCentavos($('billTotal').value) || 0;

  /** Las cuentas, como las hará también el servidor: aquí solo se muestran. */
  function compute() {
    const mine = $('billMine').checked;
    const payers = people - (mine ? 1 : 0);
    const total = amount() + Math.round(amount() * tip / 100);
    let fixedSum = 0;
    let fixedCount = 0;
    fixed.forEach((v, i) => { if (i < payers) { fixedSum += v; fixedCount += 1; } });
    const free = payers - fixedCount + (mine ? 1 : 0);
    const rest = total - fixedSum;
    const each = free > 0 ? Math.ceil(rest / free) : 0;
    const shares = [];
    for (let i = 0; i < payers; i++) { shares.push(fixed.has(i) ? fixed.get(i) : each); }
    const sum = shares.reduce((a, b) => a + b, 0);
    let error = '';
    if (total > 0) {
      if (rest < 0) { error = `Las partes suman ${money(-rest)} más que la cuenta.`; }
      else if (free === 0 && rest > 0) { error = `Faltan ${money(rest)} por repartir.`; }
      else if (shares.some((s) => s <= 0)) { error = 'Cada parte debe ser mayor a cero. Si alguien no paga, quita una persona.'; }
    }
    return { mine, payers, total, shares, mineShare: mine ? Math.max(0, total - sum) : 0, error };
  }

  function render() {
    const c = compute();
    $('billPeople').textContent = people;
    $('billLess').disabled = people <= MIN_PEOPLE;
    $('billMore').disabled = people >= MAX_PEOPLE;
    for (const b of $('billTips').children) { b.setAttribute('aria-checked', String(Number(b.dataset.tip) === tip)); }
    $('billSummary').textContent = c.total === 0 ? 'Escribe el total de la cuenta.'
      : tip > 0 ? `${money(amount())} + ${money(c.total - amount())} de propina = ${money(c.total)}`
        : `Total a repartir: ${money(c.total)}`;
    const rows = [];
    if (c.total > 0) {
      if (c.mine) {
        const li = document.createElement('li');
        li.className = 'me';
        const who = document.createElement('span');
        who.textContent = 'Tú (ya pagaste)';
        const mineAmount = document.createElement('b');
        mineAmount.textContent = money(c.mineShare);
        li.append(who, mineAmount);
        rows.push(li);
      }
      c.shares.forEach((share, i) => {
        const li = document.createElement('li');
        const name = document.createElement('input');
        name.className = 'field bill-name';
        name.type = 'text';
        name.maxLength = 24;
        name.autocomplete = 'off';
        name.dataset.name = i;
        name.placeholder = `Persona ${i + 1}`;
        name.value = names.get(i) || '';
        name.setAttribute('aria-label', `Nombre de la persona ${i + 1}`);
        const input = document.createElement('input');
        input.className = 'field bill-part' + (fixed.has(i) ? ' fixed' : '');
        input.type = 'text';
        input.inputMode = 'decimal';
        input.autocomplete = 'off';
        input.dataset.i = i;
        input.value = (share / 100).toFixed(2);
        input.setAttribute('aria-label', `Lo que paga ${names.get(i) || 'la persona ' + (i + 1)}, en pesos`);
        li.append(name, input);
        rows.push(li);
      });
    }
    $('billShares').replaceChildren(...rows);
    $('billEqual').hidden = fixed.size === 0;
    $('billError').hidden = !c.error;
    $('billError').textContent = c.error;
    $('billGo').disabled = c.total === 0 || Boolean(c.error);
  }

  function setPeople(n) {
    people = Math.max(MIN_PEOPLE, Math.min(MAX_PEOPLE, n));
    for (const i of [...fixed.keys()]) { if (i >= people) { fixed.delete(i); } }
    for (const i of [...names.keys()]) { if (i >= people) { names.delete(i); } }
    render();
  }

  // ---------------------------------------------------------------- la cuenta ya generada
  function partRow(part) {
    const li = document.createElement('li');
    li.className = 'bill-part-row' + (part.paid ? ' paid' : '');
    const who = document.createElement('b');
    who.textContent = part.name;
    const owes = document.createElement('span');
    owes.className = 'bill-part-amount';
    owes.textContent = part.amountDisplay + (part.paid ? '' : ' · falta');
    li.append(who, owes);
    const open = shown && shown.index === part.index && !part.paid;
    if (part.paid) {
      const chip = document.createElement('span');
      chip.className = 'chip chip-ok';
      chip.textContent = 'Pagó';
      li.append(chip);
    } else {
      const actions = document.createElement('div');
      actions.className = 'row-actions';
      const remind = document.createElement('button');
      remind.type = 'button';
      remind.className = 'btn btn-ghost btn-sm';
      remind.dataset.remind = part.index;
      remind.textContent = 'Recordar';
      remind.setAttribute('aria-label', `Recordarle a ${part.name} que falta su parte`);
      const here = document.createElement('button');
      here.type = 'button';
      here.className = 'btn btn-ghost btn-sm';
      here.dataset.here = part.index;
      here.textContent = open ? 'Ocultar código' : 'Cobrar aquí';
      here.setAttribute('aria-expanded', String(Boolean(open)));
      actions.append(remind, here);
      li.append(actions);
    }
    if (open) {
      const box = document.createElement('div');
      box.className = 'bill-here';
      const left = secondsUntil(shown.charge.expiresAt);
      const label = document.createElement('span');
      label.textContent = left === 0 ? 'El código venció. Toca «Cobrar aquí» para sacar otro.'
        : realCharges() ? `Código QR de CoDi · ${part.name} lo escanea desde la app de su banco · vence en ${clock(left)}`
          : `Código de demostración · no es un QR de CoDi · vence en ${clock(left)}`;
      if (left > 0) {
        const img = new Image(200, 200);
        img.src = `/api/sessions/${session()}/charges/${encodeURIComponent(shown.charge.id)}/qr.png`;
        img.alt = realCharges() ? `Código QR de CoDi por ${part.amountDisplay}` : 'Código de demostración';
        box.append(img);
      }
      box.append(label);
      if (left > 0 && demoPayments()) {
        const sim = document.createElement('button');
        sim.type = 'button';
        sim.className = 'btn btn-ghost btn-sm';
        sim.dataset.simulate = part.index;
        sim.textContent = `Simular el pago de ${part.name}`;
        box.append(sim);
      }
      li.append(box);
    }
    return li;
  }

  function renderBill() {
    const all = bill.parts.length;
    $('bcTitle').textContent = `Cuenta de ${bill.totalDisplay}` + (bill.concept ? ` · ${bill.concept}` : '');
    const missing = bill.parts.filter((p) => !p.paid).map((p) => p.name);
    $('bcProgress').textContent = missing.length === 0 ? `Ya pagaron las ${all} personas.`
      : `${bill.paidCount} de ${all} ya pagaron. ${missing.length === 1 ? 'Falta' : 'Faltan'} ${missing.join(', ')}.`;
    $('bcUrl').textContent = bill.url;
    $('bcReach').textContent = bill.reachable ? ''
      : 'Este link solo abre en este equipo. Con la app publicada, cada quien lo abre en su teléfono.';
    const qr = `/api/sessions/${session()}/bills/${bill.token}/qr.png`;
    if (!$('bcQr').src.endsWith(qr)) { $('bcQr').src = qr; }
    $('bcShare').hidden = !navigator.share;
    $('bcList').replaceChildren(...bill.parts.map(partRow));
    if (missing.length === 0) { clearInterval(poll); }
  }

  function apply(next) {
    const before = new Set(bill ? bill.parts.filter((p) => p.paid).map((p) => p.index) : []);
    bill = next;
    for (const part of bill.parts) {
      if (part.paid && !before.has(part.index)) { onPaid(part); }
    }
    if (shown && bill.parts[shown.index].paid) { shown = null; }
    renderBill();
  }

  async function refresh() {
    if ($('billCodes').hidden || !bill) { clearInterval(poll); return; }
    try { apply(await api.getBill(session(), bill.token)); } catch (e) { /* se reintenta en la siguiente vuelta */ }
  }

  function close() {
    clearInterval(poll);
    bill = null;
    shown = null;
    $('billCodes').hidden = true;
    $('entry').hidden = false;
  }

  /** El mensaje para una sola persona; lo manda quien cobra, por donde quiera. */
  function reminder(part) {
    const named = !/^Persona \d+$/.test(part.name);
    const what = bill.concept ? `de ${bill.concept}` : 'de la cuenta';
    return (named ? `${part.name}, faltas tú: ${part.amountDisplay} ${what}. `
      : `Falta una parte ${what}: ${part.amountDisplay}. `) + 'Toca tu nombre y paga con CoDi:';
  }

  const shareText = () => `Cuenta de ${bill.totalDisplay}${bill.concept ? ' por ' + bill.concept : ''}. `
    + 'Toca tu nombre y paga tu parte con CoDi:';

  // ---------------------------------------------------------------- eventos
  $('billTotal').addEventListener('input', render);
  $('billMine').addEventListener('change', () => { setPeople(people); });
  $('billLess').addEventListener('click', () => setPeople(people - 1));
  $('billMore').addEventListener('click', () => setPeople(people + 1));
  $('billTips').addEventListener('click', (e) => {
    const b = e.target.closest('[data-tip]');
    if (b) { tip = Number(b.dataset.tip); render(); }
  });
  $('billEqual').addEventListener('click', () => { fixed.clear(); render(); });
  $('billShares').addEventListener('input', (e) => {
    const name = e.target.closest('input[data-name]');
    if (name) { names.set(Number(name.dataset.name), name.value); } // sin redibujar: la persona sigue escribiendo
  });
  // Al escribir una parte a mano, esa queda fija y el resto se reparte entre los demás.
  $('billShares').addEventListener('change', (e) => {
    const input = e.target.closest('input[data-i]');
    if (!input) { return; }
    const value = parseCentavos(input.value);
    if (value === null || value <= 0) { fixed.delete(Number(input.dataset.i)); onError('Escribe un monto mayor a cero.'); }
    else { fixed.set(Number(input.dataset.i), value); }
    render();
  });

  $('billGo').addEventListener('click', async () => {
    const c = compute();
    $('billGo').disabled = true;
    try {
      bill = null;
      shown = null;
      const created = await api.bill(session(), {
        billCentavos: amount(), tipPercent: tip, people, includesMe: c.mine,
        concept: $('billConcept').value.trim(), shares: c.shares,
        names: c.shares.map((_, i) => (names.get(i) || '').trim())
      });
      $('entry').hidden = true;
      $('ticket').hidden = true;
      $('billCodes').hidden = false;
      apply(created);
      clearInterval(poll);
      poll = setInterval(refresh, 3000);
    } catch (e) {
      onError(e.message);
    } finally {
      render();
    }
  });

  $('bcList').addEventListener('click', async (e) => {
    const here = e.target.closest('[data-here]');
    const sim = e.target.closest('[data-simulate]');
    const remind = e.target.closest('[data-remind]');
    try {
      if (remind) {
        const part = bill.parts[Number(remind.dataset.remind)];
        if (navigator.share) {
          try { await navigator.share({ title: 'Cuenta dividida', text: reminder(part), url: bill.url }); }
          catch (err) { /* la persona cerró la hoja de compartir */ }
        } else {
          try {
            await navigator.clipboard.writeText(`${reminder(part)} ${bill.url}`);
            onError(`Recordatorio para ${part.name} copiado. Pégalo en su chat.`);
          } catch (err) { onError('No se pudo copiar. Copia el link de arriba.'); }
        }
      } else if (here) {
        const index = Number(here.dataset.here);
        if (shown && shown.index === index && secondsUntil(shown.charge.expiresAt) > 0) { shown = null; }
        else { shown = { index, charge: await api.billPartCharge(session(), bill.token, index) }; }
        renderBill();
      } else if (sim && shown) {
        sim.disabled = true;
        await api.simulatePayment(session(), shown.charge.id);
        await refresh();
      }
    } catch (err) { onError(err.message); }
  });

  $('bcCopy').addEventListener('click', async () => {
    try { await navigator.clipboard.writeText(`${shareText()} ${bill.url}`); onError('Link de la cuenta copiado. Pégalo en el grupo.'); }
    catch (e) { onError('No se pudo copiar. Mantén presionado el link para copiarlo.'); }
  });
  $('bcShare').addEventListener('click', async () => {
    try { await navigator.share({ title: 'Cuenta dividida', text: shareText(), url: bill.url }); }
    catch (e) { /* la persona cerró la hoja de compartir */ }
  });
  $('bcNew').addEventListener('click', close);

  render();
  return { close };
}
