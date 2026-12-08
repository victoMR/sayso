package mx.vozpagos.storage;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Guardado a archivo de los almacenes (libro, fiado, pedidos, bloqueos, huellas…).
 *
 * <p>Dos cosas, las mismas para todos:
 * <ul>
 *   <li><b>Reemplazo atómico.</b> Cada almacén escribe un temporal y lo mueve sobre el archivo bueno. El
 *       movimiento es atómico cuando el sistema de archivos lo permite: si el proceso muere a la mitad, queda
 *       el archivo anterior completo o el nuevo completo, nunca uno a medias.</li>
 *   <li><b>Las fallas se ven.</b> Cuando un guardado falla, lo que está en memoria ya no coincide con el
 *       disco y se perdería al reiniciar. Además del log, la falla queda anotada aquí hasta que ese archivo
 *       se vuelva a guardar bien, y {@code /api/health} responde 503 mientras tanto.</li>
 * </ul>
 *
 * <p>El registro es estático a propósito: los almacenes son clases sueltas, sin inyección, y la salud del
 * disco es una sola para todo el proceso.
 */
public final class DurableFiles {

    private static final Logger log = LoggerFactory.getLogger(DurableFiles.class);
    private static final Map<Path, Failure> FAILING = new ConcurrentHashMap<>();

    /** Un archivo que no se pudo guardar. {@code error} es la clase de la excepción, sin rutas. */
    public record Failure(String file, Instant since, String error) {
    }

    private DurableFiles() {
    }

    /**
     * Mueve {@code tmp} sobre {@code target}, de forma atómica si se puede. Si no se logra, borra el temporal
     * y lanza la excepción; quien llama la anota con {@link #failed}.
     */
    public static void replace(Path tmp, Path target) throws IOException {
        try {
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                // Sistemas de archivos sin renombrado atómico (algunos discos de red): se reemplaza igual.
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // El temporal estorba poco; lo importante es avisar de la falla original.
            }
            throw e;
        }
        if (FAILING.remove(key(target)) != null) {
            log.info("{} se volvió a guardar bien.", target.getFileName());
        }
    }

    /** Anota que {@code target} no se pudo guardar. Se borra sola cuando ese archivo se guarda bien. */
    public static void failed(Path target, Exception cause) {
        Failure before = FAILING.putIfAbsent(key(target), new Failure(String.valueOf(target.getFileName()),
                Instant.now(), cause.getClass().getSimpleName()));
        if (before == null) {
            log.error("No se pudo guardar {}: lo que hay en memoria se perdería al reiniciar. Causa: {}",
                    target, cause.toString());
        }
    }

    /** Anota que una tabla de la base no se pudo guardar; sale en /api/health igual que un archivo. */
    public static void storeFailed(String store, Exception cause) {
        failed(Path.of("mariadb-" + store), cause);
    }

    /** Anota que esa tabla volvió a guardar bien. */
    public static void storeSaved(String store) {
        if (FAILING.remove(key(Path.of("mariadb-" + store))) != null) {
            log.info("{} se volvió a guardar bien en la base.", store);
        }
    }

    /** Los archivos que hoy no se están pudiendo guardar, del más antiguo al más reciente. */
    public static List<Failure> failures() {
        return FAILING.values().stream().sorted(Comparator.comparing(Failure::since)).toList();
    }

    /** Solo para pruebas: olvida las fallas anotadas. */
    static void reset() {
        FAILING.clear();
    }

    private static Path key(Path target) {
        return target.toAbsolutePath().normalize();
    }
}
