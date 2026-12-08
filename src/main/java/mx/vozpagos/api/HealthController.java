package mx.vozpagos.api;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DurableFiles;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Revisión de salud para quien hospeda la app (el «health check» de la plataforma o un monitor).
 *
 * <p>Responde 200 mientras el servidor atiende y todo lo que debía guardarse se guardó. Responde 503 si
 * algún archivo no se está pudiendo escribir: en ese estado la app sigue cobrando, pero lo nuevo vive solo
 * en memoria y se perdería al reiniciar, así que conviene que alguien se entere.
 *
 * <p>Es pública (no pide el código de acceso) y por eso no dice nada de la configuración: ni llaves, ni
 * rutas, ni saldos. De un archivo que falla solo da el nombre, desde cuándo y la clase del error.
 */
@RestController
public class HealthController {

    public record Storage(boolean ok, List<DurableFiles.Failure> failing) {
    }

    public record Health(String status, long uptimeSeconds, Storage storage) {
    }

    private final ObjectProvider<Db> db;

    public HealthController(ObjectProvider<Db> db) {
        this.db = db;
    }

    @GetMapping("/api/health")
    public ResponseEntity<Health> health() {
        List<DurableFiles.Failure> failing = new ArrayList<>(DurableFiles.failures());
        Db database = db.getIfAvailable();
        // Si la base no responde, la app no puede guardar nada: eso también es «degradada».
        if (database != null && !database.ping()) {
            failing.add(new DurableFiles.Failure("mariadb", Instant.now(), "SinRespuesta"));
        }
        boolean ok = failing.isEmpty();
        long uptime = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
        return ResponseEntity.status(ok ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .cacheControl(CacheControl.noStore())
                .body(new Health(ok ? "UP" : "DEGRADED", uptime, new Storage(ok, failing)));
    }
}
