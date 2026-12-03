package mx.vozpagos.voice;

/** Resultado de una verificación: puntaje de similitud, umbral usado y decisión. */
public record VerificationResult(boolean accepted, double score, double threshold) {
}
