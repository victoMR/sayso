// «Dónde recibes»: la cuenta bancaria del negocio. Se escribe la CLABE una vez, SaySo la registra para CoDi
// y aquí se ve en qué va el alta. La CLABE no se guarda en el navegador ni se queda en el formulario.

import { $ } from '../ui.js';
import { api } from '../api.js';

const WEIGHTS = [3, 7, 1];
const BANKS = {
  '002': 'Banamex', '012': 'BBVA', '014': 'Santander', '021': 'HSBC', '030': 'BanBajío', '036': 'Inbursa',
  '044': 'Scotiabank', '058': 'Banregio', '072': 'Banorte', '127': 'Banco Azteca', '137': 'BanCoppel',
  '638': 'Nu', '646': 'STP', '722': 'Mercado Pago'
};

const digitsOf = (raw) => String(raw || '').replace(/[\s-]/g, '');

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
 * @param {{onChange:(info:object|null)=>void}} deps onChange recibe lo último que se sabe de la cuenta
 */
export function createBank({ onChange }) {
  const sheet = $('bankSheet');
  const FIELDS = ['bankHolder', 'bankClabe', 'bankPassword'];
  const BY_API = { holder: 'bankHolder', clabe: 'bankClabe', password: 'bankPassword' };
  let info = null;
  let editing = false;
  let sending = false;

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

  function render() {
    const account = info && info.account;
    const showForm = Boolean(info && info.canEdit && (editing || !account));
    $('bankNow').hidden = !account || showForm;
    $('bankForm').hidden = !showForm;
    $('bankEmpty').hidden = Boolean(account) || showForm;

    if (account && !showForm) {
      const chip = $('bankChip');
      const waiting = account.status === 'PENDING' || account.status === 'PROCESSING';
      chip.className = `chip ${account.status === 'ACTIVE' ? 'chip-ok' : waiting ? 'chip-warn' : 'chip-bad'}`;
      chip.textContent = account.status === 'ACTIVE' ? 'Activa' : waiting ? 'En trámite' : 'No se pudo dar de alta';
      $('bankNowName').textContent = accountName(account);
      $('bankNowHolder').textContent = `A nombre de ${account.holder}`;
      let note;
      if (account.status === 'ACTIVE') {
        note = 'Aquí cae lo que cobras con CoDi.';
      } else if (waiting) {
        note = 'Banxico tarda hasta 5 días hábiles en darla de alta. SaySo revisa sola: cuando quede activa lo verás aquí.';
        note += info.receiving ? ` Mientras tanto sigues recibiendo en ${accountName(info.receiving)}.`
          : ' Hasta entonces no puedes generar cobros.';
      } else {
        note = account.error || 'El banco o Banxico la rechazaron. Revisa el nombre del titular y la CLABE.';
      }
      $('bankNowNote').textContent = note;
      $('bankChange').hidden = !info.canEdit;
      $('bankChange').textContent = account.status === 'ACTIVE' ? 'Cambiar de cuenta'
        : waiting ? 'Corregir la cuenta' : 'Intentar otra vez';
    }

    if (showForm) {
      $('bankPasswordBox').hidden = !info.passwordRequired;
      $('bankSubmit').disabled = sending;
      $('bankSubmit').textContent = sending ? 'Registrando…' : 'Registrar cuenta';
      $('bankCancel').hidden = !account;
      paintClabeHint();
    }
  }

  function clearForm() {
    // Nada sensible se queda escrito: ni la CLABE ni la contraseña.
    $('bankClabe').value = '';
    $('bankPassword').value = '';
    for (const id of FIELDS) { showError(id, ''); }
    $('bankFormError').hidden = true;
  }

  async function open() {
    editing = false;
    clearForm();
    render();
    sheet.showModal();
    await refresh();
    render();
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

  $('bankClose').addEventListener('click', () => sheet.close());
  sheet.addEventListener('click', (e) => { if (e.target === sheet) { sheet.close(); } });
  sheet.addEventListener('close', clearForm);
  $('bankForm').addEventListener('submit', submit);
  $('bankChange').addEventListener('click', () => { editing = true; render(); $('bankHolder').focus(); });
  $('bankCancel').addEventListener('click', () => { editing = false; clearForm(); render(); });
  $('bankEntity').addEventListener('click', (e) => {
    const b = e.target.closest('[data-entity]');
    if (!b) { return; }
    for (const other of $('bankEntity').children) { other.setAttribute('aria-checked', String(other === b)); }
    $('bankHolderLabel').textContent = b.dataset.entity === 'BUSINESS' ? 'Razón social' : 'Nombre del titular';
  });
  for (const id of FIELDS) {
    $(id).addEventListener('blur', () => { if ($(id).value) { showError(id, check(id)); } });
    $(id).addEventListener('input', () => {
      if ($(id).getAttribute('aria-invalid') === 'true' && !check(id)) { showError(id, ''); }
      if (id === 'bankClabe') { paintClabeHint(); }
    });
  }

  return { open, refresh, info: () => info };
}
