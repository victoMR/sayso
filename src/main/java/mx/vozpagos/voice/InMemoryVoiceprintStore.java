package mx.vozpagos.voice;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Huellas de voz solo en memoria: se pierden al reiniciar (hay que volver a registrar la voz). */
public class InMemoryVoiceprintStore implements VoiceprintStore {

    private final Map<String, float[]> voiceprints = new ConcurrentHashMap<>();

    @Override
    public void save(String userId, float[] voiceprint) {
        voiceprints.put(userId, voiceprint.clone());
    }

    @Override
    public Optional<float[]> find(String userId) {
        float[] v = userId == null ? null : voiceprints.get(userId);
        return v == null ? Optional.empty() : Optional.of(v.clone());
    }

    @Override
    public void delete(String userId) {
        if (userId != null) {
            voiceprints.remove(userId);
        }
    }
}
