package mx.vozpagos.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DurableFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;

/**
 * Bitácora de auditoría en la tabla {@code audit_events}: solo se anexa.
 *
 * <p>El usuario de la base con el que corre la app tiene permiso de {@code INSERT} y {@code SELECT} en esta
 * tabla y nada más (ver {@code ops/mariadb-permisos.sql}): ni un error del código ni quien se robe la contraseña
 * de la app puede editar o borrar lo que ya quedó anotado. Cada evento sale además por el registro {@code AUDIT}
 * del servidor, como antes.
 *
 * <p>Nunca debe llevar audio, huellas ni la transcripción completa, igual que {@link AuditEvent}.
 */
public class JdbcAuditLog implements AuditLog {

    private static final Logger AUDIT = LoggerFactory.getLogger("AUDIT");
    private static final Logger log = LoggerFactory.getLogger(JdbcAuditLog.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int RECENT = 1_000;
    private static final String INSERT =
            "INSERT INTO audit_events (at_ms, user_id, type, operation_id, outcome, detail) VALUES (?, ?, ?, ?, ?, ?)";

    private final Db db;

    /** @param legacyFile la bitácora en archivo de antes, que se importa una sola vez si la tabla está vacía; puede ser null */
    public JdbcAuditLog(Db db, Path legacyFile) {
        this.db = db;
        if (legacyFile != null && Files.isRegularFile(legacyFile) && db.isEmpty("audit_events")) {
            importFile(legacyFile);
        }
    }

    private void importFile(Path file) {
        List<Object[]> rows = new ArrayList<>();
        int unreadable = 0;
        try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
            for (String line : (Iterable<String>) lines::iterator) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    JsonNode n = JSON.readTree(line);
                    rows.add(row(new AuditEvent(Instant.parse(n.path("at").asText()), text(n, "userId"),
                            text(n, "type"), text(n, "operationId"), text(n, "outcome"), text(n, "detail"))));
                } catch (IOException | RuntimeException e) {
                    unreadable++;
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("No se pudo leer la bitácora de archivo {}: {}", file, e.toString());
            return;
        }
        db.tx(() -> db.jdbc().batchUpdate(INSERT, rows));
        log.info("Bitácora importada a la base: {} eventos ({} líneas ilegibles se quedan en el archivo).",
                rows.size(), unreadable);
    }

    private static String text(JsonNode n, String field) {
        return n.hasNonNull(field) ? n.get(field).asText() : null;
    }

    private static String clip(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    private static Object[] row(AuditEvent e) {
        return new Object[] {e.at().toEpochMilli(), clip(e.userId(), 80), clip(e.type() == null ? "?" : e.type(), 60),
                clip(e.operationId(), 80), clip(e.outcome(), 40), clip(e.detail(), 1000)};
    }

    @Override
    public void record(AuditEvent event) {
        AUDIT.info("at={} user={} type={} op={} outcome={} detail={}", event.at(), event.userId(), event.type(),
                event.operationId(), event.outcome(), event.detail());
        try {
            db.jdbc().update(INSERT, row(event));
            DurableFiles.storeSaved("audit_events");
        } catch (DataAccessException e) {
            // El evento ya salió por el registro AUDIT; la operación no se detiene, pero /api/health lo avisa.
            DurableFiles.storeFailed("audit_events", e);
        }
    }

    @Override
    public List<AuditEvent> recent() {
        try {
            List<AuditEvent> events = new ArrayList<>(db.jdbc().query(
                    "SELECT at_ms, user_id, type, operation_id, outcome, detail FROM audit_events "
                            + "ORDER BY id DESC LIMIT " + RECENT,
                    (rs, i) -> new AuditEvent(Instant.ofEpochMilli(rs.getLong("at_ms")), rs.getString("user_id"),
                            rs.getString("type"), rs.getString("operation_id"), rs.getString("outcome"),
                            rs.getString("detail"))));
            Collections.reverse(events);
            return events;
        } catch (DataAccessException e) {
            log.warn("No se pudo leer la bitácora de la base: {}", e.getClass().getSimpleName());
            return List.of();
        }
    }
}
