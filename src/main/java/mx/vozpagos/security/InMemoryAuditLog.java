package mx.vozpagos.security;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bitácora en memoria que además escribe cada evento en el logger "AUDIT".
 * En producción debe ir a un almacén de solo-anexar fuera del proceso.
 */
public class InMemoryAuditLog implements AuditLog {

    private static final Logger AUDIT = LoggerFactory.getLogger("AUDIT");
    private static final int MAX_EVENTS = 1_000;

    private final Deque<AuditEvent> events = new ArrayDeque<>();

    @Override
    public synchronized void record(AuditEvent event) {
        events.addLast(event);
        while (events.size() > MAX_EVENTS) {
            events.removeFirst();
        }
        AUDIT.info("at={} user={} type={} op={} outcome={} detail={}", event.at(), event.userId(), event.type(),
                event.operationId(), event.outcome(), event.detail());
    }

    @Override
    public synchronized List<AuditEvent> recent() {
        return List.copyOf(events);
    }
}
