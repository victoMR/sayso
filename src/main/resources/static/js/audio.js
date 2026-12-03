// Grabación de micrófono a WAV PCM 16 bits, 16 kHz, mono (el formato que espera el backend).
// También expone el nivel de audio en vivo para animar el sello de voz.

/**
 * Abre el micrófono y empieza a grabar.
 * @param {(level:number)=>void} [onLevel] nivel 0..1, unas 60 veces por segundo
 * @returns {Promise<{stop: () => Promise<Blob>, cancel: () => Promise<void>}>}
 */
export async function startRecorder(onLevel) {
  const stream = await navigator.mediaDevices.getUserMedia({
    audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true }
  });
  const Ctx = window.AudioContext || window.webkitAudioContext;
  const ctx = new Ctx();
  const source = ctx.createMediaStreamSource(stream);
  const processor = ctx.createScriptProcessor(4096, 1, 1);
  const analyser = ctx.createAnalyser();
  analyser.fftSize = 512;
  const chunks = [];
  processor.onaudioprocess = (e) => { chunks.push(new Float32Array(e.inputBuffer.getChannelData(0))); };
  source.connect(analyser);
  source.connect(processor);
  processor.connect(ctx.destination); // no escribe salida: solo mantiene vivo el nodo

  let raf = 0;
  if (onLevel) {
    const buf = new Uint8Array(analyser.fftSize);
    const tick = () => {
      analyser.getByteTimeDomainData(buf);
      let sum = 0;
      for (let i = 0; i < buf.length; i++) { const v = (buf[i] - 128) / 128; sum += v * v; }
      onLevel(Math.min(1, Math.sqrt(sum / buf.length) * 4));
      raf = requestAnimationFrame(tick);
    };
    raf = requestAnimationFrame(tick);
  }

  async function release() {
    cancelAnimationFrame(raf);
    if (onLevel) { onLevel(0); }
    processor.disconnect();
    source.disconnect();
    analyser.disconnect();
    stream.getTracks().forEach((t) => t.stop());
    const rate = ctx.sampleRate;
    await ctx.close();
    return rate;
  }

  return {
    async stop() {
      const rate = await release();
      const all = concat(chunks);
      return encodeWav(await resampleTo16k(all, rate));
    },
    async cancel() { await release(); }
  };
}

function concat(chunks) {
  let length = 0;
  chunks.forEach((c) => { length += c.length; });
  const all = new Float32Array(length);
  let offset = 0;
  chunks.forEach((c) => { all.set(c, offset); offset += c.length; });
  return all;
}

async function resampleTo16k(samples, rate) {
  if (rate === 16000 || samples.length === 0) { return samples; }
  const Offline = window.OfflineAudioContext || window.webkitOfflineAudioContext;
  const frames = Math.max(1, Math.ceil(samples.length * 16000 / rate));
  const offline = new Offline(1, frames, 16000);
  const buffer = offline.createBuffer(1, samples.length, rate);
  buffer.getChannelData(0).set(samples);
  const src = offline.createBufferSource();
  src.buffer = buffer;
  src.connect(offline.destination);
  src.start();
  const rendered = await offline.startRendering();
  return rendered.getChannelData(0);
}

function encodeWav(samples) {
  const buffer = new ArrayBuffer(44 + samples.length * 2);
  const view = new DataView(buffer);
  const text = (pos, s) => { for (let i = 0; i < s.length; i++) { view.setUint8(pos + i, s.charCodeAt(i)); } };
  text(0, 'RIFF'); view.setUint32(4, 36 + samples.length * 2, true); text(8, 'WAVE');
  text(12, 'fmt '); view.setUint32(16, 16, true); view.setUint16(20, 1, true); view.setUint16(22, 1, true);
  view.setUint32(24, 16000, true); view.setUint32(28, 32000, true); view.setUint16(32, 2, true);
  view.setUint16(34, 16, true); text(36, 'data'); view.setUint32(40, samples.length * 2, true);
  for (let i = 0; i < samples.length; i++) {
    const s = Math.max(-1, Math.min(1, samples[i]));
    view.setInt16(44 + i * 2, Math.round(s * 32767), true);
  }
  return new Blob([buffer], { type: 'audio/wav' });
}

export const wait = (ms) => new Promise((r) => setTimeout(r, ms));
