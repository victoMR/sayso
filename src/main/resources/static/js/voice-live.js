// El aviso a la vista de que el asistente está hablando: barras que se mueven y un texto, en el color de la voz
// elegida (mujer o hombre, los mismos de Ajustes). El color acompaña, nunca es lo único: también hay movimiento
// y palabras, y se anuncia a los lectores de pantalla.

const LABEL = { loading: 'Cargando voz…', speaking: 'Hablando' };

function paint(state, gender) {
  for (const el of document.querySelectorAll('.voice-live')) {
    el.dataset.state = state;
    el.dataset.gender = gender;
    el.hidden = state === 'idle';
    const text = el.querySelector('.voice-live-text');
    if (text) { text.textContent = LABEL[state] || ''; }
  }
  document.documentElement.dataset.voz = state === 'idle' ? '' : gender;
}

window.addEventListener('sayso:voz', (e) => paint(e.detail.state, e.detail.gender));
