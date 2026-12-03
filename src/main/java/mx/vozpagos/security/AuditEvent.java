package mx.vozpagos.security;

import java.time.Instant;

/**
 * Evento de auditoría. Nunca debe contener audio, embeddings ni la transcripción completa;
 * solo identificadores, montos, resultado y, si acaso, el puntaje de similitud.
 */
public record AuditEvent(Instant at, String userId, String type, String operationId, String outcome,
                         String detail) {
}
