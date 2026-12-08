package mx.vozpagos.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Dónde guarda un almacén su estado completo: en la base de datos (MariaDB) o, sin ella, en un archivo JSON.
 *
 * <p>Con base de datos, el estado del almacén es un solo registro de {@code store_documents}: cada guardado es
 * una transacción (se queda completo o no se queda), llega a disco antes de responder y entra en los
 * respaldos. Sin base, funciona como siempre: un archivo que se reemplaza de forma atómica. Sin ninguno de los
 * dos, el almacén vive solo en memoria (así corren las pruebas).
 *
 * <p>Si hay base y todavía no hay registro, pero sí existe el archivo de antes, se importa una sola vez; el
 * archivo no se toca (queda de respaldo).
 */
public final class Snapshot {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final String store;
    private final String label;
    private final Path file;
    private final Db db;

    private Snapshot(String store, String label, Path file, Db db) {
        this.store = store;
        this.label = label;
        this.file = file;
        this.db = db;
    }

    /**
     * @param store nombre estable del almacén (es la clave en la tabla)
     * @param label cómo se nombra en los mensajes de error, con artículo («el catálogo»)
     * @param file  archivo de antes (o de siempre, sin base); null si no hay
     * @param db    la base de datos, o null para usar archivos
     */
    public static Snapshot of(String store, String label, Path file, Db db) {
        return new Snapshot(store, label, file, db);
    }

    /** ¿Hay dónde guardar? Si no, el almacén es solo de memoria. */
    public boolean enabled() {
        return db != null || file != null;
    }

    /** Lo último que se guardó, o null si todavía no hay nada. */
    public JsonNode read() {
        if (db != null) {
            return readDb();
        }
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        return readFile();
    }

    public void write(JsonNode root) {
        if (db != null) {
            writeDb(root);
        } else if (file != null) {
            writeFile(root);
        }
    }

    // ------------------------------------------------------------------ base de datos

    private JsonNode readDb() {
        try {
            List<Map<String, Object>> rows = db.jdbc().queryForList(
                    "SELECT body FROM store_documents WHERE name = ?", store);
            if (!rows.isEmpty()) {
                return JSON.readTree(String.valueOf(rows.get(0).get("body")));
            }
            if (file == null || !Files.isRegularFile(file)) {
                return null;
            }
            JsonNode legacy = readFile();
            writeDb(legacy);
            return legacy;
        } catch (IOException | RuntimeException e) {
            if (e instanceof IllegalStateException ise) {
                throw ise;
            }
            throw new IllegalStateException("No pude leer " + label + " de la base de datos: " + e.getMessage(), e);
        }
    }

    private void writeDb(JsonNode root) {
        try {
            String body = JSON.writeValueAsString(root);
            String checksum = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
            LocalDateTime now = LocalDateTime.ofInstant(Instant.now(), ZoneOffset.UTC);
            db.jdbc().update("INSERT INTO store_documents (name, revision, body, checksum, updated_at) "
                    + "VALUES (?, 1, ?, ?, ?) ON DUPLICATE KEY UPDATE revision = revision + 1, "
                    + "body = VALUES(body), checksum = VALUES(checksum), updated_at = VALUES(updated_at)",
                    store, body, checksum, java.sql.Timestamp.valueOf(now));
            DurableFiles.storeSaved("documents-" + store);
        } catch (IOException | java.security.NoSuchAlgorithmException | RuntimeException e) {
            DurableFiles.storeFailed("documents-" + store, e);
            throw new IllegalStateException("No pude guardar " + label + ": " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ archivo

    private JsonNode readFile() {
        try {
            return JSON.readTree(file.toFile());
        } catch (IOException e) {
            throw new IllegalStateException("No pude leer " + label + " en " + file + ": " + e.getMessage(), e);
        }
    }

    private void writeFile(JsonNode root) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            JSON.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), root);
            DurableFiles.replace(tmp, file);
        } catch (IOException e) {
            DurableFiles.failed(file, e);
            throw new IllegalStateException("No pude guardar " + label + ": " + e.getMessage(), e);
        }
    }
}
