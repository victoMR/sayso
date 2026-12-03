// Ajustes: lo que se configura una vez y no hace falta tener a la vista al cobrar. La voz del asistente,
// el registro de voz, en qué sección abre la app, el modo mostrador, instalarla y cómo está funcionando.

import { $ } from '../ui.js';
import { api } from '../api.js';
import { canListen, isMuted, setMuted } from '../speech.js';

const HOME_KEY = 'sayso-inicio';

/** La sección en la que abre la app: 'send' o 'charge'. */
export function homeSection() {
  try { return localStorage.getItem(HOME_KEY) === 'charge' ? 'charge' : 'send'; } catch (e) { return 'send'; }
}

/**
 * @param {{status:()=>object, onMute:()=>void, onEnroll:()=>void, onForgotten:()=>void,
 *          install:{available:()=>boolean, run:()=>Promise<void>}}} deps
 */
export function createSettings({ status, onMute, onEnroll, onForgotten, install }) {
  const sheet = $('settingsSheet');
  let forgetting = false; // «Borrar mi voz» espera el segundo toque
  let forgetTimer = 0;
  let msgTimer = 0;

  // Dentro de la hoja los avisos van aquí: un aviso flotante quedaría tapado por ella.
  function say(text) {
    $('setMsg').textContent = text;
    $('setMsg').hidden = false;
    clearTimeout(msgTimer);
    msgTimer = setTimeout(() => { $('setMsg').hidden = true; }, 6000);
  }

  /** «groq, claude, reglas» -> «Reglas, con ayuda de IA (Groq y Claude)». */
  function helpers(interpreter) {
    const ai = String(interpreter || '').split(',').map((s) => s.trim()).filter((s) => s && s !== 'reglas')
      .map((s) => s.charAt(0).toUpperCase() + s.slice(1));
    return ai.length === 0 ? 'Reglas fijas' : `Reglas, con ayuda de IA (${ai.join(' y ')})`;
  }

  function row(label, value) {
    const dt = document.createElement('dt');
    dt.textContent = label;
    const dd = document.createElement('dd');
    dd.textContent = value;
    return [dt, dd];
  }

  function render() {
    const st = status() || {};
    $('setSpeak').checked = !isMuted();
    $('setEnrollState').textContent = st.enrolled
      ? 'Tu voz está registrada: es la llave para confirmar tus envíos.'
      : 'Todavía no registras tu voz. Sin ella puedes cobrar, pero no enviar dinero.';
    $('setEnroll').textContent = st.enrolled ? 'Volver a registrarla' : 'Registrar mi voz';
    $('setEnroll').className = `btn ${st.enrolled ? 'btn-ghost' : 'btn-primary'} btn-sm`;
    $('setForget').hidden = !st.enrolled;
    $('setForget').textContent = forgetting ? '¿Borrarla? Toca otra vez' : 'Borrar mi voz';
    const home = homeSection();
    for (const b of $('setHome').children) { b.setAttribute('aria-checked', String(b.dataset.home === home)); }
    const standalone = window.matchMedia('(display-mode: standalone)').matches || navigator.standalone;
    const ios = /iphone|ipad|ipod/i.test(navigator.userAgent);
    $('setInstall').hidden = !install.available();
    $('setInstallNote').textContent = standalone ? 'Ya la tienes instalada en este equipo.'
      : install.available() ? 'Queda en tu pantalla de inicio y abre directo, sin barra del navegador.'
        : ios ? 'En iPhone: toca Compartir y luego «Agregar a inicio».'
          : 'Si tu navegador lo permite, aquí aparece el botón para instalarla. En Chrome y Edge sí se puede.';
    $('setStatus').replaceChildren(
      ...row('Cobros', st.realCharges ? 'Reales, con CoDi' : 'De demostración: no se mueve dinero'),
      ...row('Verificación de voz', st.voiceMode === 'onnx' ? 'Real, con tu huella de voz' : 'Simulada (modo demo)'),
      ...row('Quién entiende lo que dices', helpers(st.interpreter)),
      ...row('Micrófono en este navegador', canListen ? 'Disponible' : 'No disponible: usa Chrome o Edge'));
  }

  function open() {
    forgetting = false;
    $('setMsg').hidden = true;
    render();
    sheet.showModal();
  }

  $('settingsBtn').addEventListener('click', open);
  $('settingsClose').addEventListener('click', () => sheet.close());
  // Tocar fuera de la hoja la cierra.
  sheet.addEventListener('click', (e) => { if (e.target === sheet) { sheet.close(); } });

  $('setSpeak').addEventListener('change', () => {
    setMuted(!$('setSpeak').checked);
    onMute();
  });

  $('setHome').addEventListener('click', (e) => {
    const b = e.target.closest('[data-home]');
    if (!b) { return; }
    try { localStorage.setItem(HOME_KEY, b.dataset.home); } catch (err) { /* modo privado: vale por esta vez */ }
    render();
    say(`Listo: la app abrirá en ${b.dataset.home === 'charge' ? 'Cobrar' : 'Enviar'}.`);
  });

  $('setEnroll').addEventListener('click', () => { sheet.close(); onEnroll(); });

  $('setForget').addEventListener('click', async () => {
    clearTimeout(forgetTimer);
    if (!forgetting) {
      // Sin huella de voz no se pueden confirmar envíos: pide un segundo toque.
      forgetting = true;
      forgetTimer = setTimeout(() => { forgetting = false; render(); }, 5000);
      render();
      return;
    }
    forgetting = false;
    try {
      const done = await api.forgetVoice();
      onForgotten();
      render();
      say(done.say || 'Borré tu huella de voz.');
    } catch (e) {
      render();
      say(e.message);
    }
  });

  // El modo mostrador es pantalla completa: la hoja se quita de en medio.
  $('counterOpen').addEventListener('click', () => sheet.close());

  $('setInstall').addEventListener('click', async () => {
    await install.run();
    render();
  });

  return { open };
}
