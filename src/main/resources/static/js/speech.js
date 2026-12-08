// Reconocimiento (Web Speech API) y síntesis de voz en español de México.

import { pickVoice } from './voices.js';

const SR = window.SpeechRecognition || window.webkitSpeechRecognition;

/** true si el navegador puede convertir voz a texto (Chrome, Edge). */
export const canListen = Boolean(SR);

// Silenciar la voz es un ajuste: se recuerda en este equipo.
const MUTE_KEY = 'sayso-silencio';
let muted = false;
try { muted = localStorage.getItem(MUTE_KEY) === '1'; } catch (e) { /* modo privado */ }
export function setMuted(value) {
  muted = value;
  try { if (value) { localStorage.setItem(MUTE_KEY, '1'); } else { localStorage.removeItem(MUTE_KEY); } } catch (e) { /* modo privado */ }
  if (value) { stopSpeaking(); }
}
export function isMuted() { return muted; }

// Qué voz usa el asistente: de mujer (por defecto) o de hombre. Se recuerda en este equipo.
const GENDER_KEY = 'sayso-voz';
let gender = 'female';
try { if (localStorage.getItem(GENDER_KEY) === 'male') { gender = 'male'; } } catch (e) { /* modo privado */ }
export function voiceGender() { return gender; }
export function setVoiceGender(value) {
  gender = value === 'male' ? 'male' : 'female';
  try { localStorage.setItem(GENDER_KEY, gender); } catch (e) { /* modo privado */ }
}

/** La voz elegida en este navegador: {voice, exact} (voice es null si no hay voz en español). */
export function currentVoice() {
  if (!('speechSynthesis' in window)) { return { voice: null, exact: false }; }
  return pickVoice(window.speechSynthesis.getVoices(), gender);
}

/**
 * Escucha una frase y devuelve el texto ('' si no entendió).
 * @param {(partial:string)=>void} [onPartial] texto provisional mientras habla
 */
export function listenOnce(onPartial) {
  return new Promise((resolve) => {
    const rec = new SR();
    rec.lang = 'es-MX';
    rec.interimResults = Boolean(onPartial);
    rec.maxAlternatives = 1;
    let text = '';
    let done = false;
    const finish = () => { if (!done) { done = true; clearTimeout(guard); resolve(text.trim()); } };
    rec.onresult = (e) => {
      let finalText = '';
      let partial = '';
      for (let i = 0; i < e.results.length; i++) {
        const t = e.results[i][0].transcript || '';
        if (e.results[i].isFinal) { finalText += t; } else { partial += t; }
      }
      text = finalText || partial;
      if (onPartial) { onPartial(text); }
    };
    rec.onerror = finish;
    rec.onend = finish;
    const guard = setTimeout(() => { try { rec.stop(); } catch (e) { /* ya terminó */ } }, 10000);
    try { rec.start(); } catch (e) { finish(); }
  });
}

export function stopSpeaking() {
  if ('speechSynthesis' in window) { window.speechSynthesis.cancel(); }
}

/** Lee el texto en voz alta; se resuelve al terminar (o a los 20 s como máximo). */
export function speak(text) {
  return new Promise((resolve) => {
    if (muted || !('speechSynthesis' in window) || !text) { resolve(); return; }
    window.speechSynthesis.cancel();
    const u = new SpeechSynthesisUtterance(text);
    u.lang = 'es-MX';
    const { voice, exact } = currentVoice();
    if (voice) { u.voice = voice; u.lang = voice.lang; }
    // Sin voz de ese género en el navegador: se baja o sube el tono de la que hay.
    if (!exact) { u.pitch = gender === 'male' ? 0.7 : 1.1; }
    u.rate = 0.98;
    u.onend = resolve;
    u.onerror = resolve;
    window.speechSynthesis.speak(u);
    setTimeout(resolve, 20000);
  });
}
