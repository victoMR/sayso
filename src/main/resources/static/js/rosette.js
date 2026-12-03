// Halo de voz: un anillo de trazos radiales, como un medidor de audio visto de frente.
// Rodea el micrófono y crece con el nivel del audio. (El archivo conserva su nombre original.)

const NS = 'http://www.w3.org/2000/svg';
const TICKS = 48;

/** Largo de cada trazo: una onda suave y repetible, para que el halo parezca una voz y no ruido. */
function tickLength(i) {
  const a = (i / TICKS) * Math.PI * 2;
  return 4.5 + 2.4 * Math.sin(a * 3) + 1.6 * Math.sin(a * 7 + 1.3) + 1.1 * Math.sin(a * 11 + 0.4);
}

/**
 * Crea el SVG del halo.
 * @param {{inner?:number, className?:string}} opts  inner: radio donde empiezan los trazos (el viewBox mide 100).
 */
export function createRosette({ inner = 38, className = 'rosette' } = {}) {
  const svg = document.createElementNS(NS, 'svg');
  svg.setAttribute('viewBox', '0 0 100 100');
  svg.setAttribute('class', className);
  svg.setAttribute('aria-hidden', 'true');
  const paths = ['', ''];
  for (let i = 0; i < TICKS; i++) {
    const a = (i / TICKS) * Math.PI * 2 - Math.PI / 2;
    const outer = Math.min(49, inner + tickLength(i));
    const p = (r) => `${(50 + r * Math.cos(a)).toFixed(2)},${(50 + r * Math.sin(a)).toFixed(2)}`;
    paths[i % 2] += `M${p(inner)}L${p(outer)}`;
  }
  paths.forEach((d, i) => {
    const path = document.createElementNS(NS, 'path');
    path.setAttribute('d', d);
    path.setAttribute('class', `ring ring-${i + 1}`);
    svg.appendChild(path);
  });
  return svg;
}

/** Enlaza el halo al nivel de audio (0..1) con una variable CSS. */
export function bindLevel(element) {
  let smooth = 0;
  return (level) => {
    smooth = smooth * 0.7 + level * 0.3;
    element.style.setProperty('--level', smooth.toFixed(3));
  };
}
