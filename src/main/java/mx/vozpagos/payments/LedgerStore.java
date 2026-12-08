package mx.vozpagos.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.Optional;

/**
 * Dónde se guarda el libro de la pasarela (saldos, contactos, cobros, historial). El libro se entrega y se recibe
 * como un árbol JSON; cada almacén decide cómo guardarlo: un archivo ({@link FileLedgerStore}) o tablas de la
 * base de datos ({@link JdbcLedgerStore}).
 *
 * <p>Un guardado es todo o nada: si falla, lo guardado antes queda intacto. Quien guarda ya anotó la falla para
 * {@code /api/health} cuando lanza la excepción.
 */
interface LedgerStore {

    /** El libro guardado, o vacío si todavía no hay ninguno. Lanza si existe pero no se puede leer. */
    Optional<JsonNode> load() throws IOException;

    /** Guarda el libro completo, de forma atómica. */
    void save(ObjectNode root) throws IOException;

    /** Aparta un libro que no se pudo leer para no pisarlo, antes de empezar de nuevo. */
    void setAside();

    /** Dónde vive, para el registro de arranque (sin llaves ni contraseñas). */
    String describe();
}
