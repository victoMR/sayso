// Registro de la huella de voz: consentimiento explícito y N muestras grabadas.

import { $ } from '../ui.js';
import { api } from '../api.js';
import { startRecorder, wait } from '../audio.js';
import { createRosette, bindLevel } from '../rosette.js';
import { speak } from '../speech.js';

const PHRASES = [
  'Mi voz es mi llave para pagar con seguridad.',
  'Confirmo mis pagos con mi propia voz, código uno dos tres cuatro.',
  'Hoy quiero enviar y recibir dinero de forma segura.',
  'Solo yo puedo autorizar los movimientos de mi cuenta.',
  'Confirmo, código cinco seis siete ocho nueve.'
];
const SECONDS = 4;

/**
 * @param {{needed:number, onEnrolled:(say:string)=>void}} opts
 * @returns {{open:()=>void}}
 */
export function createEnrollment({ needed, onEnrolled }) {
  const sheet = $('enrollSheet');
  const seal = $('enrollSeal');
  seal.appendChild(createRosette({ inner: 34 }));
  const level = bindLevel(seal);
  let samples = [];
  let recording = false;

  function render() {
    const have = samples.length;
    $('enrollNeeded').textContent = String(needed);
    $('enrollPhrase').textContent = `“${PHRASES[have % PHRASES.length]}”`;
    const steps = $('enrollSteps');
    steps.textContent = '';
    for (let i = 0; i < needed; i++) {
      const li = document.createElement('li');
      li.className = i < have ? 'done' : (i === have ? 'now' : '');
      li.setAttribute('aria-label', `Muestra ${i + 1}${i < have ? ': lista' : ''}`);
      steps.appendChild(li);
    }
    if (!recording) {
      $('enrollBtn').textContent = `Grabar muestra ${have + 1} de ${needed}`;
      $('enrollBtn').disabled = !$('consent').checked;
    }
  }

  async function record() {
    recording = true;
    const btn = $('enrollBtn');
    btn.disabled = true;
    try {
      const rec = await startRecorder(level);
      seal.dataset.state = 'listening';
      for (let s = SECONDS; s > 0; s--) {
        btn.textContent = `Grabando… lee la frase (${s})`;
        await wait(1000);
      }
      samples.push(await rec.stop());
      seal.dataset.state = 'idle';
      if (samples.length >= needed) {
        btn.textContent = 'Guardando tu voz…';
        seal.dataset.state = 'busy';
        const result = await api.enroll(samples);
        samples = [];
        sheet.close();
        onEnrolled(result.say);
        return;
      }
      $('enrollMsg').textContent = `Muestra ${samples.length} lista. Sigue con la siguiente frase.`;
    } catch (e) {
      samples = [];
      $('enrollMsg').textContent = `${e.message || 'No se pudo grabar.'} Empieza de nuevo.`;
    } finally {
      recording = false;
      seal.dataset.state = 'idle';
      render();
    }
  }

  $('consent').addEventListener('change', render);
  $('enrollBtn').addEventListener('click', record);
  $('enrollLater').addEventListener('click', () => sheet.close());

  return {
    open() {
      $('enrollMsg').textContent = '';
      render();
      sheet.showModal();
      speak('Primero registra tu voz. Será la llave para confirmar tus envíos.');
    }
  };
}
