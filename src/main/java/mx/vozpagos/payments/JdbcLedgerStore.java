package mx.vozpagos.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DurableFiles;
import org.springframework.dao.DataAccessException;

/**
 * El libro en la base de datos.
 *
 * <ul>
 *   <li><b>Cobros</b> ({@code ledger_charges}): una fila por cobro, con su estado, monto y vencimiento; si es una
 *       cuenta dividida, entre cuántas personas ({@code split_parts}). Las restricciones de la tabla impiden un
 *       monto negativo o un estado que no existe.</li>
 *   <li><b>Pagos externos</b> ({@code ledger_external_payments}): la clave primaria es el id de la transacción de
 *       Pey, así que un aviso repetido no puede anotarse dos veces ni siquiera por una carrera entre hilos.</li>
 *   <li><b>Datos de práctica</b> ({@code ledger_practice}): saldos, contactos y envíos de práctica, que son de
 *       demostración. Un solo documento.</li>
 * </ul>
 *
 * <p>Cada guardado escribe todo lo que cambió en <b>una sola transacción</b>: o quedan juntos el cobro, su pago
 * externo y los datos de práctica, o no cambia nada. Para no reescribir de más, recuerda lo último que guardó y
 * solo manda las filas que cambiaron.
 */
final class JdbcLedgerStore implements LedgerStore {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> PRACTICE_FIELDS = List.of("balances", "contacts", "history", "sentByDay", "idempotency");

    private final Db db;
    private final Path legacyFile;
    /** Lo último guardado, para mandar solo lo que cambió. */
    private final Map<String, String> savedCharges = new HashMap<>();
    private final Set<String> savedPayments = new HashSet<>();
    private String savedPractice = "";

    /** @param legacyFile el libro en archivo de antes, que se importa una sola vez si las tablas están vacías; puede ser null */
    JdbcLedgerStore(Db db, Path legacyFile) {
        this.db = db;
        this.legacyFile = legacyFile;
    }

    @Override
    public synchronized Optional<JsonNode> load() throws IOException {
        try {
            if (db.isEmpty("ledger_practice") && db.isEmpty("ledger_charges")) {
                if (legacyFile == null || !Files.isRegularFile(legacyFile)) {
                    return Optional.empty();
                }
                // Primer arranque con base de datos: el libro de archivo pasa a las tablas, todo junto.
                JsonNode old = JSON.readTree(Files.readString(legacyFile));
                if (!(old instanceof ObjectNode root)) {
                    throw new IOException("El libro guardado no es un objeto JSON.");
                }
                save(root);
                return Optional.of(root);
            }
            ObjectNode root = JSON.createObjectNode();
            root.put("version", 1);
            for (var row : db.jdbc().queryForList("SELECT doc FROM ledger_practice WHERE id = 1")) {
                JsonNode doc = JSON.readTree((String) row.get("doc"));
                savedPractice = (String) row.get("doc");
                doc.fields().forEachRemaining(e -> root.set(e.getKey(), e.getValue()));
            }
            ArrayNode charges = root.putArray("charges");
            ObjectNode splits = root.putObject("splits");
            savedCharges.clear();
            for (var row : db.jdbc().queryForList("SELECT id, account_id, amount_centavos, concept, status, payload, "
                    + "created_ms, expires_ms, split_parts FROM ledger_charges ORDER BY created_ms, id")) {
                ObjectNode n = charges.addObject();
                n.put("id", (String) row.get("id"));
                n.put("accountId", (String) row.get("account_id"));
                n.put("amountCentavos", ((Number) row.get("amount_centavos")).longValue());
                n.put("concept", (String) row.get("concept"));
                n.put("status", (String) row.get("status"));
                n.put("payload", clobText(row.get("payload")));
                n.put("createdAt", Instant.ofEpochMilli(((Number) row.get("created_ms")).longValue()).toString());
                n.put("expiresAt", Instant.ofEpochMilli(((Number) row.get("expires_ms")).longValue()).toString());
                Object parts = row.get("split_parts");
                if (parts != null) {
                    splits.put((String) row.get("id"), ((Number) parts).intValue());
                }
                savedCharges.put((String) row.get("id"), fingerprint(n, parts == null ? null : ((Number) parts).intValue()));
            }
            ObjectNode payments = root.putObject("externalPayments");
            savedPayments.clear();
            for (var row : db.jdbc().queryForList("SELECT transaction_id, charge_id FROM ledger_external_payments")) {
                payments.put((String) row.get("transaction_id"), (String) row.get("charge_id"));
                savedPayments.add((String) row.get("transaction_id"));
            }
            return Optional.of(root);
        } catch (DataAccessException e) {
            throw new IOException("No pude leer el libro de la base de datos: " + e.getClass().getSimpleName(), e);
        }
    }

    private static String clobText(Object value) {
        return value == null ? "" : value.toString();
    }

    /** Una huella de lo que se guarda de un cobro: si no cambia, no se vuelve a mandar. */
    private static String fingerprint(JsonNode charge, Integer splitParts) {
        return charge.path("status").asText() + "|" + charge.path("amountCentavos").asLong() + "|"
                + charge.path("concept").asText() + "|" + charge.path("payload").asText().hashCode() + "|"
                + charge.path("expiresAt").asText() + "|" + splitParts;
    }

    @Override
    public synchronized void save(ObjectNode root) throws IOException {
        Map<String, String> chargeChanges = new HashMap<>();
        JsonNode splits = root.path("splits");
        try {
            ObjectNode practice = JSON.createObjectNode();
            for (String field : PRACTICE_FIELDS) {
                if (root.has(field)) {
                    practice.set(field, root.get(field));
                }
            }
            String practiceText = JSON.writeValueAsString(practice);
            Set<String> newPayments = new HashSet<>();
            db.tx(() -> {
                var jdbc = db.jdbc();
                for (JsonNode c : root.path("charges")) {
                    String id = c.path("id").asText();
                    Integer parts = splits.hasNonNull(id) ? splits.get(id).asInt() : null;
                    String print = fingerprint(c, parts);
                    if (print.equals(savedCharges.get(id))) {
                        continue;
                    }
                    jdbc.update("INSERT INTO ledger_charges (id, account_id, amount_centavos, concept, status, payload, "
                            + "created_ms, expires_ms, split_parts) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) "
                            + "ON DUPLICATE KEY UPDATE amount_centavos = VALUES(amount_centavos), concept = VALUES(concept), "
                            + "status = VALUES(status), payload = VALUES(payload), expires_ms = VALUES(expires_ms), "
                            + "split_parts = VALUES(split_parts)",
                            id, c.path("accountId").asText(), c.path("amountCentavos").asLong(),
                            clip(c.path("concept").asText(), 200), c.path("status").asText(), c.path("payload").asText(),
                            Instant.parse(c.path("createdAt").asText()).toEpochMilli(),
                            Instant.parse(c.path("expiresAt").asText()).toEpochMilli(), parts);
                    chargeChanges.put(id, print);
                }
                root.path("externalPayments").fields().forEachRemaining(e -> {
                    if (!savedPayments.contains(e.getKey())) {
                        jdbc.update("INSERT INTO ledger_external_payments (transaction_id, charge_id) VALUES (?, ?) "
                                + "ON DUPLICATE KEY UPDATE charge_id = VALUES(charge_id)", e.getKey(), e.getValue().asText());
                        newPayments.add(e.getKey());
                    }
                });
                if (!practiceText.equals(savedPractice)) {
                    jdbc.update("INSERT INTO ledger_practice (id, doc, updated_ms) VALUES (1, ?, ?) "
                            + "ON DUPLICATE KEY UPDATE doc = VALUES(doc), updated_ms = VALUES(updated_ms)",
                            practiceText, System.currentTimeMillis());
                }
            });
            // Solo si la transacción se confirmó se da por guardado lo que se mandó.
            savedCharges.putAll(chargeChanges);
            savedPayments.addAll(newPayments);
            savedPractice = practiceText;
            DurableFiles.storeSaved("ledger");
        } catch (RuntimeException e) {
            DurableFiles.storeFailed("ledger", e);
            throw new IOException("No pude guardar el libro en la base de datos: " + e.getClass().getSimpleName(), e);
        }
    }

    private static String clip(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    @Override
    public void setAside() {
        // Un libro que está en la base y no se entiende no se aparta ni se pisa: se detiene el arranque.
        throw new IllegalStateException("El libro guardado en la base de datos no se pudo leer; se detiene el arranque "
                + "para no pisarlo. Revisa las tablas ledger_*.");
    }

    @Override
    public String describe() {
        return "base de datos (tablas ledger_*)";
    }
}
