package mx.vozpagos.voice;

import java.util.Optional;

/**
 * Almacén de huellas de voz (embeddings). Son datos biométricos: una implementación persistente
 * debe cifrarlos en reposo, guardarlos separados de los datos de identidad y permitir su borrado.
 */
public interface VoiceprintStore {

    void save(String userId, float[] voiceprint);

    Optional<float[]> find(String userId);

    void delete(String userId);
}
