package mx.vozpagos.security;

import java.util.List;

/** Bitácora de auditoría de todos los intentos de operación y su resultado. */
public interface AuditLog {

    void record(AuditEvent event);

    /** Eventos más recientes (para pruebas y diagnóstico). */
    List<AuditEvent> recent();
}
