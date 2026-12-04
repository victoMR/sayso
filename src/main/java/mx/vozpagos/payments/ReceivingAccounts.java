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
import mx.vozpagos.storage.DurableFiles;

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
                        String error, Instant registeredAt, Instant checkedAt) {

        public boolean active() {
            return "ACTIVE".equals(status);
        }

        public boolean waiting() {
            return "PENDING".equals(status) || "PROCESSING".equals(status);
        }

        Entry with(String newStatus, String newError, Instant when) {
            return new Entry(id, holder, entity, bank, ending, newStatus, newError, registeredAt, when);
        }
    }

    private static final int KEPT = 5;
    private static final int MAX_PER_HOUR = 3;
    private static final Duration CHECK_EVERY = Duration.ofSeconds(60);

    private final ObjectMapper json = new ObjectMapper();
    /** De la más vieja a la más nueva. */
    private final List<Entry> entries = new ArrayList<>();
    private final Deque<Instant> recent = new ArrayDeque<>();
    private final Path file;
    private final Clock clock;
    private volatile PeyClient client;

    /** @param file dónde se guarda, o null para tenerlo solo en memoria */
    public ReceivingAccounts(Path file, Clock clock) {
        this.file = file;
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

    /** La cuenta que está recibiendo los cobros: la activa más nueva. */
    public synchronized Optional<Entry> receiving() {
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).active()) {
                return Optional.of(entries.get(i));
            }
        }
        return Optional.empty();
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
                Clabe.ending(cleanClabe), known(created.status()), "", now, now);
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
     * La última cuenta, con su estado al día: si sigue en trámite y ya pasó un minuto desde la última
     * consulta, se le pregunta a Pey. Si Pey no responde, se devuelve lo último que se supo.
     */
    public Optional<Entry> refreshed() {
        Optional<Entry> last = latest();
        PeyClient pey = client;
        if (pey == null || last.isEmpty() || !last.get().waiting()
                || Duration.between(last.get().checkedAt(), clock.instant()).compareTo(CHECK_EVERY) < 0) {
            return last;
        }
        PeyClient.BankAccount seen;
        try {
            seen = pey.bankAccount(last.get().id());
        } catch (PaymentException e) {
            return last;
        }
        update(last.get().id(), known(seen.status()), seen.errorMessage());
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
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            for (JsonNode n : json.readTree(file.toFile()).path("accounts")) {
                entries.add(new Entry(n.path("id").asText(), n.path("holder").asText(), n.path("entity").asText(),
                        n.path("bank").asText(""), n.path("ending").asText(""), known(n.path("status").asText()),
                        n.path("error").asText(""), Instant.parse(n.path("registeredAt").asText()),
                        Instant.parse(n.path("checkedAt").asText())));
            }
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("No pude leer la cuenta de cobro en " + file + ": " + e.getMessage(), e);
        }
    }

    private void save() {
        if (file == null) {
            return;
        }
        ObjectNode root = json.createObjectNode();
        ArrayNode list = root.putArray("accounts");
        for (Entry e : entries) {
            list.addObject().put("id", e.id()).put("holder", e.holder()).put("entity", e.entity())
                    .put("bank", e.bank()).put("ending", e.ending()).put("status", e.status())
                    .put("error", e.error()).put("registeredAt", e.registeredAt().toString())
                    .put("checkedAt", e.checkedAt().toString());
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
