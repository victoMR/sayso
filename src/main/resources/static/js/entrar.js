// Entrar y crear cuenta. Las validaciones de aquí solo ahorran el viaje: el servidor las repite todas.

import { api } from './api.js';
import { appUrl, rememberAccount } from './account.js';

const $ = (id) => document.getElementById(id);
const FIELDS = ['name', 'email', 'password', 'invite'];
const EMAIL = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+$/;

let mode = 'login';        // 'login' | 'register'
let inviteRequired = false;
let sending = false;

// Una invitación puede venir en el enlace (entrar.html#invitacion=CODIGO): así quien la recibe no teclea nada.
// Va en el fragmento y no en la dirección, para que no viaje al servidor ni quede en sus bitácoras; en cuanto
// se lee se borra de la barra.
const linkedInvite = (() => {
  const found = /^#invitacion=([^&\s]{1,64})$/.exec(location.hash);
  if (!found) { return ''; }
  try { return decodeURIComponent(found[1]); } catch (e) { return found[1]; }
})();
const startMode = () => (linkedInvite || location.hash === '#crear' ? 'register' : 'login');

// ------------------------------------------------------------------ reglas de cada campo
const RULES_UNMET = 'A la contraseña le falta algo de la lista.';
const RULES = {
  length: (p) => p.length >= 8,
  letter: (p) => /\p{L}/u.test(p),
  digit: (p) => /\d/.test(p)
};

/** El mensaje de error de un campo, o '' si está bien. */
function check(field) {
  const value = $(field).value;
  const registering = mode === 'register';
  switch (field) {
    case 'name': {
      const name = value.trim();
      if (!registering) { return ''; }
      if (!name) { return 'Escribe tu nombre.'; }
      return name.length < 2 ? 'El nombre debe tener al menos 2 letras.' : '';
    }
    case 'email': {
      const email = value.trim();
      if (!email) { return 'Escribe tu correo.'; }
      return EMAIL.test(email) ? '' : 'Ese correo no parece válido. Revisa que tenga @ y dominio.';
    }
    case 'password':
      if (!value) { return registering ? 'Escribe una contraseña.' : 'Escribe tu contraseña.'; }
      if (!registering) { return ''; }
      // Lo que le falta ya lo dice la lista de requisitos, que se pone en rojo: aquí no se repite.
      if (!RULES.length(value) || !RULES.letter(value) || !RULES.digit(value)) { return RULES_UNMET; }
      return value.toLowerCase() === $('email').value.trim().toLowerCase() ? 'La contraseña no puede ser tu correo.' : '';
    case 'invite':
      return registering && inviteRequired && !value.trim() ? 'Escribe el código de invitación.' : '';
    default:
      return '';
  }
}

function showError(field, message) {
  const input = $(field);
  const error = $(`${field}Error`);
  if (field === 'password') { $('passwordRules').dataset.wrong = String(message === RULES_UNMET); }
  error.textContent = message === RULES_UNMET ? '' : message;
  error.hidden = !message || message === RULES_UNMET;
  if (message) { input.setAttribute('aria-invalid', 'true'); } else { input.removeAttribute('aria-invalid'); }
}

function showFormError(message) {
  $('formError').textContent = message;
  $('formError').hidden = !message;
}

function paintRules() {
  const password = $('password').value;
  for (const li of $('passwordRules').children) {
    li.dataset.met = String(RULES[li.dataset.rule](password));
  }
}

// ------------------------------------------------------------------ entrar o crear cuenta
function setMode(next, { focus = false } = {}) {
  mode = next;
  const registering = mode === 'register';
  $('tabLogin').setAttribute('aria-selected', String(!registering));
  $('tabRegister').setAttribute('aria-selected', String(registering));
  $('doorTitle').textContent = registering ? 'Crea tu cuenta' : 'Entra a tu cuenta';
  document.title = `${registering ? 'Crear cuenta' : 'Entrar'} · SaySo`;
  for (const el of document.querySelectorAll('[data-only="register"]')) { el.hidden = !registering; }
  paintInvite();
  $('email').autocomplete = registering ? 'email' : 'username';
  $('password').autocomplete = registering ? 'new-password' : 'current-password';
  $('doorNote').textContent = registering
    ? (linkedInvite ? 'Tu invitación ya viene aplicada. ' : '')
      + 'Es una demostración: todas las cuentas ven el mismo negocio de prueba. Para enviar dinero, además de tu cuenta hace falta tu voz.'
    : 'Todavía no hay recuperación por correo: si olvidaste tu contraseña, crea otra cuenta.';
  for (const field of FIELDS) { showError(field, ''); }
  showFormError('');
  paintRules();
  paintSubmit();
  try { history.replaceState(null, '', registering ? '#crear' : location.pathname + location.search); } catch (e) { /* sin historial */ }
  if (focus) { $(registering ? 'name' : 'email').focus(); }
}

/** El código de invitación solo se pide si hace falta y no vino ya en el enlace. */
function paintInvite() {
  $('inviteField').hidden = !(mode === 'register' && inviteRequired && !linkedInvite);
}

function paintSubmit() {
  const registering = mode === 'register';
  $('submitBtn').disabled = sending;
  $('submitBtn').textContent = sending ? (registering ? 'Creando tu cuenta…' : 'Entrando…')
    : (registering ? 'Crear cuenta' : 'Entrar');
}

async function submit(event) {
  event.preventDefault();
  if (sending) { return; }
  showFormError('');
  let first = null;
  for (const field of FIELDS) {
    const message = check(field);
    showError(field, message);
    if (message && !first) { first = field; }
  }
  if (first) {
    $(first).focus();
    return;
  }
  sending = true;
  paintSubmit();
  try {
    const email = $('email').value.trim();
    if (mode === 'register') {
      await api.register({ name: $('name').value.trim(), email, password: $('password').value,
        invite: inviteRequired ? $('invite').value.trim() : undefined });
    } else {
      await api.login(email, $('password').value);
    }
    rememberAccount();
    location.replace(appUrl());
  } catch (e) {
    sending = false;
    paintSubmit();
    if (e.field && FIELDS.includes(e.field)) {
      showError(e.field, e.message);
      $(e.field).focus();
    } else {
      showFormError(e.message || 'No se pudo completar. Intenta otra vez.');
      if (mode === 'login') { $('password').select(); }
    }
  }
}

// ------------------------------------------------------------------ arranque
$('tabLogin').addEventListener('click', () => setMode('login', { focus: true }));
$('tabRegister').addEventListener('click', () => setMode('register', { focus: true }));
$('doorForm').addEventListener('submit', submit);

for (const field of FIELDS) {
  // Al salir del campo se revisa; al corregirlo, el error se quita en cuanto deja de aplicar.
  $(field).addEventListener('blur', () => { if ($(field).value) { showError(field, check(field)); } });
  $(field).addEventListener('input', () => {
    if ($(field).getAttribute('aria-invalid') === 'true' && !check(field)) { showError(field, ''); }
    if (field === 'password') { paintRules(); }
  });
}

$('showPassword').addEventListener('click', () => {
  const show = $('password').type === 'password';
  $('password').type = show ? 'text' : 'password';
  $('showPassword').setAttribute('aria-pressed', String(show));
  $('showPassword').textContent = show ? 'Ocultar' : 'Mostrar';
});

if (linkedInvite) { $('invite').value = linkedInvite; }
setMode(startMode());

try {
  const me = await api.me();
  if (!me.required || me.signedIn) {
    // Ya hay sesión (o esta instalación no pide cuenta): directo a la app.
    if (me.signedIn) { rememberAccount(); }
    location.replace(appUrl());
  }
  inviteRequired = Boolean(me.inviteRequired);
  paintInvite();
} catch (e) {
  showFormError(e.message);
}
