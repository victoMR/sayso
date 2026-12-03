package mx.vozpagos.api;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Lo que comparten las páginas públicas (la tienda y la cuenta por link): la dirección con la que se arman
 * sus links y el freno a quien quiera llenar la cuenta del negocio de cobros.
 */
@Component
public class PublicSide {

    private static final Duration ADDRESS_WINDOW = Duration.ofMinutes(5);

    private final Clock clock;
    private final String publicUrl;
    private final int perAddress;
    private final int perHour;
    private final Map<String, Deque<Instant>> byAddress = new ConcurrentHashMap<>();
    private final Deque<Instant> recent = new ArrayDeque<>();

    public PublicSide(Clock clock, @Value("${vozpagos.public-url:}") String publicUrl,
                      @Value("${vozpagos.public.per-address:8}") int perAddress,
                      @Value("${vozpagos.public.per-hour:240}") int perHour) {
        this.perAddress = Math.max(1, perAddress);
        this.perHour = Math.max(1, perHour);
        this.clock = clock;
        this.publicUrl = publicUrl == null ? "" : publicUrl.strip().replaceAll("/+$", "");
    }

    /** La dirección pública configurada o, si no hay, la de la solicitud en curso. */
    public String base() {
        return publicUrl.isEmpty() ? ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString()
                : publicUrl;
    }

    /** false si el link apunta a esta misma máquina: el teléfono de otra persona no lo abre. */
    public static boolean reachable(String url) {
        return !url.matches("https?://(localhost|127\\.0\\.0\\.1|\\[::1\\])(:\\d+)?/.*");
    }

    /** Pocos cobros nuevos por dirección y un tope por hora en total. */
    public void throttle(String address) {
        Instant now = clock.instant();
        synchronized (recent) {
            while (!recent.isEmpty() && recent.peekFirst().isBefore(now.minus(Duration.ofHours(1)))) {
                recent.pollFirst();
            }
            Deque<Instant> mine = byAddress.computeIfAbsent(address, k -> new ArrayDeque<>());
            while (!mine.isEmpty() && mine.peekFirst().isBefore(now.minus(ADDRESS_WINDOW))) {
                mine.pollFirst();
            }
            if (mine.size() >= perAddress || recent.size() >= perHour) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                        "Se generaron muchos cobros seguidos. Espera unos minutos e inténtalo de nuevo.");
            }
            mine.addLast(now);
            recent.addLast(now);
            if (byAddress.size() > 5_000) {
                byAddress.values().removeIf(Deque::isEmpty);
            }
        }
    }
}
