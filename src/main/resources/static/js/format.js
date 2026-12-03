// Formato de dinero y montos. Todo el dinero viaja en centavos enteros (sin punto flotante).

const mxn = new Intl.NumberFormat('es-MX', { style: 'currency', currency: 'MXN' });

export function money(centavos) {
  return mxn.format(Math.trunc(centavos) / 100);
}

/** "150", "150.5", "1,250.50", "$ 80" -> centavos; null si no es un monto válido. */
export function parseCentavos(text) {
  const clean = String(text || '').replace(/[$\s,]/g, '');
  const m = /^(\d{1,9})(?:\.(\d{1,2}))?$/.exec(clean);
  if (!m) { return null; }
  const cents = m[2] ? (m[2].length === 1 ? Number(m[2]) * 10 : Number(m[2])) : 0;
  return Number(m[1]) * 100 + cents;
}

/** Segundos que faltan hasta un instante ISO-8601 (nunca negativo). */
export function secondsUntil(iso) {
  const ms = Date.parse(iso) - Date.now();
  return Number.isFinite(ms) ? Math.max(0, Math.ceil(ms / 1000)) : 0;
}

export function clock(seconds) {
  const m = Math.floor(seconds / 60);
  const s = String(seconds % 60).padStart(2, '0');
  return `${m}:${s}`;
}
