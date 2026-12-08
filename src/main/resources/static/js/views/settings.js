// Ajustes: lo que se configura una vez y no hace falta tener a la vista al cobrar. Una fila por cosa:
// la cuenta, el registro de voz, dónde se recibe (solo con cobros reales), en qué sección abre la app,
// el modo mostrador e instalarla.
// Silenciar al asistente y abrir la guía ya tienen su botón en la barra de arriba: aquí no se repiten.

import { $ } from '../ui.js';
import { api } from '../api.js';
import {
  canListen, currentVoice, RATE_RANGE, resetVoiceTuning, setVoiceGender, setVoiceRate, setVoiceTone, speak, TONE_RANGE,
  voiceGender, voiceRate, voiceTone
} from '../speech.js';
import { accountName } from './bank.js';

const HOME_KEY = 'sayso-inicio';
const SAMPLE = 'Hola, soy tu asistente. Así sueno.';

function speedWords(v) {
  const label = v < 0.9 ? 'Más lenta' : v > 1.1 ? 'Más rápida' : 'Normal';
  return `${label} · ${v.toFixed(2).replace(/0$/, '')}×`;
}
function toneWords(v) {
  const label = v < 0.9 ? 'Más grave' : v > 1.1 ? 'Más aguda' : 'Normal';
  return `${label} · ${v.toFixed(2).replace(/0$/, '')}`;
}

/** La sección en la que abre la app: 'send' o 'charge'. */
export function homeSection() {
  try { return localStorage.getItem(HOME_KEY) === 'charge' ? 'charge' : 'send'; } catch (e) { return 'send'; }
}

/**
 * @param {{status:()=>object, account:()=>({name:string,email:string}|null), onSignOut:()=>void,
 *          onEnroll:()=>void, onForgotten:()=>void,
 *          bank:{info:()=>(object|null), refresh:()=>Promise<object|null>, open:()=>void},
 *          install:{available:()=>boolean, run:()=>Promise<void>}}} deps
 */
export function createSettings({ status, account, onSignOut, onEnroll, onForgotten, bank, install }) {
  const sheet = $('settingsSheet');
  let forgetting = false; // «Borrar» espera el segundo toque
  let forgetTimer = 0;
  let msgTimer = 0;

  // Dentro de la hoja los avisos van aquí: un aviso flotante quedaría tapado por ella.
  function say(text) {
    $('setMsg').textContent = text;
    $('setMsg').hidden = false;
    clearTimeout(msgTimer);
    msgTimer = setTimeout(() => { $('setMsg').hidden = true; }, 6000);
  }

  /** «groq, claude, reglas» -> «entiende con Groq y Claude». */
  function helpers(interpreter) {
    const ai = String(interpreter || '').split(',').map((s) => s.trim()).filter((s) => s && s !== 'reglas')
      .map((s) => s.charAt(0).toUpperCase() + s.slice(1));
    return ai.length === 0 ? 'entiende con reglas fijas, sin IA' : `entiende con ${ai.join(' y ')}`;
  }

  function render() {
    const st = status() || {};
    const who = account();
    $('setAccountRow').hidden = !who;
    if (who) {
      $('setAccountName').textContent = who.name;
      $('setAccountEmail').textContent = who.email;
    }

    $('setEnrollState').textContent = st.enrolled ? 'Registrada: autoriza tus envíos.'
      : 'Sin registrar: puedes cobrar, no enviar.';
    $('setEnroll').textContent = st.enrolled ? 'Cambiar' : 'Registrar';
    $('setEnroll').className = `btn ${st.enrolled ? 'btn-ghost' : 'btn-primary'} btn-sm`;
    $('setForget').hidden = !st.enrolled;
    $('setForget').textContent = forgetting ? '¿Borrarla? Toca otra vez' : 'Borrar';

    // Dónde recibes: solo existe con cobros reales.
    const money = bank.info();
    $('setBankRow').hidden = !(money && money.available);
    if (money && money.available) {
      const at = money.account;
      const into = money.receiving;
      const waiting = at && (at.status === 'PENDING' || at.status === 'PROCESSING');
      // Si ya hay una cuenta recibiendo, se dice cuál; de la última solo se avisa si sigue en trámite.
      $('setBankState').textContent = !at ? 'Sin registrar: todavía no puedes cobrar.'
        : into ? `${accountName(into)} · recibe tus cobros.${waiting ? ' Otra en trámite.' : ''}`
          : waiting ? `${accountName(at)} · en trámite con Banxico.`
            : `${accountName(at)} · no se pudo dar de alta.`;
      const urgent = money.canEdit && (!at || (!into && at.status === 'ERROR') || Boolean(money.ready));
      $('setBank').textContent = !urgent ? 'Ver' : !at ? 'Registrar' : money.ready ? 'Elegir' : 'Revisar';
      $('setBank').className = `btn ${urgent ? 'btn-primary' : 'btn-ghost'} btn-sm`;
    }

    const gender = voiceGender();
    for (const b of $('setVoice').querySelectorAll('[data-voice]')) {
      b.setAttribute('aria-checked', String(b.dataset.voice === gender));
    }
    const { voice, exact } = currentVoice();
    $('setVoiceNote').textContent = !voice ? 'Este navegador no trae voz en español: se usa la del sistema.'
      : exact ? voice.name.replace(/^Microsoft /, '')
        : 'Este navegador no trae esa voz: se ajusta el tono. En Edge hay voces «Natural» de hombre y mujer.';
    $('setVoiceTry').hidden = !voice;

    // Velocidad y tono: deslizadores con lo que significa el valor en palabras.
    const speed = $('setSpeed');
    const pitch = $('setTone');
    for (const [el, range, value] of [[speed, RATE_RANGE, voiceRate()], [pitch, TONE_RANGE, voiceTone()]]) {
      el.min = range.min; el.max = range.max; el.step = range.step; el.value = value;
    }
    $('setSpeedNote').textContent = speedWords(voiceRate());
    $('setToneNote').textContent = toneWords(voiceTone());
    $('setTuneReset').hidden = voiceRate() === RATE_RANGE.normal && voiceTone() === TONE_RANGE.normal;

    const home = homeSection();
    for (const b of $('setHome').children) { b.setAttribute('aria-checked', String(b.dataset.home === home)); }

    // Instalar solo aparece cuando hay algo que hacer: el botón, o el camino a mano en iPhone.
    const standalone = window.matchMedia('(display-mode: standalone)').matches || navigator.standalone;
    const ios = /iphone|ipad|ipod/i.test(navigator.userAgent);
    $('setInstallRow').hidden = standalone || !(install.available() || ios);
    $('setInstall').hidden = !install.available();
    $('setInstallNote').textContent = install.available() ? 'Abre directo, sin barra del navegador.'
      : 'Toca Compartir y luego «Agregar a inicio».';

    // Qué es real y qué no, en una línea. El micrófono solo se menciona si falta.
    const facts = [st.realCharges ? 'Cobros reales con CoDi' : 'Cobros de demostración',
      st.voiceMode === 'onnx' ? 'voz verificada con tu huella' : 'voz simulada', helpers(st.interpreter)];
    $('setStatus').textContent = `${facts.join(' · ')}.`;
    if (!canListen) {
      const warn = document.createElement('b');
      warn.textContent = ' Este navegador no escucha: usa Chrome o Edge, o escribe.';
      $('setStatus').append(warn);
    }
  }

  function open() {
    forgetting = false;
    $('setMsg').hidden = true;
    render();
    sheet.showModal();
    // El alta de la cuenta bancaria avanza sola en el servidor: al abrir se vuelve a preguntar.
    if (bank.info() && bank.info().available) { bank.refresh().then(render); }
  }

  $('settingsBtn').addEventListener('click', open);
  $('settingsClose').addEventListener('click', () => sheet.close());
  // Tocar fuera de la hoja la cierra.
  sheet.addEventListener('click', (e) => { if (e.target === sheet) { sheet.close(); } });

  $('setSignOut').addEventListener('click', () => {
    $('setSignOut').disabled = true;
    $('setSignOut').textContent = 'Cerrando…';
    onSignOut();
  });

  $('setVoice').addEventListener('click', (e) => {
    const b = e.target.closest('[data-voice]');
    if (!b) { return; }
    setVoiceGender(b.dataset.voice);
    render();
    speak(SAMPLE, { force: true });
  });
  // Los navegadores cargan sus voces con calma: si Ajustes ya está abierto, se pone al día cuando llegan.
  if ('speechSynthesis' in window) {
    window.speechSynthesis.addEventListener('voiceschanged', () => { if (sheet.open) { render(); } });
  }
  // Al mover el deslizador se ve el valor; al soltarlo suena la muestra con el ajuste nuevo.
  $('setSpeed').addEventListener('input', (e) => {
    setVoiceRate(parseFloat(e.target.value));
    $('setSpeedNote').textContent = speedWords(voiceRate());
    $('setTuneReset').hidden = false;
  });
  $('setTone').addEventListener('input', (e) => {
    setVoiceTone(parseFloat(e.target.value));
    $('setToneNote').textContent = toneWords(voiceTone());
    $('setTuneReset').hidden = false;
  });
  for (const id of ['setSpeed', 'setTone']) {
    $(id).addEventListener('change', () => { speak(SAMPLE, { force: true }); });
  }
  $('setTuneReset').addEventListener('click', () => {
    resetVoiceTuning();
    render();
    speak(SAMPLE, { force: true });
  });
  $('setVoiceTry').addEventListener('click', () => { speak(SAMPLE, { force: true }); });
  // El botón dice qué pasa: cargando la voz, sonando, o listo para volver a probar.
  window.addEventListener('sayso:voz', (e) => {
    const { state, gender } = e.detail;
    const btn = $('setVoiceTry');
    if (state === 'idle') { delete btn.dataset.state; delete btn.dataset.gender; } else { btn.dataset.state = state; btn.dataset.gender = gender; }
    $('setVoiceTryText').textContent = state === 'loading' ? 'Cargando…' : state === 'speaking' ? 'Sonando…' : 'Probar';
  });

  $('setHome').addEventListener('click', (e) => {
    const b = e.target.closest('[data-home]');
    if (!b) { return; }
    try { localStorage.setItem(HOME_KEY, b.dataset.home); } catch (err) { /* modo privado: vale por esta vez */ }
    render();
  });

  $('setEnroll').addEventListener('click', () => { sheet.close(); onEnroll(); });
  $('setBank').addEventListener('click', () => { sheet.close(); bank.open(); });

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
