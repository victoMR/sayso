// Punto de entrada: arranca la sesión y conecta conversación, sello de voz, reto, registro y terminal.

import { api, onSessionLost } from './api.js';
import { $, addMsg, toast, setSeal, setBalance } from './ui.js';
import { startRecorder, wait } from './audio.js';
import { canListen, listenOnce, speak, stopSpeaking, setMuted, isMuted } from './speech.js';
import { createRosette, bindLevel } from './rosette.js';
import { showChallenge, typedPhrase } from './views/challenge.js';
import { createEnrollment } from './views/enroll.js';
import { createTerminal } from './views/terminal.js';
import { createCounter } from './views/counter.js';
import { createShop } from './views/shop.js';
import { createBill } from './views/bill.js';
import { createFiado } from './views/fiado.js';
import { createPool } from './views/pool.js';
import { createDesk } from './views/desk.js';
import { createTeam } from './views/team.js';
import { createCash } from './views/cash.js';
import { createSettings, homeSection } from './views/settings.js';
import { accountName, createBank } from './views/bank.js';
import { requireAccount, signOut } from './account.js';
import './voice-live.js';

// Antes que nada: si hay que entrar con cuenta y nadie ha entrado, esta página manda a la puerta.
const account = await requireAccount();
document.documentElement.removeAttribute('data-auth');
if (account) {
  $('welcomeHello').textContent = `Hola, ${account.name.split(' ')[0]}.`;
  $('welcomeHello').hidden = false;
}

const RECORD_SECONDS_NO_STT = 5;

const state = {
  sessionId: null,
  status: null,     // StatusResponse
  pending: null,    // PendingDto de un envío esperando la voz
  mode: 'send',     // send | charge: quién manda en la conversación (enviar dinero o el negocio)
  section: 'send',  // send | charge | books | biz: la sección a la vista
  busy: false
};

const seal = $('seal');
seal.prepend(createRosette());
const sealLevel = bindLevel(seal);

const terminal = createTerminal({
  session: () => state.sessionId,
  demoPayments: () => Boolean(state.status && state.status.demoPaymentsEnabled),
  realCharges: () => Boolean(state.status && state.status.realCharges),
  onPaid: onChargePaid,
  onError: (msg) => toast(msg),
  onCash: (sale) => cash.add(sale)
});

let enrollment = null;

// ------------------------------------------------------------------ respuestas del asistente
function idleLabel() {
  if (state.pending) { return 'Toca y di la frase'; }
  return SECTIONS[state.section].mic;
}

function refreshSeal() {
  setSeal(seal, state.pending ? 'confirm' : 'idle', idleLabel());
}

// Las cuatro secciones. Cobrar es lo del momento, con el cliente enfrente; Cuentas, lo que queda abierto;
// Negocio, la tienda, el equipo y las ventas. Fuera de Enviar, la conversación es la del negocio.
const SECTIONS = {
  send:   { tab: 'tabSend',   view: 'sendView',   guide: 'enviar',  mic: 'Toca para hablar',              hint: 'O escribe aquí…' },
  charge: { tab: 'tabCharge', view: 'chargeView', guide: 'cobrar',  mic: 'Toca y di cuánto cobrar',       hint: 'O escribe: cobra 150 por tacos' },
  books:  { tab: 'tabBooks',  view: 'booksView',  guide: 'cuentas', mic: 'Toca y di a quién le apuntas',  hint: 'O escribe: apúntale 80 a doña Mari' },
  biz:    { tab: 'tabBiz',    view: 'bizView',    guide: 'negocio', mic: 'Toca y pregunta por tu negocio', hint: 'O escribe: ¿cuánto vendí hoy?' }
};

/** true si ese elemento está a la vista (su sección y su pestaña están abiertas). */
const visible = (id) => $(id).offsetParent !== null;

const REPORT_TITLES = { SALES: 'Ventas de hoy', PENDING_CHARGES: 'Cobros sin pagar', CLOSE_DAY: 'Corte del día' };

function reportRow(label, detail, amount) {
  const li = document.createElement('li');
  const left = document.createElement('span');
  left.textContent = label;
  if (detail) {
    const small = document.createElement('small');
    small.textContent = detail;
    left.appendChild(small);
  }
  const right = document.createElement('b');
  right.textContent = amount;
  li.append(left, right);
  return li;
}

/** Cobros recurrentes: la misma lista que el asistente dice, en la tarjeta de la caja. */
function showRecurring(list) {
  showSales();
  $('rpTitle').textContent = 'Cobros recurrentes';
  $('rpTotal').textContent = String(list.length);
  $('rpCount').textContent = list.length === 1 ? 'cobro programado' : 'cobros programados';
  $('rpConcepts').replaceChildren(...list.map(
    (r) => reportRow(r.concept || 'Sin concepto', `${r.frequency} · ${r.when}`, r.amountDisplay)));
  $('rpPendingHead').hidden = true;
  $('rpPending').replaceChildren();
  $('rpNote').textContent = list.length === 0
    ? 'Para programar uno di: «cobra 200 pesos cada semana por clases».'
    : 'Te aviso el día que toque. Para quitar uno di: «quita el cobro recurrente de…».';
  $('report').hidden = false;
}

/** Caja que habla: muestra en pantalla las mismas cifras que el asistente dice. */
function showReport(report) {
  showSales();
  const onlyPending = report.kind === 'PENDING_CHARGES';
  $('rpTitle').textContent = REPORT_TITLES[report.kind] || 'Tu caja';
  $('rpTotal').textContent = onlyPending ? report.pendingDisplay : report.totalDisplay;
  const n = onlyPending ? report.pendingCount : report.salesCount;
  const noun = onlyPending ? (n === 1 ? 'cobro sin pagar' : 'cobros sin pagar') : (n === 1 ? 'venta cobrada' : 'ventas cobradas');
  $('rpCount').textContent = `${n} ${noun}`;
  $('rpConcepts').replaceChildren(...(onlyPending ? [] : report.byConcept.map(
    (c) => reportRow(c.concept, c.count === 1 ? '1 venta' : `${c.count} ventas`, c.totalDisplay))));
  const pendingRows = report.pending.map((p) => reportRow(p.concept || 'Sin concepto',
    p.minutesAgo < 1 ? 'hace un momento' : `hace ${p.minutesAgo} min`, p.amountDisplay));
  $('rpPendingHead').hidden = onlyPending || report.pendingCount === 0;
  $('rpPendingHead').textContent = `Sin pagar · ${report.pendingDisplay}`;
  $('rpPending').replaceChildren(...pendingRows);
  $('rpNote').textContent = report.expiredCount > 0
    ? (report.expiredCount === 1 ? '1 cobro venció sin pagarse.' : `${report.expiredCount} cobros vencieron sin pagarse.`)
    : '';
  $('report').hidden = false;
}

/** Tarjeta del escudo anti-fraude: qué envío está en pausa y por qué. */
function showRisk(risk) {
  $('risk').hidden = !risk;
  if (!risk) { return; }
  if (state.mode !== 'send') { setMode('send'); }
  $('riskAmount').textContent = risk.amountDisplay;
  $('riskRecipient').textContent = risk.recipient;
  const list = $('riskReasons');
  list.replaceChildren(...risk.reasons.map((reason) => {
    const li = document.createElement('li');
    li.textContent = reason;
    return li;
  }));
}

/** Aplica un ReplyDto del backend a toda la interfaz. */
function render(reply, { log = true } = {}) {
  state.pending = reply.pending || null;
  setBalance(reply.balanceDisplay);
  if (log && reply.say) {
    const approved = reply.outcome === 'APPROVED';
    // Lo que hizo la IA siempre se puede leer: se marca la respuesta que entendió Claude.
    addMsg(reply.say, approved ? 'ok' : 'bot', reply.understoodBy && reply.understoodBy !== 'reglas' ? 'Entendido con IA' : '');
    if (state.mode === 'charge' && !reply.charge && !reply.report && !reply.recurring) { toast(reply.say, 5000); }
  }
  if (state.pending && state.mode !== 'send') { setMode('send'); }
  showChallenge(state.pending, { typed: !canListen, onExpire: onChallengeExpired });
  showInsight(reply.insight || null);
  showRisk(reply.risk || null);
  if (reply.report) { showReport(reply.report); }
  else if (reply.recurring) { showRecurring(reply.recurring); }
  else if (reply.charge) { $('report').hidden = true; }
  if (reply.charge) { showCharge(reply.charge); }
  // Lo que cambió por voz (un producto, una deuda, la tienda cerrada) debe verse donde esté a la vista.
  if (state.sessionId) { refreshVisible(); }
  if (state.sessionId) { desk.refresh(); }
  $('suggestions').hidden = Boolean(state.pending) || Boolean(reply.risk) || $('log').children.length > 2;
  // Una tarjeta que aparece le quita alto a la conversación: el último mensaje debe seguir a la vista.
  $('log').scrollTop = $('log').scrollHeight;
  refreshSeal();
}

function onChallengeExpired() {
  if (!state.pending) { return; }
  state.pending = null;
  showChallenge(null, {});
  addMsg('El tiempo para confirmar terminó. No se movió dinero.', 'err');
  refreshSeal();
}

// ------------------------------------------------------------------ avisos que se adelantan
const INSIGHT_EVERY_MS = 20000;

/** Una línea bajo el saldo; si el aviso propone un envío, el botón dicta esa orden. */
function showInsight(insight) {
  $('insight').hidden = !insight;
  if (!insight) { return; }
  $('insightText').textContent = insight.text;
  $('insightGo').hidden = !insight.action;
  $('insightGo').textContent = insight.kind === 'RECURRING_DUE' ? 'Cobrar' : 'Enviar';
  $('insightGo').dataset.say = insight.action || '';
}

/** Pregunta al servidor si hay algo nuevo que avisar. Nunca interrumpe: solo cuando no pasa nada. */
async function nextInsight() {
  if (!state.sessionId || state.busy || state.pending || !$('risk').hidden) { return null; }
  try { return await api.insight(state.sessionId); } catch (e) { return null; }
}

async function refreshBalance() {
  try {
    // Consulta de saldo: no cambia el estado del diálogo.
    const reply = await api.say(state.sessionId, 'saldo');
    setBalance(reply.balanceDisplay);
  } catch (e) { /* se actualizará en el siguiente turno */ }
}

async function announceInsight() {
  if (counter.isOpen()) { return; } // en modo mostrador, los avisos los atiende el mostrador
  const insight = await nextInsight();
  if (!insight || state.busy || state.pending) { return; }
  showInsight(insight);
  addMsg(insight.text, 'bot');
  // Solo un pago recibido se dice en voz alta: es la noticia que importa sin mirar la pantalla. Los demás
  // avisos (costumbres, cobros por vencer, límite) se quedan escritos; leídos uno tras otro, cansan.
  if (insight.kind !== 'PAYMENT_RECEIVED') { return; }
  refreshBalance();
  if (!(window.speechSynthesis && window.speechSynthesis.speaking)) { speak(insight.text); }
}

$('insightGo').addEventListener('click', async () => {
  const say = $('insightGo').dataset.say;
  if (!say || state.busy) { return; }
  setBusy(true);
  try { await sendText(say); } catch (err) { addMsg(err.message, 'err'); } finally { setBusy(false); }
});

async function onChargePaid(charge) {
  // El servidor redacta el aviso («Te pagaron 150 pesos por tacos.»); si no llega, se dice lo básico.
  const insight = await nextInsight();
  const paid = insight && insight.kind === 'PAYMENT_RECEIVED';
  if (insight && !paid) { showInsight(insight); addMsg(insight.text, 'bot'); }
  const say = paid ? insight.text : `Recibiste ${charge.amountDisplay}.`;
  toast(say);
  addMsg(say, 'ok');
  await refreshBalance();
  await speak(say);
}

// ------------------------------------------------------------------ hablar y escribir
async function sendText(text) {
  if (!text) { addMsg('No te escuché. Intenta de nuevo o escribe abajo.', 'err'); return; }
  addMsg(text, 'me');
  const reply = await api.say(state.sessionId, text);
  render(reply);
  if (reply.say && /registra(r)? tu voz/i.test(reply.say) && state.status && !state.status.enrolled) {
    enrollment.open();
    return;
  }
  speak(reply.say); // sin await: hablar no bloquea los botones
}

async function confirmWithVoice() {
  const pending = state.pending;
  const recorder = await startRecorder(sealLevel);
  setSeal(seal, 'listening', 'Escuchando… di la frase');
  let transcript = '';
  try {
    if (canListen) {
      transcript = await listenOnce((p) => { $('partial').textContent = p; });
      await wait(250); // el final de la frase también cuenta para la voz
    } else {
      for (let s = RECORD_SECONDS_NO_STT; s > 0; s--) {
        setSeal(seal, 'listening', `Grabando… di la frase (${s})`);
        await wait(1000);
      }
      transcript = typedPhrase();
    }
  } catch (e) {
    await recorder.cancel();
    throw e;
  }
  const audio = await recorder.stop();
  $('partial').textContent = '';
  setSeal(seal, 'busy', 'Verificando tu voz…');
  addMsg(transcript || '(audio de confirmación)', 'me');
  const reply = await api.confirm(state.sessionId, { operationId: pending.operationId, transcript, audio });
  render(reply);
  speak(reply.say); // sin await: hablar no bloquea los botones
}

async function onMic() {
  if (state.busy) { return; }
  stopSpeaking();
  setBusy(true);
  try {
    if (state.pending) {
      await confirmWithVoice();
    } else if (canListen) {
      setSeal(seal, 'listening', 'Escuchando…');
      const text = await listenOnce((p) => { $('partial').textContent = p; });
      $('partial').textContent = '';
      setSeal(seal, 'busy', 'Pensando…');
      await sendText(text);
    } else {
      toast('Este navegador no reconoce voz. Usa Chrome o Edge, o escribe abajo.');
    }
  } catch (e) {
    addMsg(micError(e), 'err');
  } finally {
    $('partial').textContent = '';
    setBusy(false);
  }
}

function micError(e) {
  if (e && (e.name === 'NotAllowedError' || e.name === 'SecurityError')) {
    return 'Permite el micrófono en el navegador para poder hablar.';
  }
  if (e && e.name === 'NotFoundError') { return 'No encontré un micrófono conectado.'; }
  return (e && e.message) || 'Ocurrió un error.';
}

function setBusy(busy) {
  state.busy = busy;
  $('micBtn').disabled = busy;
  if (!busy) { refreshSeal(); }
}

// ------------------------------------------------------------------ pestañas
// Al recargar la página se vuelve a donde se estaba (sección y pestaña de dentro). Vive en sessionStorage:
// una visita nueva sigue abriendo donde diga Ajustes.
const VIEW_KEY = 'sayso-vista';
const savedView = (() => {
  try {
    const v = JSON.parse(sessionStorage.getItem(VIEW_KEY));
    if (v && typeof v.section === 'string' && SECTIONS[v.section]) {
      return { section: v.section, panels: v.panels && typeof v.panels === 'object' ? v.panels : {} };
    }
  } catch (e) { /* sin almacenamiento o dato roto: se abre en el inicio de siempre */ }
  return null;
})();
const openPanels = savedView ? { ...savedView.panels } : {};

function rememberView() {
  try { sessionStorage.setItem(VIEW_KEY, JSON.stringify({ section: state.section, panels: openPanels })); }
  catch (e) { /* modo privado */ }
}

function setSection(section) {
  state.section = section;
  rememberView();
  state.mode = section === 'send' ? 'send' : 'charge';
  const names = Object.keys(SECTIONS);
  for (const name of names) {
    $(SECTIONS[name].tab).setAttribute('aria-selected', String(name === section));
    $(SECTIONS[name].view).hidden = name !== section;
  }
  document.querySelector('.segmented').style.setProperty('--at', names.indexOf(section));
  $('textInput').placeholder = SECTIONS[section].hint;
  // La ayuda abre la guía en el capítulo de esta sección.
  $('helpLink').href = `guia.html#${SECTIONS[section].guide}`;
  if (!state.busy) { refreshSeal(); }
  if (state.sessionId) { refreshVisible(); }
}

/** Compatibilidad con lo que solo distingue enviar de cobrar. */
function setMode(mode) { setSection(mode); }

/** Abre una pestaña dentro de su sección. */
function selectTab(nav, panel) {
  for (const t of $(nav).children) {
    t.setAttribute('aria-selected', String(t.dataset.panel === panel));
    $(t.dataset.panel).hidden = t.dataset.panel !== panel;
  }
  openPanels[nav] = panel;
  rememberView();
}

/** Pone al día lo que esté a la vista en este momento. */
function refreshVisible() {
  if (visible('shopPanel') || state.section === 'biz') { shop.refresh(); }
  if (visible('fiadoPanel')) { fiado.refresh(); }
  if (visible('poolPanel')) { pool.refresh(); }
  if (visible('depositPanel')) { deposit.refresh(); }
}

/** Un cobro siempre se enseña en Cobrar, se haya generado donde se haya generado. */
function showCharge(charge) {
  if (state.section !== 'charge') { setSection('charge'); }
  terminal.show(charge);
}

/** Los reportes de la caja viven en Negocio, en Ventas. */
function showSales() {
  if (state.section !== 'biz') { setSection('biz'); }
  selectTab('bizTabs', 'salesPanel');
}

function syncMute() {
  $('muteBtn').setAttribute('aria-pressed', String(isMuted()));
  $('muteBtn').setAttribute('aria-label', isMuted() ? 'Activar la voz del asistente' : 'Silenciar la voz del asistente');
}

// ------------------------------------------------------------------ arranque
// Si el servidor se reinició y ya no conoce esta sesión, se abre otra sin que la persona haga nada.
onSessionLost(async () => {
  if (!state.sessionId) { return null; } // aún no se había empezado: nada que renovar
  const reply = await api.startSession();
  state.sessionId = reply.sessionId;
  return reply.sessionId;
});

/** Pone la app a la vista en la sección y pestañas guardadas, sin esperar al servidor. */
function showSavedView() {
  $('welcome').hidden = true;
  $('main').hidden = false;
  setSection(savedView.section);
  for (const [nav, panel] of Object.entries(savedView.panels)) {
    const tabs = $(nav) ? [...$(nav).children] : [];
    if (tabs.some((t) => t.dataset.panel === panel)) { selectTab(nav, panel); }
  }
}

/** @param {boolean} auto true al recargar: se vuelve a entrar solo y sin que el asistente hable. */
async function start(auto = false) {
  $('startBtn').disabled = true;
  $('startBtn').textContent = 'Conectando…';
  if (auto) { showSavedView(); } // sin pasar por la pantalla de inicio mientras conecta
  try {
    if (!$('accessBox').hidden) { await api.access($('accessCode').value.trim()); }
    state.status = await api.status();
    if (state.status.accessRequired) {
      // Demo pública: la API no responde hasta que se escribe el código.
      $('accessBox').hidden = false;
      $('startBtn').disabled = false;
      $('startBtn').textContent = 'Entrar';
      $('welcome').hidden = false;
      $('main').hidden = true;
      $('accessCode').focus();
      return;
    }
    $('accessBox').hidden = true;
    $('demoChip').hidden = state.status.voiceMode === 'onnx';
    $('realChip').hidden = !state.status.realCharges;
    if (state.status.realCharges) {
      // La API de cobros no da saldo ni envíos: se dice a la vista qué es real y qué no.
      $('balanceLabel').textContent = 'Saldo de demostración';
      $('balanceNote').textContent = 'Cobrar genera cobros CoDi reales. Enviar y el saldo son de demostración.';
    }
    const reply = await api.startSession();
    state.sessionId = reply.sessionId;
    $('welcome').hidden = true;
    $('main').hidden = false;
    $('settingsBtn').hidden = false;
    $('helpLink').hidden = false;
    // Instalada como app abre directo en Cobrar: es lo que se usa en el mostrador. Si no, donde diga Ajustes.
    const wanted = new URLSearchParams(location.search).get('modo') === 'cobrar' ? 'charge'
      : savedView ? savedView.section : homeSection();
    setSection(wanted);
    if (savedView) {
      // Las pestañas de dentro (Fiado, Cooperacha, Ventas…) vuelven a como estaban.
      for (const [nav, panel] of Object.entries(savedView.panels)) {
        const tabs = $(nav) ? [...$(nav).children] : [];
        if (tabs.some((t) => t.dataset.panel === panel)) { selectTab(nav, panel); }
      }
      refreshVisible();
    }
    if (state.status.voiceMode !== 'onnx') {
      setBalance(reply.balanceDisplay, 'Modo demo: la verificación de voz es simulada. No usar con dinero real.');
    }
    enrollment = createEnrollment({
      needed: state.status.minEnrollSamples,
      onEnrolled: async (say) => {
        state.status.enrolled = true;
        $('enrollPrompt').hidden = true;
        addMsg(say, 'ok');
        await speak(say);
      }
    });
    $('enrollPrompt').hidden = state.status.enrolled;
    if (state.status.realCharges) {
      // Con cobros reales hace falta una cuenta donde recibirlos: se pide una vez, al entrar.
      const money = await bank.refresh();
      let asked = false;
      try { asked = sessionStorage.getItem('sayso-banco') === '1'; } catch (e) { /* modo privado */ }
      if (money && money.canEdit && !money.account && state.status.enrolled && !asked) {
        try { sessionStorage.setItem('sayso-banco', '1'); } catch (e) { /* modo privado */ }
        bank.open();
      }
    }
    if (!canListen) {
      addMsg('Este navegador no reconoce voz (usa Chrome o Edge). Puedes escribir tus instrucciones.', 'err');
    }
    render(reply);
    setInterval(announceInsight, INSIGHT_EVERY_MS);
    if (!state.status.enrolled) {
      enrollment.open();
    } else {
      if (!auto) { speak(reply.say); } // sin await: hablar no bloquea los botones; al recargar, en silencio
    }
  } catch (e) {
    $('startBtn').disabled = false;
    $('startBtn').textContent = $('accessBox').hidden ? 'Reintentar' : 'Entrar';
    $('welcome').hidden = false;
    $('main').hidden = true;
    toast(e.message || 'No se pudo iniciar.');
  }
}

$('startBtn').addEventListener('click', () => start());
$('accessCode').addEventListener('keydown', (e) => { if (e.key === 'Enter') { start(); } });
$('micBtn').addEventListener('click', onMic);
for (const name of Object.keys(SECTIONS)) {
  $(SECTIONS[name].tab).addEventListener('click', () => setSection(name));
}
$('enrollPrompt').addEventListener('click', () => enrollment && enrollment.open());

// ------------------------------------------------------------------ dónde recibes
let bankTimer = 0;
const bank = createBank({
  defaultHolder: account ? account.name : '',
  onChange: (money) => {
    // El aviso en Cobrar sale mientras no haya una cuenta activa recibiendo.
    const now = money && money.available ? money.state : 'active';
    // Mientras haya una cuenta en trámite se vuelve a preguntar cada minuto: el aviso cambia solo.
    const waiting = Boolean(money && (money.accounts || []).some((a) => a.status === 'PENDING' || a.status === 'PROCESSING'));
    clearTimeout(bankTimer);
    if (waiting) { bankTimer = setTimeout(() => bank.refresh(), 60000); }
    // Una cuenta que se activó después: no recibe sola, se pregunta.
    const ready = money && money.available ? money.ready : null;
    $('bankPrompt').hidden = now === 'active' && !ready;
    const text = $('bankPromptText');
    text.textContent = '';
    const lead = document.createElement('b');
    lead.textContent = ready ? `${accountName(ready)} ya está activa` : now === 'pending' ? 'Tu cuenta está en trámite'
      : now === 'error' ? 'Tu cuenta no se pudo dar de alta' : 'Di dónde recibes';
    text.append(lead, ready ? ': elige si recibes ahí' : now === 'pending' ? ': Banxico tarda hasta 5 días hábiles'
      : now === 'error' ? ': revísala para poder cobrar' : ' para poder cobrar');
  }
});
$('bankPrompt').addEventListener('click', () => bank.open());

for (const [id, phrase] of [['riskStop', 'mejor no'], ['riskGo', 'sí, continuar']]) {
  $(id).addEventListener('click', async () => {
    if (state.busy) { return; }
    setBusy(true);
    try { await sendText(phrase); } catch (e) { addMsg(e.message, 'err'); } finally { setBusy(false); }
  });
}

$('rpClose').addEventListener('click', () => { $('report').hidden = true; });
for (const id of ['deskAsk', 'chargeAsk']) {
  $(id).addEventListener('click', async (e) => {
    const b = e.target.closest('[data-say]');
    if (!b || state.busy) { return; }
    setBusy(true);
    try { await sendText(b.dataset.say); } catch (err) { addMsg(err.message, 'err'); } finally { setBusy(false); }
  });
}

$('chCancel').addEventListener('click', async () => {
  if (state.busy) { return; }
  setBusy(true);
  try { await sendText('cancelar'); } catch (e) { addMsg(e.message, 'err'); } finally { setBusy(false); }
});

$('suggestions').addEventListener('click', async (e) => {
  const b = e.target.closest('[data-say]');
  if (!b || state.busy) { return; }
  setBusy(true);
  try { await sendText(b.dataset.say); } catch (err) { addMsg(err.message, 'err'); } finally { setBusy(false); }
});

$('textForm').addEventListener('submit', async (e) => {
  e.preventDefault();
  const text = $('textInput').value.trim();
  if (state.busy || !text) { return; }
  $('textInput').value = '';
  stopSpeaking();
  setBusy(true);
  try { await sendText(text); } catch (err) { addMsg(err.message, 'err'); } finally { setBusy(false); }
});

$('muteBtn').addEventListener('click', () => {
  setMuted(!isMuted());
  syncMute();
});
syncMute();

document.addEventListener('keydown', (e) => terminal.onKey(e));

// ------------------------------------------------------------------ Cobrar: monto, productos o cuenta
const shop = createShop({
  session: () => state.sessionId,
  onCharge: showCharge,
  onError: (msg) => toast(msg),
  onShop: (catalog) => {
    // Sin productos no hay tienda que compartir: Negocio lo dice y manda a agregarlos.
    const has = catalog.products.length > 0;
    for (const el of document.querySelectorAll('[data-needs-catalog]')) { el.hidden = has; }
    team.refresh(catalog);
  },
  onCash: (sale) => cash.add(sale)
});

const cash = createCash({
  session: () => state.sessionId,
  onError: (msg) => toast(msg)
});

const team = createTeam({
  session: () => state.sessionId,
  onError: (msg) => toast(msg)
});

const desk = createDesk({
  session: () => state.sessionId,
  onError: (msg) => toast(msg, 6000)
});

createBill({
  session: () => state.sessionId,
  demoPayments: () => Boolean(state.status && state.status.demoPaymentsEnabled),
  realCharges: () => Boolean(state.status && state.status.realCharges),
  onPaid: onChargePaid,
  onError: (msg) => toast(msg)
});

for (const nav of ['chargeTabs', 'booksTabs', 'bizTabs']) {
  $(nav).addEventListener('click', (e) => {
    const tab = e.target.closest('[data-panel]');
    if (!tab) { return; }
    selectTab(nav, tab.dataset.panel);
    refreshVisible();
    // Solo se desliza la propia barra, y solo si no caben todas las pestañas: scrollIntoView movía también la vista.
    const bar = $(nav);
    if (bar.scrollWidth > bar.clientWidth) {
      bar.scrollTo({ left: tab.offsetLeft - (bar.clientWidth - tab.offsetWidth) / 2, behavior: 'smooth' });
    }
  });
}

// Desde Negocio, sin catálogo: el botón lleva a donde se agregan los productos.
document.addEventListener('click', (e) => {
  if (!e.target.closest('[data-go-products]')) { return; }
  setSection('charge');
  selectTab('chargeTabs', 'shopPanel');
  refreshVisible();
});

const fiado = createFiado({
  session: () => state.sessionId,
  onCharge: showCharge,
  onError: (msg) => toast(msg)
});

const pool = createPool({
  session: () => state.sessionId,
  onError: (msg) => toast(msg)
});

const deposit = createPool({
  session: () => state.sessionId,
  onError: (msg) => toast(msg),
  deposit: true
});

// ------------------------------------------------------------------ instalar como app
let installPrompt = null;
window.addEventListener('beforeinstallprompt', (e) => {
  e.preventDefault();
  installPrompt = e;
  $('installBtn').hidden = false;
});
window.addEventListener('appinstalled', () => { installPrompt = null; $('installBtn').hidden = true; });
async function installApp() {
  if (!installPrompt) { return; }
  installPrompt.prompt();
  await installPrompt.userChoice;
  installPrompt = null;
  $('installBtn').hidden = true;
}
$('installBtn').addEventListener('click', installApp);

// ------------------------------------------------------------------ ajustes
createSettings({
  status: () => state.status,
  account: () => account,
  onSignOut: () => {
    try { sessionStorage.removeItem(VIEW_KEY); } catch (e) { /* modo privado */ }
    return signOut();
  },
  onEnroll: () => enrollment && enrollment.open(),
  onForgotten: () => {
    state.status.enrolled = false;
    $('enrollPrompt').hidden = false;
  },
  bank: { info: () => bank.info(), refresh: () => bank.refresh(), open: () => bank.open() },
  install: { available: () => Boolean(installPrompt), run: installApp }
});
// Safari en iPhone no ofrece el aviso de instalación: se explica el camino a mano.
$('installHint').hidden = !(/iphone|ipad|ipod/i.test(navigator.userAgent)
  && !window.matchMedia('(display-mode: standalone)').matches && !navigator.standalone);

const counter = createCounter({
  session: () => state.sessionId,
  onOther: (insight) => { showInsight(insight); addMsg(insight.text, 'bot'); },
  onPaid: () => { refreshBalance(); }
});

// Al recargar con la app ya abierta en esta pestaña no se vuelve a pedir «Empezar»: se entra y se queda donde estaba.
// Va al final del módulo para que todo lo que usa la app ya esté creado.
if (savedView) { start(true); }
