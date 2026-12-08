// Marcadores grises que laten mientras llegan los datos, para que la pantalla no se vea vacía ni salte.
// Se muestran solo en la primera carga de una lista y desaparecen cuando llegan los datos (o si fallan).

/**
 * Pone marcadores dentro de la lista si todavía no tiene nada.
 * @param {HTMLElement} list la lista o cuadrícula que se va a llenar
 * @param {{rows?: number, kind?: 'row'|'tile'}} [opts]
 * @returns {{done: () => void}} done() los quita: llámalo cuando la carga terminó, haya salido bien o mal
 */
export function showSkeleton(list, { rows = 2, kind = 'row' } = {}) {
  if (!list || list.childElementCount > 0) { return { done() { /* ya tenía contenido */ } }; }
  const tag = list.tagName === 'UL' || list.tagName === 'OL' ? 'li' : 'div';
  const made = [];
  for (let i = 0; i < rows; i += 1) {
    const el = document.createElement(tag);
    el.className = kind === 'tile' ? 'sk-tile' : 'sk-row';
    el.setAttribute('aria-hidden', 'true');
    el.innerHTML = kind === 'tile'
      ? '<span class="sk sk-block"></span><span class="sk sk-line"></span><span class="sk sk-line short"></span>'
      : '<span class="sk sk-line"></span><span class="sk sk-line short"></span>';
    made.push(el);
  }
  list.classList.add('sk-list');
  list.setAttribute('aria-busy', 'true');
  list.append(...made);
  return {
    done() {
      for (const el of made) { el.remove(); }
      list.removeAttribute('aria-busy');
      list.classList.remove('sk-list');
    }
  };
}

/**
 * Un número que todavía no llega se ve como sus cifras, vacías y en ola: «$12,500.00» → «$» + cifras que laten.
 * @param {HTMLElement} el el elemento que mostrará el número
 * @param {string} [shape] cómo se verá cuando llegue: 0 es una cifra, lo demás se respeta
 */
export function showNumberSkeleton(el, shape = '$00,000.00') {
  if (!el) { return; }
  el.classList.add('sk-num');
  el.setAttribute('aria-busy', 'true');
  el.setAttribute('aria-label', 'Cargando');
  el.replaceChildren(...[...shape].map((ch, i) => {
    const part = document.createElement('i');
    part.setAttribute('aria-hidden', 'true');
    part.style.setProperty('--i', i);
    if (ch === '0') { part.className = 'sk-d'; }
    else if (ch === '$') { part.className = 'sk-cur'; part.textContent = '$'; }
    else { part.className = 'sk-sep'; }
    return part;
  }));
}

/** Pone el número que llegó y quita las cifras en ola. */
export function setNumber(el, text) {
  el.classList.remove('sk-num');
  el.removeAttribute('aria-busy');
  el.removeAttribute('aria-label');
  el.textContent = text;
}
