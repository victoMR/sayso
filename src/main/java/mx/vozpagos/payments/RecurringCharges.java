package mx.vozpagos.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.RowSync;
import mx.vozpagos.storage.Snapshot;

/**
 * Cobros recurrentes: «cobra 300 pesos cada semana por clases».
 *
 * <p>Un cobro CoDi lo aprueba quien paga, cada vez, desde su banco: no existe el cargo automático. Por
 * eso un cobro recurrente aquí es una agenda: guarda monto, concepto y cada cuánto, avisa el día que
 * toca y deja el cobro listo con una palabra. El siguiente periodo empieza cuando el cobro se paga.
 *
 * <p>Con un archivo configurado la agenda se guarda en disco en cada cambio y se recupera al arrancar.
 * Sin archivo vive solo en memoria (así la usan las pruebas).
 */
public class RecurringCharges {

    public enum Frequency {
        DAILY("cada día", "(cada d[ií]a|diari[oa]s?|diariamente|todos los d[ií]as|al d[ií]a|por d[ií]a)"),
        WEEKLY("cada semana", "(cada semana|semanal(es|mente)?|a la semana|todas las semanas|por semana"
                + "|cada (lunes|martes|mi[eé]rcoles|jueves|viernes|s[aá]bado|domingo)|cada (7|siete) d[ií]as)"),
        BIWEEKLY("cada quincena", "(cada quincena|quincenal(es|mente)?|a la quincena|por quincena"
                + "|cada (15|quince) d[ií]as|cada (2|dos) semanas)"),
        MONTHLY("cada mes", "(cada mes|mensual(es|mente)?|al mes|todos los meses|por mes|cada (30|treinta) d[ií]as)");

        private final String spoken;
        private final Pattern pattern;

        Frequency(String spoken, String regex) {
            this.spoken = spoken;
            this.pattern = Pattern.compile("(?iu)(?<![\\p{L}\\d])" + regex + "(?![\\p{L}\\d])");
        }

        /** «cada semana», «cada mes»… */
        public String spoken() {
            return spoken;
        }

        public LocalDate next(LocalDate from) {
            return switch (this) {
                case DAILY -> from.plusDays(1);
                case WEEKLY -> from.plusWeeks(1);
                case BIWEEKLY -> from.plusDays(15);
                case MONTHLY -> from.plusMonths(1);
            };
        }

        /** La frecuencia que dice la frase (con o sin acentos), o null. */
        public static Frequency in(String text) {
            if (text == null) {
                return null;
            }
            for (Frequency f : values()) {
                if (f.pattern.matcher(text).find()) {
                    return f;
                }
            }
            return null;
        }

        /** La frase sin la parte que dice cada cuánto, para leer monto y concepto sin confusiones. */
        public static String strip(String text) {
            if (text == null) {
                return null;
            }
            String out = text;
            for (Frequency f : values()) {
                out = f.pattern.matcher(out).replaceAll(" ");
            }
            return out.replaceAll("\\s+", " ").trim();
        }
    }

    /**
     * @param nextDue      día en que toca el siguiente cobro
     * @param openChargeId cobro ya generado para este periodo que sigue sin pagarse, o null
     */
    public record Recurring(String id, String accountId, long amountCentavos, String concept, Frequency frequency,
                            LocalDate nextDue, String openChargeId) {

        public boolean dueOn(LocalDate day) {
            return openChargeId == null && !nextDue.isAfter(day);
        }
    }

    public static final int MAX_PER_ACCOUNT = 20;

    private final PaymentGateway gateway;
    private final Clock clock;
    private final Map<String, List<Recurring>> byAccount = new HashMap<>();
    private long sequence;
    /** Archivo JSON donde se guarda la agenda, o null para no guardarla. */
    private final Path file;
    private static final RowSync.Table RECURRING = RowSync.Table.of("recurring_charges", "id");

    private final Snapshot snap;
    /** La tabla donde vive la agenda; null sin base de datos (entonces va a archivo o a memoria). */
    private final RowSync rows;
    private final boolean viaDb;
    private final boolean restored;
    private static final ObjectMapper JSON = new ObjectMapper();

    public RecurringCharges(PaymentGateway gateway, Clock clock) {
        this(gateway, clock, null);
    }

    /** @param file archivo de la agenda; si existe se carga, y cada cambio se guarda ahí */
    public RecurringCharges(PaymentGateway gateway, Clock clock, Path file) {
        this(gateway, clock, file, null);
    }

    /** @param db la base de datos: si hay, la agenda vive ahí y {@code file} solo se importa una vez */
    public RecurringCharges(PaymentGateway gateway, Clock clock, Path file, Db db) {
        this.gateway = gateway;
        this.clock = clock;
        this.file = file;
        this.viaDb = db != null;
        this.snap = Snapshot.of("recurring", "la agenda de cobros recurrentes", file, db);
        this.rows = db == null ? null : new RowSync(db, "recurring", RECURRING);
        this.restored = load();
    }

    /** ¿Arrancó con una agenda guardada? (Si no, es la primera vez o el archivo no se pudo leer.) */
    public boolean restored() {
        return restored;
    }

    private boolean load() {
        if (rows != null && !rows.empty()) {
            loadRows();
            return true;
        }
        boolean fromDocument = loadDocument();
        if (rows != null && fromDocument) {
            save(); // pasa la agenda de antes (archivo o documento) a la tabla, una sola vez
        }
        return fromDocument;
    }

    private void loadRows() {
        try {
            for (Map<String, Object> r : rows.read(RECURRING, "account_id, ordinal")) {
                Recurring rec = new Recurring((String) r.get("id"), (String) r.get("account_id"),
                        ((Number) r.get("amount_centavos")).longValue(), (String) r.get("concept"),
                        Frequency.valueOf((String) r.get("frequency")),
                        ((java.sql.Date) r.get("next_due")).toLocalDate(), (String) r.get("open_charge_id"));
                byAccount.computeIfAbsent(rec.accountId(), k -> new ArrayList<>()).add(rec);
                if (rec.id().matches("rec-\\d{1,15}")) {
                    sequence = Math.max(sequence, Long.parseLong(rec.id().substring(4)));
                }
            }
            rows.prime(buildRows());
        } catch (RuntimeException e) {
            throw new IllegalStateException("La agenda de cobros recurrentes de la base no se pudo leer: "
                    + e.getMessage(), e);
        }
    }

    private Map<String, List<Map<String, Object>>> buildRows() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (List<Recurring> list : byAccount.values()) {
            int ordinal = 0;
            for (Recurring r : list) {
                out.add(RowSync.row("id", r.id(), "account_id", r.accountId(), "ordinal", ordinal++,
                        "amount_centavos", r.amountCentavos(), "concept", r.concept(),
                        "frequency", r.frequency().name(), "next_due", java.sql.Date.valueOf(r.nextDue()),
                        "open_charge_id", r.openChargeId()));
            }
        }
        return Map.of("recurring_charges", out);
    }

    private boolean loadDocument() {
        JsonNode root;
        try {
            root = snap.read();
        } catch (RuntimeException e) {
            if (viaDb) {
                // Con la base no se arranca con la agenda vacía: el siguiente guardado borraría la de verdad.
                throw e;
            }
            setAside();
            return false;
        }
        if (root == null) {
            return false;
        }
        try {
            for (JsonNode n : root.path("recurring")) {
                Recurring r = new Recurring(n.path("id").asText(), n.path("accountId").asText(),
                        n.path("amountCentavos").asLong(), n.hasNonNull("concept") ? n.get("concept").asText() : null,
                        Frequency.valueOf(n.path("frequency").asText()), LocalDate.parse(n.path("nextDue").asText()),
                        n.hasNonNull("openChargeId") ? n.get("openChargeId").asText() : null);
                if (r.id().isBlank() || r.accountId().isBlank() || r.amountCentavos() <= 0) {
                    throw new IllegalArgumentException("registro incompleto");
                }
                byAccount.computeIfAbsent(r.accountId(), k -> new ArrayList<>()).add(r);
                if (r.id().matches("rec-\\d{1,15}")) {
                    sequence = Math.max(sequence, Long.parseLong(r.id().substring(4)));
                }
            }
            return true;
        } catch (RuntimeException e) {
            if (viaDb) {
                throw new IllegalStateException("La agenda de cobros recurrentes de la base no se pudo leer: "
                        + e.getMessage(), e);
            }
            byAccount.clear();
            sequence = 0;
            setAside();
            return false;
        }
    }

    /** Un archivo ilegible no se pisa: se aparta para poder revisarlo y se empieza con la agenda vacía. */
    private void setAside() {
        byAccount.clear();
        sequence = 0;
        try {
            Files.move(file, file.resolveSibling(file.getFileName() + ".ilegible"),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ignored) {
            // si ni siquiera se puede apartar, el siguiente guardado lo reemplaza
        }
    }

    /** Guarda toda la agenda. Escribe a un temporal y lo renombra, para no dejar un archivo a medias. */
    private void save() {
        if (rows != null) {
            try {
                rows.commit(buildRows());
            } catch (IllegalStateException e) {
                // El cambio ya quedó en memoria: no se deshace por no poder escribir, pero se avisa (y la salud lo marca).
                org.slf4j.LoggerFactory.getLogger(RecurringCharges.class)
                        .warn("No se pudo guardar la agenda de cobros recurrentes: {}", e.getMessage());
            }
            return;
        }
        if (!snap.enabled()) {
            return;
        }
        ObjectNode root = JSON.createObjectNode();
        root.put("version", 1);
        ArrayNode items = root.putArray("recurring");
        byAccount.values().forEach(list -> list.forEach(r -> {
            ObjectNode n = items.addObject();
            n.put("id", r.id());
            n.put("accountId", r.accountId());
            n.put("amountCentavos", r.amountCentavos());
            n.put("concept", r.concept());
            n.put("frequency", r.frequency().name());
            n.put("nextDue", r.nextDue().toString());
            n.put("openChargeId", r.openChargeId());
        }));
        try {
            snap.write(root);
        } catch (IllegalStateException e) {
            // El cambio ya quedó en memoria: no se deshace por no poder escribir, pero se avisa (y la salud lo marca).
            org.slf4j.LoggerFactory.getLogger(RecurringCharges.class)
                    .warn("No se pudo guardar la agenda de cobros recurrentes: {}", e.getMessage());
        }
    }

    public LocalDate today() {
        return clock.instant().atZone(DaySales.MEXICO).toLocalDate();
    }

    /** Programa un cobro. {@code firstChargeId}: cobro ya generado para el primer periodo, o null. */
    public synchronized Recurring create(String accountId, long amountCentavos, String concept,
                                         Frequency frequency, LocalDate firstDue, String firstChargeId) {
        if (amountCentavos <= 0 || frequency == null || firstDue == null) {
            throw new IllegalArgumentException("Cobro recurrente inválido");
        }
        List<Recurring> list = byAccount.computeIfAbsent(accountId, k -> new ArrayList<>());
        if (list.size() >= MAX_PER_ACCOUNT) {
            throw new PaymentException(PaymentException.Code.LIMIT_EXCEEDED, "Ya tienes " + MAX_PER_ACCOUNT + " cobros recurrentes. Quita uno primero.");
        }
        Recurring r = new Recurring("rec-" + (++sequence), accountId, amountCentavos,
                concept == null || concept.isBlank() ? null : concept.strip(), frequency, firstDue, firstChargeId);
        list.add(r);
        save();
        return r;
    }

    /** Cobros recurrentes de la cuenta, primero el que toca antes, ya al día con los pagos recibidos. */
    public synchronized List<Recurring> list(String accountId) {
        List<Recurring> list = byAccount.getOrDefault(accountId, new ArrayList<>());
        LocalDate today = today();
        List<Recurring> before = List.copyOf(list);
        list.replaceAll(r -> settle(r, today));
        if (!before.equals(list)) {
            save();
        }
        List<Recurring> out = new ArrayList<>(list);
        out.sort(Comparator.comparing(Recurring::nextDue));
        return List.copyOf(out);
    }

    public synchronized Optional<Recurring> find(String accountId, String id) {
        return list(accountId).stream().filter(r -> r.id().equals(id)).findFirst();
    }

    /** Anota el cobro generado para el periodo en curso. */
    public synchronized void attach(String accountId, String id, String chargeId) {
        byAccount.getOrDefault(accountId, new ArrayList<>())
                .replaceAll(r -> r.id().equals(id) ? with(r, r.nextDue(), chargeId) : r);
        save();
    }

    public synchronized boolean remove(String accountId, String id) {
        List<Recurring> list = byAccount.get(accountId);
        boolean removed = list != null && list.removeIf(r -> r.id().equals(id));
        if (removed) {
            save();
        }
        return removed;
    }

    /** Si el cobro del periodo ya se pagó, pasa al siguiente; si venció o se canceló, vuelve a tocar. */
    private Recurring settle(Recurring r, LocalDate today) {
        if (r.openChargeId() == null) {
            return r;
        }
        ChargeStatus status;
        try {
            status = gateway.chargeStatus(r.openChargeId()).status();
        } catch (PaymentException e) {
            if (e.code() == PaymentException.Code.UNKNOWN_CHARGE) {
                // La pasarela ya no conoce ese cobro (por ejemplo, tras un reinicio): vuelve a tocar.
                return with(r, r.nextDue(), null);
            }
            return r;
        } catch (RuntimeException e) {
            return r; // sin respuesta de la pasarela: se queda como está
        }
        if (status == ChargeStatus.PENDING) {
            return r;
        }
        if (status != ChargeStatus.PAID) {
            return with(r, r.nextDue(), null);
        }
        LocalDate next = r.frequency().next(r.nextDue());
        while (!next.isAfter(today)) {
            next = r.frequency().next(next); // periodos que ya pasaron no se acumulan
        }
        return with(r, next, null);
    }

    private static Recurring with(Recurring r, LocalDate nextDue, String openChargeId) {
        return new Recurring(r.id(), r.accountId(), r.amountCentavos(), r.concept(), r.frequency(), nextDue,
                openChargeId);
    }
}
