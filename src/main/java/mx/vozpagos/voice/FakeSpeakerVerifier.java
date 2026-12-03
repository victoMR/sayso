package mx.vozpagos.voice;

import java.util.List;

/**
 * Verificador de DEMOSTRACIÓN. NO ES SEGURO y no debe usarse con dinero real.
 *
 * <p>No reconoce personas: solo compara la tasa de cruces por cero del audio con la de las
 * muestras registradas. Es determinista (sirve para pruebas automáticas y para mostrar el flujo
 * sin tener el modelo ONNX), pero en la práctica acepta casi cualquier voz humana.
 */
public class FakeSpeakerVerifier implements SpeakerVerifier {

    public static final double THRESHOLD = 0.5;

    private final VoiceprintStore store;

    public FakeSpeakerVerifier() {
        this(new InMemoryVoiceprintStore());
    }

    /** @param store dónde se guarda la «huella» de demostración (un solo número) */
    public FakeSpeakerVerifier(VoiceprintStore store) {
        this.store = store;
    }

    @Override
    public void enroll(String userId, List<byte[]> wavSamples) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("Usuario inválido");
        }
        if (wavSamples == null || wavSamples.isEmpty()) {
            throw new InvalidAudioException("Se necesita al menos una muestra de voz.");
        }
        double sum = 0;
        for (byte[] wav : wavSamples) {
            sum += zeroCrossingRate(WavAudio.decode(wav));
        }
        store.save(userId, new float[] {(float) (sum / wavSamples.size())});
    }

    @Override
    public VerificationResult verify(String userId, byte[] wavAudio) {
        float[] saved = store.find(userId).orElseThrow(NotEnrolledException::new);
        if (saved.length != 1) {
            throw new NotEnrolledException(); // huella de otro modo de verificación
        }
        double enrolled = saved[0];
        double rate = zeroCrossingRate(WavAudio.decode(wavAudio));
        double max = Math.max(enrolled, rate);
        double score = max <= 0 ? 0.0 : Math.min(enrolled, rate) / max;
        return new VerificationResult(score >= THRESHOLD, score, THRESHOLD);
    }

    @Override
    public boolean isEnrolled(String userId) {
        return store.find(userId).isPresent();
    }

    @Override
    public void delete(String userId) {
        store.delete(userId);
    }

    @Override
    public String mode() {
        return "fake";
    }

    /** Cambios de signo por segundo. */
    static double zeroCrossingRate(float[] samples) {
        int crossings = 0;
        for (int i = 1; i < samples.length; i++) {
            if ((samples[i - 1] >= 0) != (samples[i] >= 0)) {
                crossings++;
            }
        }
        return crossings * (double) WavAudio.SAMPLE_RATE / samples.length;
    }
}
