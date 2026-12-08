// Elegir la voz del asistente entre las que trae el navegador: la más natural en español y del género que
// pida la persona. Solo lógica pura (sin tocar window) para poder probarla con voces de mentira.

const FEMALE = ['dalia', 'paloma', 'sabina', 'helena', 'laura', 'elvira', 'elena', 'lucia', 'monica', 'paulina',
  'angelica', 'marisol', 'sofia', 'camila', 'valentina', 'salome', 'ximena', 'ramona', 'esperanza', 'maria',
  'carolina', 'catalina', 'margarita', 'belen', 'nuria', 'abril', 'alba', 'estrella', 'marina', 'luciana',
  'isabella', 'lupe', 'larissa', 'francisca', 'jimena', 'natalia', 'ana', 'rosa', 'google'];
const MALE = ['jorge', 'raul', 'pablo', 'diego', 'carlos', 'juan', 'enrique', 'alvaro', 'gonzalo', 'andres',
  'pedro', 'miguel', 'tomas', 'luciano', 'jose', 'hector', 'emilio', 'alonso', 'arnau', 'dario', 'jaime',
  'ricardo', 'manuel', 'mateo', 'santiago', 'leandro', 'jesus', 'felipe', 'sergio', 'lorenzo', 'federico'];

const strip = (s) => String(s || '').normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase();

/** 'female', 'male' o '' si el nombre de la voz no lo dice. */
export function genderOf(voice) {
  const words = strip(voice.name).split(/[^a-z]+/).filter(Boolean);
  if (words.some((w) => MALE.includes(w))) { return 'male'; }
  if (words.some((w) => FEMALE.includes(w))) { return 'female'; }
  return '';
}

/** Cuánto suena de natural: las voces «Natural»/«Neural» de Edge y las «Premium» de Apple van primero. */
export function quality(voice) {
  const name = strip(voice.name);
  const lang = String(voice.lang || '').replace('_', '-').toLowerCase();
  let score = 0;
  if (/natural|neural/.test(name)) { score += 100; }
  if (/premium|enhanced|siri|mejorada/.test(name)) { score += 60; }
  if (/online/.test(name)) { score += 40; }
  if (/google/.test(name)) { score += 30; }
  if (voice.localService === false) { score += 10; }
  if (lang === 'es-mx') { score += 20; } else if (lang === 'es-us') { score += 12; } else if (lang === 'es-419') { score += 10; }
  else if (lang.startsWith('es')) { score += 2; }
  return score;
}

/** Las voces en español, de más a menos natural. */
export function spanishVoices(voices) {
  return voices
    .filter((v) => String(v.lang || '').toLowerCase().startsWith('es'))
    .sort((a, b) => quality(b) - quality(a));
}

/**
 * La mejor voz del género pedido. Si el navegador no trae ninguna de ese género devuelve la mejor que haya
 * con {@code exact: false}, para que quien llama ajuste el tono en vez de quedarse mudo.
 * @returns {{voice: object|null, exact: boolean}}
 */
export function pickVoice(voices, gender) {
  const spanish = spanishVoices(voices);
  const sameGender = spanish.filter((v) => genderOf(v) === gender);
  if (sameGender.length > 0) { return { voice: sameGender[0], exact: true }; }
  // Una voz sin género reconocible vale para «mujer» (suele ser la voz por defecto del sistema), no para «hombre».
  const unknown = spanish.filter((v) => genderOf(v) === '');
  if (gender === 'female' && unknown.length > 0) { return { voice: unknown[0], exact: true }; }
  return { voice: spanish[0] || null, exact: false };
}
