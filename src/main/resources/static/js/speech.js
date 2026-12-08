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

// Velocidad y tono con que habla el asistente. Se recuerdan en este equipo; 1 es lo normal de la voz elegida.
const RATE_KEY = 'sayso-voz-velocidad';
const TONE_KEY = 'sayso-voz-tono';
export const RATE_RANGE = { min: 0.7, max: 1.4, step: 0.05, normal: 1 };
export const TONE_RANGE = { min: 0.7, max: 1.3, step: 0.05, normal: 1 };
const clamp = (v, r) => Math.min(r.max, Math.max(r.min, Number.isFinite(v) ? v : r.normal));
function readNumber(key, range) {
  try { const raw = localStorage.getItem(key); return raw === null ? range.normal : clamp(parseFloat(raw), range); }
  catch (e) { return range.normal; /* modo privado */ }
}
let rate = readNumber(RATE_KEY, RATE_RANGE);
let tone = readNumber(TONE_KEY, TONE_RANGE);
export function voiceRate() { return rate; }
export function voiceTone() { return tone; }
export function setVoiceRate(value) {
  rate = clamp(value, RATE_RANGE);
  try { localStorage.setItem(RATE_KEY, String(rate)); } catch (e) { /* modo privado */ }
}
export function setVoiceTone(value) {
  tone = clamp(value, TONE_RANGE);
  try { localStorage.setItem(TONE_KEY, String(tone)); } catch (e) { /* modo privado */ }
}
export function resetVoiceTuning() {
  rate = RATE_RANGE.normal;
  tone = TONE_RANGE.normal;
  try { localStorage.removeItem(RATE_KEY); localStorage.removeItem(TONE_KEY); } catch (e) { /* modo privado */ }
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
  speakId++; // lo que estuviera por empezar ya no empieza
  if ('speechSynthesis' in window) { window.speechSynthesis.cancel(); }
  announce('idle');
}

// Lo que se ve mientras suena la voz: voice-live.js escucha este aviso. «loading» es desde que se pide hasta que
// el navegador empieza a hablar (las voces «Natural» de Edge bajan de internet y pueden tardar un momento).
let speakId = 0;
function announce(state) {
  window.dispatchEvent(new CustomEvent('sayso:voz', { detail: { state, gender } }));
}

/**
 * Lee el texto en voz alta; se resuelve al terminar (o a los 20 s como máximo).
 * @param {string} text
 * @param {{force?: boolean}} [opts] force: habla aunque la voz esté silenciada (el botón «Probar» de Ajustes)
 */
export function speak(text, { force = false } = {}) {
  return new Promise((resolve) => {
    if ((muted && !force) || !('speechSynthesis' in window) || !text) { resolve(); return; }
    const id = ++speakId;
    const finish = () => { if (id === speakId) { announce('idle'); } resolve(); };
    announce('loading');
    const synth = window.speechSynthesis;
    synth.cancel();
    synth.resume(); // Chrome a veces se queda en pausa tras cancelar
    const u = new SpeechSynthesisUtterance(text);
    u.lang = 'es-MX';
    const { voice, exact } = currentVoice();
    if (voice) { u.voice = voice; u.lang = voice.lang; }
    // Sin voz de ese género en el navegador: se baja o sube el tono de la que hay. Encima va lo que la persona ajustó.
    u.pitch = Math.min(2, (exact ? 1 : gender === 'male' ? 0.7 : 1.1) * tone);
    u.rate = rate;
    u.onstart = () => { if (id === speakId) { announce('speaking'); } };
    u.onend = finish;
    u.onerror = finish;
    // Chrome pierde el habla si se pide justo después de cancelar: un respiro corto lo evita.
    setTimeout(() => { if (id === speakId) { synth.speak(u); } }, 60);
    setTimeout(finish, 20000);
  });
}
