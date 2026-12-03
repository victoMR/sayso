// Guía de uso: marca en el índice el capítulo que se está leyendo. Sin esto la página funciona igual.

const index = document.getElementById('guideIndex');
const links = new Map([...index.querySelectorAll('a')].map((a) => [a.getAttribute('href').slice(1), a]));
const chapters = [...links.keys()].map((id) => document.getElementById(id)).filter(Boolean);

function mark(id) {
  for (const [key, a] of links) {
    if (key === id) { a.setAttribute('aria-current', 'true'); } else { a.removeAttribute('aria-current'); }
  }
  const a = links.get(id);
  if (!a) { return; }
  // Deja a la vista el botón del capítulo actual sin mover la página.
  const left = a.offsetLeft - (index.clientWidth - a.offsetWidth) / 2;
  index.scrollTo({ left, behavior: 'auto' });
}

// El capítulo actual es el último cuyo inicio ya pasó por debajo del índice.
function current() {
  const line = index.getBoundingClientRect().bottom + 24;
  let id = '';
  for (const chapter of chapters) {
    if (chapter.getBoundingClientRect().top <= line) { id = chapter.id; }
  }
  return id;
}

let queued = false;
function onScroll() {
  if (queued) { return; }
  queued = true;
  requestAnimationFrame(() => { queued = false; mark(current()); });
}

window.addEventListener('scroll', onScroll, { passive: true });
window.addEventListener('resize', onScroll);
mark(current());
