// «Dónde recibes»: las cuentas bancarias del negocio. Se escribe la CLABE una vez, SaySo la registra para
// CoDi y aquí se ve en qué va el alta de cada una y cuál recibe los cobros. La CLABE no se guarda en el
// navegador ni se queda en el formulario.

import { $ } from '../ui.js';
import { api } from '../api.js';

const WEIGHTS = [3, 7, 1];
const BANKS = {
  '002': 'Banamex', '012': 'BBVA', '014': 'Santander', '021': 'HSBC', '030': 'BanBajío', '036': 'Inbursa',
  '044': 'Scotiabank', '058': 'Banregio', '072': 'Banorte', '127': 'Banco Azteca', '137': 'BanCoppel',
  '638': 'Nu', '646': 'STP', '722': 'Mercado Pago'
};

const digitsOf = (raw) => String(raw || '').replace(/[\s-]/g, '');
const isWaiting = (account) => account.status === 'PENDING' || account.status === 'PROCESSING';

/** El último dígito de una CLABE se calcula con los otros 17: así se nota un número mal copiado. */
function checkDigitOk(clabe) {
  let sum = 0;
  for (let i = 0; i < 17; i++) { sum += (Number(clabe[i]) * WEIGHTS[i % 3]) % 10; }
  return (10 - (sum % 10)) % 10 === Number(clabe[17]);
}

/** «BBVA •••• 5713», o «Cuenta •••• 5713» si el banco no es de los conocidos. */
export function accountName(account) {
  return `${account.bank || 'Cuenta'} •••• ${account.ending}`;
}

/**
 * @param {{onChange:(info:object|null)=>void, defaultHolder?:string}} deps onChange recibe lo último que se sabe
 *   de las cuentas; defaultHolder es el nombre con el que ya entró la persona, que llega escrito como titular
 */
export function createBank({ onChange, defaultHolder = '' }) {
  const sheet = $('bankSheet');
  const FIELDS = ['bankHolder', 'bankClabe', 'bankPassword'];
  const BY_API = { holder: 'bankHolder', clabe: 'bankClabe', password: 'bankPassword' };
  let info = null;
  let editing = false;
  let sending = false;
  let picking = null; // la cuenta que se está por elegir para recibir

  async function refresh() {
    try { info = await api.receivingAccount(); } catch (e) { /* se queda lo último que se supo */ }
    onChange(info);
    return info;
  }

  function showError(id, message) {
    $(`${id}Error`).textContent = message;
    $(`${id}Error`).hidden = !message;
    if (message) { $(id).setAttribute('aria-invalid', 'true'); } else { $(id).removeAttribute('aria-invalid'); }
  }

  function check(id) {
    const value = $(id).value;
    if (id === 'bankHolder') {
      const name = value.trim();
      if (!name) { return 'Escribe el nombre del titular.'; }
      return name.length < 3 ? 'Escríbelo completo, como aparece en tu banco.' : '';
    }
    if (id === 'bankClabe') {
      const clabe = digitsOf(value);
      if (!clabe) { return 'Escribe tu CLABE: son 18 dígitos.'; }
      if (!/^\d+$/.test(clabe)) { return 'La CLABE solo lleva números.'; }
      if (clabe.length !== 18) { return `La CLABE tiene 18 dígitos; llevas ${clabe.length}.`; }
      return checkDigitOk(clabe) ? '' : 'Esa CLABE tiene un dígito mal. Revísala contra la de tu banco.';
    }
    if (id === 'bankPassword') {
      return info && info.passwordRequired && !value ? 'Escribe tu contraseña para confirmar.' : '';
    }
    return '';
  }

  /** Debajo de la CLABE: cuántos dígitos van y, ya completa, de qué banco es. */
  function paintClabeHint() {
    const clabe = digitsOf($('bankClabe').value);
    const hint = $('bankClabeHint');
    const whole = /^\d{18}$/.test(clabe) && checkDigitOk(clabe);
    hint.dataset.ok = String(whole);
    if (whole) {
      hint.textContent = `${BANKS[clabe.slice(0, 3)] || 'Cuenta válida'} · termina en ${clabe.slice(-4)}`;
    } else {
      hint.textContent = clabe ? `${Math.min(clabe.length, 99)} de 18 dígitos` : 'La encuentras en la app de tu banco.';
    }
  }

  function entity() {
    const on = [...$('bankEntity').children].find((b) => b.getAttribute('aria-checked') === 'true');
    return on ? on.dataset.entity : 'PERSON';
  }

  /** Una cuenta personal casi siempre está a nombre de quien entró: se pone sola y se puede cambiar. */
  function prefillHolder() {
    const holder = $('bankHolder');
    if (!holder.value.trim() && defaultHolder && entity() === 'PERSON') {
      holder.value = defaultHolder;
      $('bankHolderHint').textContent = 'Ya puse tu nombre. Cámbialo si la cuenta está a otro nombre; debe ser como en tu banco.';
    }
  }

  /** Lo siguiente que falta: la CLABE si el nombre ya está, y si no el nombre. */
  function focusNext() {
    ($('bankHolder').value.trim() ? $('bankClabe') : $('bankHolder')).focus();
  }

  /** Con la CLABE completa y bien, el cursor pasa a lo que sigue sin que haya que tocar nada. */
  function advanceFromClabe() {
    const field = $('bankClabe');
    const clabe = digitsOf(field.value);
    if (!/^\d{18}$/.test(clabe) || !checkDigitOk(clabe)) { return; }
    // Solo si se estaba escribiendo o pegando al final: corregir un dígito a media CLABE no debe mover el cursor.
    if (field.selectionStart !== field.value.length) { return; }
    if (info && info.passwordRequired) { $('bankPassword').focus(); } else { $('bankSubmit').focus(); }
  }

  /** La tarjeta de una cuenta: su estado, a nombre de quién y, si puede recibir y no recibe, el botón. */
  function card(account) {
    const li = document.createElement('li');
    li.className = 'bank-card';
    li.dataset.receiving = String(Boolean(account.receiving));
    const chip = document.createElement('span');
    chip.className = `chip ${account.receiving || account.status === 'ACTIVE' ? 'chip-ok'
      : isWaiting(account) ? 'chip-warn' : 'chip-bad'}`;
    chip.textContent = account.receiving ? 'Recibe tus cobros' : account.status === 'ACTIVE' ? 'Activa'
      : isWaiting(account) ? 'En trámite' : 'No se pudo dar de alta';
    const name = document.createElement('b');
    name.textContent = accountName(account);
    const holder = document.createElement('small');
    holder.textContent = `A nombre de ${account.holder}`;
    li.append(chip, name, holder);

    let note = '';
    if (isWaiting(account)) {
      note = 'Banxico tarda hasta 5 días hábiles en darla de alta. SaySo revisa sola: cuando quede activa lo verás aquí.';
    } else if (account.status === 'ERROR') {
      note = account.error || 'El banco o Banxico la rechazaron. Revisa el nombre del titular y la CLABE.';
    }
    if (note) {
      const p = document.createElement('p');
      p.textContent = note;
      li.append(p);
    }
    if (info.canEdit && account.status === 'ACTIVE' && !account.receiving) {
      const pick = document.createElement('button');
      pick.type = 'button';
      pick.className = 'btn btn-primary btn-sm';
      pick.textContent = 'Recibir aquí';
      pick.addEventListener('click', () => {
        picking = account;
        showPickError('');
        render();
        if (info.passwordRequired) { $('bankPickPassword').focus(); } else { $('bankPickGo').focus(); }
      });
      li.append(pick);
    }
    return li;
  }

  function showPickError(message) {
    $('bankPickError').textContent = message;
    $('bankPickError').hidden = !message;
  }

  function render() {
    const accounts = (info && info.accounts) || [];
    const showForm = Boolean(info && info.canEdit && (editing || accounts.length === 0));
    $('bankNow').hidden = accounts.length === 0 || showForm;
    $('bankForm').hidden = !showForm;
    $('bankEmpty').hidden = accounts.length > 0 || showForm;

    if (accounts.length > 0 && !showForm) {
      $('bankList').replaceChildren(...accounts.map(card));
      $('bankList').hidden = Boolean(picking);
      $('bankPick').hidden = !picking;
      if (picking) {
        $('bankPickText').textContent = `Lo que cobres a partir de ahora caerá en ${accountName(picking)}, a nombre de ${picking.holder}.`;
        $('bankPickPasswordBox').hidden = !info.passwordRequired;
        $('bankPickGo').disabled = sending;
        $('bankPickGo').textContent = sending ? 'Cambiando…' : 'Recibir aquí';
      }
      $('bankChange').hidden = !info.canEdit || Boolean(picking);
    }

    if (showForm) {
      prefillHolder();
      $('bankPasswordBox').hidden = !info.passwordRequired;
      $('bankSubmit').disabled = sending;
      $('bankSubmit').textContent = sending ? 'Registrando…' : 'Registrar cuenta';
      $('bankCancel').hidden = accounts.length === 0;
      paintClabeHint();
    }
  }

  function clearForm() {
    // Nada sensible se queda escrito: ni la CLABE ni la contraseña.
    $('bankClabe').value = '';
    $('bankPassword').value = '';
    $('bankPickPassword').value = '';
    for (const id of FIELDS) { showError(id, ''); }
    $('bankFormError').hidden = true;
    showPickError('');
  }

  async function open() {
    editing = false;
    picking = null;
    clearForm();
    render();
    sheet.showModal();
    await refresh();
    render();
    // Sin cuentas todavía el formulario ya está abierto: el cursor cae en lo que falta, no en la «x».
    if (!$('bankForm').hidden) { focusNext(); }
  }

  async function submit(event) {
    event.preventDefault();
    if (sending) { return; }
    $('bankFormError').hidden = true;
    let first = null;
    for (const id of FIELDS) {
      const message = check(id);
      showError(id, message);
      if (message && !first) { first = id; }
    }
    if (first) {
      $(first).focus();
      return;
    }
    sending = true;
    render();
    try {
      info = await api.registerReceivingAccount({
        holder: $('bankHolder').value.trim(),
        clabe: digitsOf($('bankClabe').value),
        entity: entity(),
        password: info.passwordRequired ? $('bankPassword').value : undefined
      });
      sending = false;
      editing = false;
      clearForm();
      onChange(info);
      render();
    } catch (e) {
      sending = false;
      render();
      const id = BY_API[e.field];
      if (id) {
        showError(id, e.message);
        $(id).focus();
      } else {
        $('bankFormError').textContent = e.message || 'No se pudo registrar. Inténtalo otra vez.';
        $('bankFormError').hidden = false;
      }
    }
  }

  async function pick(event) {
    event.preventDefault();
    if (sending || !picking) { return; }
    if (info.passwordRequired && !$('bankPickPassword').value) {
      showPickError('Escribe tu contraseña para confirmar.');
      $('bankPickPassword').focus();
      return;
    }
    sending = true;
    showPickError('');
    render();
    try {
      info = await api.chooseReceivingAccount(picking.id, info.passwordRequired ? $('bankPickPassword').value : undefined);
      sending = false;
      picking = null;
      clearForm();
      onChange(info);
      render();
    } catch (e) {
      sending = false;
      render();
      showPickError(e.message || 'No se pudo cambiar. Inténtalo otra vez.');
      if (info.passwordRequired) { $('bankPickPassword').select(); }
    }
  }

  $('bankClose').addEventListener('click', () => sheet.close());
  sheet.addEventListener('click', (e) => { if (e.target === sheet) { sheet.close(); } });
  sheet.addEventListener('close', clearForm);
  $('bankForm').addEventListener('submit', submit);
  $('bankPick').addEventListener('submit', pick);
  $('bankPickCancel').addEventListener('click', () => { picking = null; clearForm(); render(); });
  $('bankChange').addEventListener('click', () => { editing = true; render(); focusNext(); });
  $('bankCancel').addEventListener('click', () => { editing = false; clearForm(); render(); });
  $('bankEntity').addEventListener('click', (e) => {
    const b = e.target.closest('[data-entity]');
    if (!b) { return; }
    for (const other of $('bankEntity').children) { other.setAttribute('aria-checked', String(other === b)); }
    const business = b.dataset.entity === 'BUSINESS';
    $('bankHolderLabel').textContent = business ? 'Razón social' : 'Nombre del titular';
    // El nombre que se puso solo era de la persona: para un negocio se quita; al volver a «persona» regresa.
    if (business && $('bankHolder').value.trim() === defaultHolder) { $('bankHolder').value = ''; }
    $('bankHolderHint').textContent = business ? 'Como aparece en el contrato de la cuenta.' : 'Tal como aparece en tu banco.';
    prefillHolder();
    focusNext();
  });
  for (const id of FIELDS) {
    $(id).addEventListener('blur', () => { if ($(id).value) { showError(id, check(id)); } });
    $(id).addEventListener('input', () => {
      if ($(id).getAttribute('aria-invalid') === 'true' && !check(id)) { showError(id, ''); }
      if (id === 'bankClabe') { paintClabeHint(); advanceFromClabe(); }
    });
  }

  return { open, refresh, info: () => info };
}
