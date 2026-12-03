package mx.vozpagos.api;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import mx.vozpagos.dialog.DialogSession;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Sesiones de conversación en memoria, con vencimiento por inactividad. */
@Component
public class SessionStore {

    private static final Duration IDLE_TIMEOUT = Duration.ofMinutes(15);
    private static final int MAX_SESSIONS = 1_000;

    private final Map<String, DialogSession> sessions = new ConcurrentHashMap<>();
    private final Clock clock;

    public SessionStore(Clock clock) {
        this.clock = clock;
    }

    public DialogSession create(String userId) {
        Instant now = clock.instant();
        sessions.values().removeIf(s -> s.lastActivity().plus(IDLE_TIMEOUT).isBefore(now));
        if (sessions.size() >= MAX_SESSIONS) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Hay demasiadas sesiones abiertas.");
        }
        DialogSession session = new DialogSession(UUID.randomUUID().toString(), userId, now);
        sessions.put(session.id(), session);
        return session;
    }

    public DialogSession require(String sessionId) {
        Instant now = clock.instant();
        DialogSession session = sessionId == null ? null : sessions.get(sessionId);
        if (session == null || session.lastActivity().plus(IDLE_TIMEOUT).isBefore(now)) {
            if (session != null) {
                sessions.remove(sessionId);
            }
            throw new ApiException(HttpStatus.NOT_FOUND, "La sesión no existe o ya venció. Inicia de nuevo.");
        }
        session.touch(now);
        return session;
    }
}
