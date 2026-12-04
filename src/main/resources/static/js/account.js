// La cuenta con la que se entra a la app: a dónde mandar a quien no ha entrado y cómo salir.

import { api } from './api.js';

const KNOWN_KEY = 'sayso-cuenta';

/** Este equipo ya entró alguna vez: la próxima vez va directo a «Entrar», no a la presentación. */
export function rememberAccount() {
  try { localStorage.setItem(KNOWN_KEY, '1'); } catch (e) { /* modo privado */ }
}

function known() {
  try { return localStorage.getItem(KNOWN_KEY) === '1'; } catch (e) { return false; }
}

/** La app, conservando «?modo=cobrar» si venía de la app instalada. */
export function appUrl() {
  const modo = new URLSearchParams(location.search).get('modo');
  return modo === 'cobrar' ? './?modo=cobrar' : './';
}

function doorUrl(page) {
  const modo = new URLSearchParams(location.search).get('modo');
  return modo === 'cobrar' ? `${page}?modo=cobrar` : page;
}

/** Manda a entrar. Quien nunca ha entrado en este equipo ve primero qué es SaySo. */
export function goToDoor() {
  location.replace(doorUrl(known() ? 'entrar.html' : 'conoce.html'));
}

/**
 * Para la app: devuelve quién entró ({name, email}) o null si esta instalación no pide cuenta.
 * Si hace falta entrar, manda a la puerta y no regresa.
 */
export async function requireAccount() {
  let me;
  try {
    me = await api.me();
  } catch (e) {
    return null; // sin servidor: la app enseña su propio aviso al tocar «Empezar»
  }
  if (me.required && !me.signedIn) {
    goToDoor();
    return new Promise(() => {});
  }
  if (!me.signedIn) { return null; }
  rememberAccount();
  return { name: me.name, email: me.email };
}

// Cualquier respuesta «inicia sesión» de la API (la sesión caducó) lleva de vuelta a la puerta.
window.addEventListener('sayso:entrar', goToDoor);

export async function signOut() {
  try { await api.logout(); } catch (e) { /* aunque falle la red, se sale de esta pantalla */ }
  location.replace('entrar.html');
}
