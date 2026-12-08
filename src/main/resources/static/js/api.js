// Cliente del backend de SaySo. Toda llamada HTTP pasa por aquí.

export class ApiError extends Error {
  constructor(message, status, field = null) {
    super(message);
    this.status = status;
    this.field = field; // en entrar y crear cuenta: qué campo hay que corregir
  }
}

// La sesión de conversación vive en la memoria del servidor: un reinicio (o 15 minutos sin usarla) la borra y la
// pantalla que seguía abierta —el modo mostrador, por ejemplo— quedaba sin conexión para siempre. Quien arranca la
// app dice cómo abrir una nueva y aquí se repite la llamada una vez con la sesión nueva.
let renewSession = null;
let renewing = null;
export function onSessionLost(fn) { renewSession = fn; }

const SESSION_PATH = /^(\/api\/sessions\/)[^/]+(\/.*)$/;

async function renewed() {
  if (!renewing) { renewing = Promise.resolve(renewSession()).finally(() => { renewing = null; }); }
  return renewing;
}

async function request(path, options = {}, retried = false) {
  let res;
  try {
    res = await fetch(path, options);
  } catch (e) {
    throw new ApiError('No hay conexión con el servidor. Revisa que esté encendido.', 0);
  }
  let body = null;
  try { body = await res.json(); } catch (e) { /* respuesta sin cuerpo */ }
  if (!res.ok) {
    if (res.status === 401 && body && body.login) {
      // La sesión caducó o se cerró en otra pestaña: account.js manda a entrar.
      window.dispatchEvent(new Event('sayso:entrar'));
    }
    if (res.status === 404 && !retried && renewSession && SESSION_PATH.test(path)
        && body && /sesión no existe/i.test(body.error || '')) {
      let fresh = null;
      try { fresh = await renewed(); } catch (e) { /* sin servidor: el error de abajo lo dice */ }
      if (fresh) { return request(path.replace(SESSION_PATH, `$1${fresh}$2`), options, true); }
    }
    throw new ApiError(body && body.error ? body.error : 'No se pudo completar la solicitud.', res.status,
      body && body.field ? body.field : null);
  }
  return body;
}

const json = (data, method = 'POST') => ({
  method,
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(data)
});

export const api = {
  status: () => request('/api/status'),
  /** Si hay que entrar con cuenta y quién está dentro. */
  me: () => request('/api/auth/me'),
  register: (account) => request('/api/auth/register', json(account)),
  login: (email, password) => request('/api/auth/login', json({ email, password })),
  logout: () => request('/api/auth/logout', { method: 'POST' }),
  /** Abre la demo pública con su código de acceso. */
  access: (code) => request('/api/access', json({ code })),
  startSession: () => request('/api/sessions', { method: 'POST' }),

  /** Siguiente aviso sin decir, o null si no hay ninguno. */
  insight: (sessionId) => request(`/api/sessions/${sessionId}/insight`),

  say: (sessionId, text) => request(`/api/sessions/${sessionId}/utterances`, json({ text })),

  confirm(sessionId, { operationId, transcript, audio }) {
    const form = new FormData();
    form.append('operationId', operationId);
    form.append('transcript', transcript || '');
    form.append('audio', audio, 'confirmacion.wav');
    return request(`/api/sessions/${sessionId}/confirmations`, { method: 'POST', body: form });
  },

  enroll(samples) {
    const form = new FormData();
    form.append('consent', 'true');
    samples.forEach((blob, i) => form.append('audio', blob, `muestra${i + 1}.wav`));
    return request('/api/enrollment', { method: 'POST', body: form });
  },

  /** La cuenta bancaria donde el negocio recibe y en qué va su alta para CoDi. */
  receivingAccount: () => request('/api/receiving-account'),
  registerReceivingAccount: (form) => request('/api/receiving-account', json(form)),
  /** Elige cuál de las cuentas activas recibe los cobros a partir de ahora. */
  chooseReceivingAccount: (id, password) => request('/api/receiving-account/choice', json({ id, password })),

  /** Borra la huella de voz registrada. */
  forgetVoice: () => request('/api/enrollment', { method: 'DELETE' }),

  createCharge: (sessionId, amountCentavos, concept) =>
    request(`/api/sessions/${sessionId}/charges`, json({ amountCentavos, concept })),
  getCharge: (sessionId, chargeId) => request(`/api/sessions/${sessionId}/charges/${chargeId}`),
  /** Comprobante de un cobro pagado, como texto para compartir. */
  receipt: (sessionId, chargeId) =>
    request(`/api/sessions/${sessionId}/charges/${encodeURIComponent(chargeId)}/receipt`),
  /** Resumen del día para el modo mostrador. */
  counter: (sessionId) => request(`/api/sessions/${sessionId}/counter`),
  /** Catálogo y dirección de la tienda pública. */
  shop: (sessionId) => request(`/api/sessions/${sessionId}/shop`),
  addProduct: (sessionId, name, priceCentavos, stock = null) =>
    request(`/api/sessions/${sessionId}/products`, json({ name, priceCentavos, stock })),
  /** Cuántos quedan de un producto; null deja de llevar la cuenta. */
  setStock: (sessionId, productId, stock) =>
    request(`/api/sessions/${sessionId}/products/${encodeURIComponent(productId)}/stock`, json({ stock }, 'PUT')),
  removeProduct: (sessionId, productId) =>
    request(`/api/sessions/${sessionId}/products/${encodeURIComponent(productId)}`, { method: 'DELETE' }),
  /** Un cobro por varios productos; el total lo calcula el servidor. */
  cart: (sessionId, items) => request(`/api/sessions/${sessionId}/cart`, json({ items })),
  /** Cuenta dividida con propina: una parte por persona y un link para compartir. */
  bill: (sessionId, bill) => request(`/api/sessions/${sessionId}/bills`, json(bill)),
  getBill: (sessionId, token) => request(`/api/sessions/${sessionId}/bills/${token}`),
  /** Código de una parte, para cobrarla en esta pantalla. */
  billPartCharge: (sessionId, token, index) =>
    request(`/api/sessions/${sessionId}/bills/${token}/parts/${index}/charge`, { method: 'POST' }),
  /** Libreta de fiado: quién le debe cuánto al negocio. */
  tabs: (sessionId) => request(`/api/sessions/${sessionId}/tabs`),
  addTab: (sessionId, name, amountCentavos) =>
    request(`/api/sessions/${sessionId}/tabs`, json({ name, amountCentavos })),
  /** Un cobro por todo lo que debe esa persona o, con monto, por un abono. */
  tabCharge: (sessionId, tabId, amountCentavos = null) =>
    request(`/api/sessions/${sessionId}/tabs/${encodeURIComponent(tabId)}/charge`,
      amountCentavos ? json({ amountCentavos }) : { method: 'POST' }),
  /** Un abono que dio en efectivo: baja la cuenta sin generar cobro. */
  tabCash: (sessionId, tabId, amountCentavos) =>
    request(`/api/sessions/${sessionId}/tabs/${encodeURIComponent(tabId)}/payments`, json({ amountCentavos })),
  clearTab: (sessionId, tabId) =>
    request(`/api/sessions/${sessionId}/tabs/${encodeURIComponent(tabId)}`, { method: 'DELETE' }),
  /** Cooperachas abiertas, con su avance. */
  pools: (sessionId) => request(`/api/sessions/${sessionId}/pools`),
  openPool: (sessionId, title, goalCentavos) =>
    request(`/api/sessions/${sessionId}/pools`, json({ title, goalCentavos })),
  /** Un link de anticipo: monto fijo, y quien aparta deja su nombre. */
  openDeposit: (sessionId, title, fixedCentavos) =>
    request(`/api/sessions/${sessionId}/pools`, json({ title, fixedCentavos })),
  /** Pedidos de la tienda ya pagados y sin entregar. */
  orders: (sessionId) => request(`/api/sessions/${sessionId}/orders`),
  delivered: (sessionId, orderId) =>
    request(`/api/sessions/${sessionId}/orders/${encodeURIComponent(orderId)}/delivered`, { method: 'POST' }),
  /** Vendedores, cada uno con su código y lo que lleva vendido hoy. */
  sellers: (sessionId) => request(`/api/sessions/${sessionId}/sellers`),
  addSeller: (sessionId, name) => request(`/api/sessions/${sessionId}/sellers`, json({ name })),
  removeSeller: (sessionId, sellerId) =>
    request(`/api/sessions/${sessionId}/sellers/${encodeURIComponent(sellerId)}`, { method: 'DELETE' }),
  /** Tarjeta de sellos del negocio. */
  loyalty: (sessionId) => request(`/api/sessions/${sessionId}/loyalty`),
  setLoyalty: (sessionId, goal, reward) => request(`/api/sessions/${sessionId}/loyalty`, json({ goal, reward })),
  stopLoyalty: (sessionId) => request(`/api/sessions/${sessionId}/loyalty`, { method: 'DELETE' }),
  /** Avisa al cliente, en su pantalla, que ya puede pasar por su pedido. */
  orderReady: (sessionId, orderId) =>
    request(`/api/sessions/${sessionId}/orders/${encodeURIComponent(orderId)}/ready`, { method: 'POST' }),
  /** Abre o cierra la tienda: cerrada, el código abre pero nadie puede pagar. */
  setShopOpen: (sessionId, open) => request(`/api/sessions/${sessionId}/shop/open`, json({ open })),
  /** El link de la cuenta de fiado de una persona, para que ella la vea y la pague. */
  shareTab: (sessionId, tabId) =>
    request(`/api/sessions/${sessionId}/tabs/${encodeURIComponent(tabId)}/share`, { method: 'POST' }),
  /** Una venta cobrada en efectivo: se anota y no genera ningún cobro. */
  addCash: (sessionId, sale) => request(`/api/sessions/${sessionId}/cash`, json(sale)),
  removeCash: (sessionId, saleId) =>
    request(`/api/sessions/${sessionId}/cash/${encodeURIComponent(saleId)}`, { method: 'DELETE' }),
  closePool: (sessionId, token) =>
    request(`/api/sessions/${sessionId}/pools/${encodeURIComponent(token)}`, { method: 'DELETE' }),
  simulatePayment: (sessionId, chargeId) =>
    request(`/api/sessions/${sessionId}/charges/${chargeId}/simulate-payment`, { method: 'POST' })
};
