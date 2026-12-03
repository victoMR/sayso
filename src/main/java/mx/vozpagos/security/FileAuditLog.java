package mx.vozpagos.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bitácora de auditoría en un archivo de solo-anexar: un evento por línea (JSON Lines). Nunca se
 * reescribe ni se recorta; al arrancar se cargan a memoria los eventos más recientes.
 *
 * <p>Es un archivo local: quien controla el servidor puede editarlo. En producción la bitácora va a un
 * almacén de solo-anexar fuera del proceso.
 */
public class FileAuditLog implements AuditLog {

    private static final Logger AUDIT = LoggerFactory.getLogger("AUDIT");
    private static final Logger log = LoggerFactory.getLogger(FileAuditLog.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_IN_MEMORY = 1_000;

    private final Path file;
    private final Deque<AuditEvent> events = new ArrayDeque<>();
    private int unreadable;

    public FileAuditLog(Path file) {
        this.file = file;
        if (Files.exists(file)) {
            try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
                lines.forEach(this::restore);
            } catch (IOException | RuntimeException e) {
                log.warn("No se pudo leer la bitácora guardada {}: {}", file, e.toString());
            }
            if (unreadable > 0) {
                log.warn("La bitácora guardada tiene {} líneas que no se pudieron leer; se conservan en el archivo.",
                        unreadable);
            }
        }
    }

    private void restore(String line) {
        if (line.isBlank()) {
            return;
        }
        try {
            JsonNode n = JSON.readTree(line);
            remember(new AuditEvent(Instant.parse(n.path("at").asText()), text(n, "userId"), text(n, "type"),
                    text(n, "operationId"), text(n, "outcome"), text(n, "detail")));
        } catch (IOException | RuntimeException e) {
            unreadable++;
        }
    }

    private static String text(JsonNode n, String field) {
        return n.hasNonNull(field) ? n.get(field).asText() : null;
    }

    private void remember(AuditEvent event) {
        events.addLast(event);
        while (events.size() > MAX_IN_MEMORY) {
            events.removeFirst();
        }
    }

    @Override
    public synchronized void record(AuditEvent event) {
        remember(event);
        AUDIT.info("at={} user={} type={} op={} outcome={} detail={}", event.at(), event.userId(), event.type(),
                event.operationId(), event.outcome(), event.detail());
        ObjectNode n = JSON.createObjectNode();
        n.put("at", event.at().toString());
        n.put("userId", event.userId());
        n.put("type", event.type());
        n.put("operationId", event.operationId());
        n.put("outcome", event.outcome());
        n.put("detail", event.detail());
        try {
            Path parent = file.toAbsolutePath().getParent();
            Files.createDirectories(parent);
            Files.writeString(file, JSON.writeValueAsString(n) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            // El evento ya salió por el logger AUDIT; la operación no se detiene, pero queda la advertencia.
            log.warn("No se pudo anexar a la bitácora {}: {}", file, e.toString());
        }
    }

    @Override
    public synchronized List<AuditEvent> recent() {
        return List.copyOf(events);
    }
}
