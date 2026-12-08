package mx.vozpagos.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DurableFiles;
import org.springframework.dao.DataAccessException;

/**
 * La cuenta bancaria donde el negocio recibe sus cobros CoDi. La app la registra en Pey con la CLABE que
 * escribe la persona, sigue el alta ante Banxico (hasta 5 días hábiles) y, cuando queda activa, cada cobro
 * nuevo se manda a esa cuenta.
 *
 * <p><b>La CLABE no se guarda.</b> Pasa por aquí una sola vez, camino a Pey; la app se queda con el
 * identificador que le da Pey, el banco y los últimos cuatro dígitos. Tampoco se escribe en el log.
 *
 * <p>Si se registra otra cuenta mientras hay una activa, la activa sigue recibiendo hasta que la nueva
 * termine su alta: cambiar de cuenta no deja al negocio sin cobrar.
 *
 * <p><b>Cuál recibe.</b> La que el negocio eligió ({@link #choose}), mientras esté activa; si no ha elegido,
 * la activa más nueva. Una cuenta que se activa después <b>no</b> se queda con los cobros por su cuenta:
 * la app lo avisa ({@link #ready}) y el negocio decide. Así el dinero nunca cambia de destino solo.
 */
public final class ReceivingAccounts {

    /** Un dato del formulario no pasa. {@code field}: holder, clabe o entity; null si no es de un campo. */
    public static final class Invalid extends RuntimeException {
        private final String field;

        Invalid(String field, String message) {
            super(message, null, false, false);
            this.field = field;
        }

        public String field() {
            return field;
        }
    }

    /**
     * Una cuenta registrada.
     *
     * @param status PENDING, PROCESSING, ACTIVE o ERROR, como lo informa Pey
     * @param ending últimos cuatro dígitos de la CLABE
     */
    public record Entry(String id, String holder, String entity, String bank, String ending, String status,
                        String error, Instant registeredAt, Instant checkedAt, Instant activatedAt) {

        public boolean active() {
            return "ACTIVE".equals(status);
        }

        public boolean waiting() {
            return "PENDING".equals(status) || "PROCESSING".equals(status);
        }

        Entry with(String newStatus, String newError, Instant when) {
            Instant active = "ACTIVE".equals(newStatus) ? (activatedAt == null ? when : activatedAt) : null;
            return new Entry(id, holder, entity, bank, ending, newStatus, newError, registeredAt, when, active);
        }
    }

    private static final int KEPT = 5;
    private static final int MAX_PER_HOUR = 3;
    private static final Duration CHECK_EVERY = Duration.ofSeconds(60);

    private final ObjectMapper json = new ObjectMapper();
    /** De la más vieja a la más nueva. */
    private final List<Entry> entries = new ArrayList<>();
    private final Deque<Instant> recent = new ArrayDeque<>();
    /** La cuenta que el negocio eligió para recibir, y cuándo; cadena vacía si no ha elegido. */
    private String chosenId = "";
    private Instant chosenAt = Instant.EPOCH;
    private final Path file;
    private final Db db;
    private final Clock clock;
    private volatile PeyClient client;

    /** @param file dónde se guarda, o null para tenerlo solo en memoria */
    public ReceivingAccounts(Path file, Clock clock) {
        this(file, clock, null);
    }

    /**
     * @param file dónde se guardaba antes (con base de datos, solo se lee una vez para importarlo) o null
     * @param db   la base de datos (tablas {@code receiving_accounts} y {@code receiving_choice}), o null para
     *             guardar en el archivo
     */
    public ReceivingAccounts(Path file, Clock clock, Db db) {
        this.file = file;
        this.db = db;
        this.clock = clock;
        load();
    }

    /** Conecta con Pey. Sin esto (cobros de demostración) no hay nada que registrar. */
    public void connect(PeyClient client) {
        this.client = client;
    }

    /** Verdadero cuando los cobros son reales y por lo tanto hace falta una cuenta donde recibirlos. */
    public boolean available() {
        return client != null;
    }

    /** La última cuenta registrada, sea cual sea su estado. */
    public synchronized Optional<Entry> latest() {
        return entries.isEmpty() ? Optional.empty() : Optional.of(entries.get(entries.size() - 1));
    }

    /** Todas las cuentas registradas, de la más nueva a la más vieja. */
    public synchronized List<Entry> all() {
        List<Entry> copy = new ArrayList<>(entries);
        java.util.Collections.reverse(copy);
        return copy;
    }

    /** La cuenta que está recibiendo los cobros: la elegida si sigue activa; si no, la activa más nueva. */
    public synchronized Optional<Entry> receiving() {
        for (Entry e : entries) {
            if (e.active() && e.id().equals(chosenId)) {
                return Optional.of(e);
            }
        }
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).active()) {
                return Optional.of(entries.get(i));
            }
        }
        return Optional.empty();
    }

    /**
     * Una cuenta que quedó activa después de que se decidió dónde recibir y que no es la que recibe: la app
     * lo avisa para que el negocio elija. Vacío si no hay nada que decidir.
     */
    public synchronized Optional<Entry> ready() {
        Optional<Entry> now = receiving();
        if (now.isEmpty()) {
            return Optional.empty();
        }
        Instant decided = now.get().id().equals(chosenId) ? chosenAt : activation(now.get());
        Entry found = null;
        for (Entry e : entries) {
            if (e.active() && !e.id().equals(now.get().id()) && activation(e).isAfter(decided)
                    && (found == null || activation(e).isAfter(activation(found)))) {
                found = e;
            }
        }
        return Optional.ofNullable(found);
    }

    private static Instant activation(Entry e) {
        return e.activatedAt() == null ? e.registeredAt() : e.activatedAt();
    }

    /**
     * El negocio elige cuál de sus cuentas activas recibe los cobros a partir de ahora. Lanza
     * {@link Invalid} si esa cuenta no existe o todavía no está activa.
     */
    public synchronized Entry choose(String id) {
        for (Entry e : entries) {
            if (e.id().equals(id)) {
                if (!e.active()) {
                    throw new Invalid("account", "Esa cuenta todavía no está activa: no puede recibir.");
                }
                chosenId = e.id();
                chosenAt = clock.instant();
                save();
                return e;
            }
        }
        throw new Invalid("account", "No encuentro esa cuenta.");
    }

    /** Identificador de Pey de la cuenta que recibe, o cadena vacía si todavía no hay una activa. */
    public String receivingId() {
        return receiving().map(Entry::id).orElse("");
    }

    /** En una palabra, para la pantalla: none, pending, active o error. */
    public String state() {
        if (receiving().isPresent()) {
            return "active";
        }
        return latest().map(e -> e.waiting() ? "pending" : "error").orElse("none");
    }

    // ------------------------------------------------------------------ validación

    /** El nombre del titular como se va a mandar, o {@link Invalid}. */
    public static String cleanHolder(String holder) {
        String clean = holder == null ? "" : holder.strip().replaceAll("\\s+", " ");
        if (clean.isEmpty()) {
            throw new Invalid("holder", "Escribe el nombre del titular de la cuenta.");
        }
        if (clean.length() < 3 || clean.length() > 120) {
            throw new Invalid("holder", "El nombre del titular debe tener entre 3 y 120 letras.");
        }
        if (clean.chars().anyMatch(Character::isISOControl) || clean.contains("<") || clean.contains(">")
                || clean.chars().noneMatch(Character::isLetter)) {
            throw new Invalid("holder", "Escribe el nombre tal como aparece en tu banco.");
        }
        return clean;
    }

    /** Los 18 dígitos de la CLABE, o {@link Invalid}. */
    public static String cleanClabe(String raw) {
        String clabe = Clabe.digits(raw);
        if (clabe.isEmpty()) {
            throw new Invalid("clabe", "Escribe tu CLABE: son 18 dígitos.");
        }
        if (!clabe.matches("[0-9]+")) {
            throw new Invalid("clabe", "La CLABE solo lleva números.");
        }
        if (clabe.length() != 18) {
            throw new Invalid("clabe", "La CLABE tiene 18 dígitos; escribiste " + clabe.length() + ".");
        }
        if (!Clabe.valid(clabe)) {
            throw new Invalid("clabe", "Esa CLABE tiene un dígito mal. Revísala contra la de tu banco.");
        }
        return clabe;
    }

    /** PERSON o BUSINESS, o {@link Invalid}. */
    public static String cleanEntity(String entity) {
        String clean = entity == null ? "" : entity.strip().toUpperCase(java.util.Locale.ROOT);
        if (!clean.equals("PERSON") && !clean.equals("BUSINESS")) {
            throw new Invalid("entity", "Elige si la cuenta es de una persona o de un negocio.");
        }
        return clean;
    }

    // ------------------------------------------------------------------ registrar y seguir el alta

    /**
     * Registra la cuenta en Pey y la deja en trámite. Lanza {@link Invalid} si un dato no pasa y
     * {@link PaymentException} si Pey la rechaza o no responde.
     */
    public Entry register(String holder, String clabe, String entity) {
        PeyClient pey = client;
        if (pey == null) {
            throw new Invalid(null, "Los cobros son de demostración: no hace falta registrar una cuenta.");
        }
        String cleanHolder = cleanHolder(holder);
        String cleanClabe = cleanClabe(clabe);
        String cleanEntity = cleanEntity(entity);
        Instant now = clock.instant();
        synchronized (this) {
            while (!recent.isEmpty() && Duration.between(recent.peekFirst(), now).toHours() >= 1) {
                recent.removeFirst();
            }
            if (recent.size() >= MAX_PER_HOUR) {
                throw new Invalid(null, "Ya registraste varias cuentas hace poco. Inténtalo en una hora.");
            }
            recent.addLast(now);
        }
        // La llamada a Pey va fuera del candado: mientras responde, los cobros siguen saliendo.
        PeyClient.BankAccount created = pey.registerBankAccount("SaySo", cleanHolder, cleanClabe, cleanEntity);
        Entry entry = new Entry(created.id(), cleanHolder, cleanEntity, Clabe.bank(cleanClabe),
                Clabe.ending(cleanClabe), known(created.status()), "", now, now,
                "ACTIVE".equals(known(created.status())) ? now : null);
        synchronized (this) {
            entries.add(entry);
            while (entries.size() > KEPT) {
                entries.remove(0);
            }
            save();
        }
        return entry;
    }

    /**
     * La última cuenta, con todo al día: por cada cuenta que siga en trámite y lleve un minuto sin
     * consultarse, se le pregunta a Pey. Si Pey no responde, se queda lo último que se supo.
     */
    public Optional<Entry> refreshed() {
        PeyClient pey = client;
        if (pey == null) {
            return latest();
        }
        Instant now = clock.instant();
        List<Entry> due;
        synchronized (this) {
            due = entries.stream().filter(e -> e.waiting()
                    && Duration.between(e.checkedAt(), now).compareTo(CHECK_EVERY) >= 0).toList();
        }
        for (Entry e : due) {
            try {
                PeyClient.BankAccount seen = pey.bankAccount(e.id());
                update(e.id(), known(seen.status()), seen.errorMessage());
            } catch (PaymentException failed) {
                // Se vuelve a intentar en la siguiente consulta.
            }
        }
        return latest();
    }

    /** Pey avisó que la cuenta ya puede recibir. Devuelve false si no es una cuenta de esta app. */
    public boolean activated(String id) {
        return update(id, "ACTIVE", "");
    }

    private synchronized boolean update(String id, String status, String error) {
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            if (e.id().equals(id)) {
                // Una cuenta activa no vuelve a «en trámite» por una respuesta atrasada.
                String next = e.active() ? "ACTIVE" : status;
                entries.set(i, e.with(next, "ERROR".equals(next) ? clip(error) : "", clock.instant()));
                save();
                return true;
            }
        }
        return false;
    }

    private static String known(String status) {
        return switch (status == null ? "" : status) {
            case "PROCESSING", "ACTIVE", "ERROR" -> status;
            default -> "PENDING";
        };
    }

    private static String clip(String text) {
        String clean = text == null ? "" : text.replaceAll("[\\p{Cntrl}<>]", " ").strip();
        // Por si el motivo trae la cuenta completa: en la app solo viven los últimos cuatro dígitos.
        clean = clean.replaceAll("[0-9]{10,}", "…");
        return clean.length() > 160 ? clean.substring(0, 160) : clean;
    }

    // ------------------------------------------------------------------ archivo

    private void load() {
        if (db == null) {
            loadFile();
            return;
        }
        try {
            if (db.isEmpty("receiving_accounts") && file != null && Files.isRegularFile(file)) {
                // Primer arranque con base de datos: se importa lo que había en el archivo, que queda como respaldo.
                loadFile();
                saveDb();
                return;
            }
            for (var row : db.jdbc().queryForList("SELECT id, holder, entity, bank, ending, status, error, "
                    + "registered_ms, checked_ms, activated_ms FROM receiving_accounts ORDER BY ordinal")) {
                Object activated = row.get("activated_ms");
                entries.add(new Entry((String) row.get("id"), (String) row.get("holder"), (String) row.get("entity"),
                        (String) row.get("bank"), (String) row.get("ending"), known((String) row.get("status")),
                        (String) row.get("error"), Instant.ofEpochMilli(((Number) row.get("registered_ms")).longValue()),
                        Instant.ofEpochMilli(((Number) row.get("checked_ms")).longValue()),
                        activated == null ? null : Instant.ofEpochMilli(((Number) activated).longValue())));
            }
            for (var row : db.jdbc().queryForList("SELECT chosen_id, chosen_ms FROM receiving_choice WHERE id = 1")) {
                chosenId = (String) row.get("chosen_id");
                chosenAt = Instant.ofEpochMilli(((Number) row.get("chosen_ms")).longValue());
            }
        } catch (DataAccessException e) {
            throw new IllegalStateException("No pude leer la cuenta de cobro de la base de datos: " + e.getMessage(), e);
        }
    }

    /** Deja las tablas igual que la memoria, todo dentro de una sola transacción: o queda completo o no cambia. */
    private void saveDb() {
        try {
            db.tx(() -> {
                var jdbc = db.jdbc();
                int ordinal = 0;
                for (Entry e : entries) {
                    jdbc.update("INSERT INTO receiving_accounts (id, ordinal, holder, entity, bank, ending, status, "
                            + "error, registered_ms, checked_ms, activated_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                            + "ON DUPLICATE KEY UPDATE ordinal = VALUES(ordinal), holder = VALUES(holder), "
                            + "entity = VALUES(entity), bank = VALUES(bank), ending = VALUES(ending), "
                            + "status = VALUES(status), error = VALUES(error), registered_ms = VALUES(registered_ms), "
                            + "checked_ms = VALUES(checked_ms), activated_ms = VALUES(activated_ms)",
                            e.id(), ordinal++, e.holder(), "BUSINESS".equals(e.entity()) ? "BUSINESS" : "PERSON",
                            e.bank(), e.ending(), known(e.status()), e.error() == null ? "" : e.error(),
                            e.registeredAt().toEpochMilli(), e.checkedAt().toEpochMilli(),
                            e.activatedAt() == null ? null : e.activatedAt().toEpochMilli());
                }
                if (entries.isEmpty()) {
                    jdbc.update("DELETE FROM receiving_accounts");
                } else {
                    // Las que ya no están en la lista (solo se guardan las últimas cinco) salen de la tabla.
                    String marks = String.join(", ", java.util.Collections.nCopies(entries.size(), "?"));
                    jdbc.update("DELETE FROM receiving_accounts WHERE id NOT IN (" + marks + ")",
                            entries.stream().map(Entry::id).toArray());
                }
                if (chosenId.isEmpty()) {
                    jdbc.update("DELETE FROM receiving_choice");
                } else {
                    jdbc.update("INSERT INTO receiving_choice (id, chosen_id, chosen_ms) VALUES (1, ?, ?) "
                            + "ON DUPLICATE KEY UPDATE chosen_id = VALUES(chosen_id), chosen_ms = VALUES(chosen_ms)",
                            chosenId, chosenAt.toEpochMilli());
                }
            });
            DurableFiles.storeSaved("receiving_accounts");
        } catch (RuntimeException e) {
            DurableFiles.storeFailed("receiving_accounts", e);
            throw new IllegalStateException("No pude guardar la cuenta de cobro: " + e.getClass().getSimpleName(), e);
        }
    }

    private void loadFile() {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            JsonNode root = json.readTree(file.toFile());
            for (JsonNode n : root.path("accounts")) {
                entries.add(new Entry(n.path("id").asText(), n.path("holder").asText(), n.path("entity").asText(),
                        n.path("bank").asText(""), n.path("ending").asText(""), known(n.path("status").asText()),
                        n.path("error").asText(""), Instant.parse(n.path("registeredAt").asText()),
                        Instant.parse(n.path("checkedAt").asText()),
                        n.hasNonNull("activatedAt") ? Instant.parse(n.path("activatedAt").asText()) : null));
            }
            chosenId = root.path("chosen").asText("");
            chosenAt = root.hasNonNull("chosenAt") ? Instant.parse(root.path("chosenAt").asText()) : Instant.EPOCH;
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("No pude leer la cuenta de cobro en " + file + ": " + e.getMessage(), e);
        }
    }

    private void save() {
        if (db != null) {
            saveDb();
            return;
        }
        if (file == null) {
            return;
        }
        ObjectNode root = json.createObjectNode();
        if (!chosenId.isEmpty()) {
            root.put("chosen", chosenId).put("chosenAt", chosenAt.toString());
        }
        ArrayNode list = root.putArray("accounts");
        for (Entry e : entries) {
            ObjectNode n = list.addObject().put("id", e.id()).put("holder", e.holder()).put("entity", e.entity())
                    .put("bank", e.bank()).put("ending", e.ending()).put("status", e.status())
                    .put("error", e.error()).put("registeredAt", e.registeredAt().toString())
                    .put("checkedAt", e.checkedAt().toString());
            if (e.activatedAt() != null) {
                n.put("activatedAt", e.activatedAt().toString());
            }
        }
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            json.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), root);
            DurableFiles.replace(tmp, file);
        } catch (IOException e) {
            DurableFiles.failed(file, e);
            throw new IllegalStateException("No pude guardar la cuenta de cobro: " + e.getMessage(), e);
        }
    }
}
