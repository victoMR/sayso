package mx.vozpagos.voice;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Lectura y escritura mínima de WAV PCM de 16 bits. Solo acepta 16 kHz (mono o estéreo). */
public final class WavAudio {

    public static final int SAMPLE_RATE = 16_000;
    public static final double MIN_SECONDS = 1.0;
    public static final double MAX_SECONDS = 15.0;
    /** Por debajo de este nivel RMS se considera silencio. */
    public static final double MIN_RMS = 0.003;

    private static final int FORMAT_PCM = 1;
    private static final int FORMAT_EXTENSIBLE = 0xFFFE;

    private WavAudio() {
    }

    /**
     * Decodifica un WAV a muestras mono en el rango [-1, 1] y valida formato, duración y volumen.
     */
    public static float[] decode(byte[] wav) {
        if (wav == null || wav.length < 44) {
            throw new InvalidAudioException("No se recibió audio.");
        }
        if (!"RIFF".equals(tag(wav, 0)) || !"WAVE".equals(tag(wav, 8))) {
            throw new InvalidAudioException("El audio debe ser un archivo WAV.");
        }
        ByteBuffer bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        int format = -1;
        int channels = 0;
        int sampleRate = 0;
        int bits = 0;
        int dataStart = -1;
        int dataLength = 0;
        int pos = 12;
        while (pos + 8 <= wav.length) {
            String id = tag(wav, pos);
            long size = bb.getInt(pos + 4) & 0xFFFFFFFFL;
            int body = pos + 8;
            if ("fmt ".equals(id)) {
                if (size < 16 || body + 16 > wav.length) {
                    throw new InvalidAudioException("El encabezado del WAV está dañado.");
                }
                format = bb.getShort(body) & 0xFFFF;
                channels = bb.getShort(body + 2) & 0xFFFF;
                sampleRate = bb.getInt(body + 4);
                bits = bb.getShort(body + 14) & 0xFFFF;
            } else if ("data".equals(id)) {
                dataStart = body;
                dataLength = (int) Math.min(size, (long) wav.length - body);
                break;
            }
            long next = body + size + (size & 1);
            if (next > wav.length) {
                break;
            }
            pos = (int) next;
        }
        if (format == -1 || dataStart == -1) {
            throw new InvalidAudioException("El WAV no tiene los bloques esperados.");
        }
        if ((format != FORMAT_PCM && format != FORMAT_EXTENSIBLE) || bits != 16) {
            throw new InvalidAudioException("El audio debe ser PCM de 16 bits.");
        }
        if (channels < 1 || channels > 2) {
            throw new InvalidAudioException("El audio debe ser mono o estéreo.");
        }
        if (sampleRate != SAMPLE_RATE) {
            throw new InvalidAudioException("El audio debe estar a 16 kHz.");
        }
        int frames = dataLength / (2 * channels);
        double seconds = frames / (double) SAMPLE_RATE;
        if (seconds < MIN_SECONDS) {
            throw new InvalidAudioException("El audio es muy corto. Habla al menos un segundo.");
        }
        if (seconds > MAX_SECONDS) {
            throw new InvalidAudioException("El audio es muy largo.");
        }
        float[] samples = new float[frames];
        double energy = 0;
        for (int i = 0; i < frames; i++) {
            int sum = 0;
            for (int c = 0; c < channels; c++) {
                sum += bb.getShort(dataStart + (i * channels + c) * 2);
            }
            float v = (sum / (float) channels) / 32768f;
            samples[i] = v;
            energy += (double) v * v;
        }
        if (Math.sqrt(energy / frames) < MIN_RMS) {
            throw new InvalidAudioException("No se escuchó voz en el audio. Acércate al micrófono.");
        }
        return samples;
    }

    /** Codifica muestras mono [-1, 1] como WAV PCM de 16 bits a 16 kHz. */
    public static byte[] encode(float[] samples) {
        int dataLength = samples.length * 2;
        ByteBuffer bb = ByteBuffer.allocate(44 + dataLength).order(ByteOrder.LITTLE_ENDIAN);
        bb.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        bb.putInt(36 + dataLength);
        bb.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        bb.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        bb.putInt(16);
        bb.putShort((short) FORMAT_PCM);
        bb.putShort((short) 1);
        bb.putInt(SAMPLE_RATE);
        bb.putInt(SAMPLE_RATE * 2);
        bb.putShort((short) 2);
        bb.putShort((short) 16);
        bb.put("data".getBytes(StandardCharsets.US_ASCII));
        bb.putInt(dataLength);
        for (float s : samples) {
            float clamped = Math.max(-1f, Math.min(1f, s));
            bb.putShort((short) Math.round(clamped * 32767f));
        }
        return bb.array();
    }

    private static String tag(byte[] data, int offset) {
        return new String(data, offset, 4, StandardCharsets.US_ASCII);
    }
}
