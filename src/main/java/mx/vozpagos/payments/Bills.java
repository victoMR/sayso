package mx.vozpagos.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.vozpagos.payments.PaymentException.Code;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.RowSync;
import mx.vozpagos.storage.Snapshot;

/**
 * Cuentas divididas que se comparten por link: cada persona tiene su nombre y su parte.
 *
 * <p>Aquí solo se guarda quién debe cuánto y qué cobros se generaron para cada parte. Si una parte está
 * pagada lo dice la pasarela, no este archivo: nadie puede marcarse como «ya pagué».
 */
public class Bills {

    public static final int MAX_NAME = 24;
    private static final int MAX_BILLS = 300;
    /** Una cuenta se puede pagar durante tres días; después su link deja de abrir. */
    private static final Duration LIFE = Duration.ofDays(3);

    /** @param chargeIds cobros generados para esta parte, del más viejo al más nuevo */
    public record Part(String name, long amountCentavos, List<String> chargeIds) {
    }

    /** @param mineCentavos lo que absorbe quien cobra (su propia parte), cero si no es parte de la cuenta */
    public record Bill(String token, String accountId, String concept, long totalCentavos, long tipCentavos,
                       long mineCentavos, Instant createdAt, List<Part> parts) {
    }

    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Bill> bills = new LinkedHashMap<>();
    private static final RowSync.Table BILLS = RowSync.Table.of("bills", "token");
    private static final RowSync.Table PARTS = RowSync.Table.of("bill_parts", "token", "idx");
    private static final RowSync.Table PART_CHARGES = RowSync.Table.of("bill_part_charges", "token", "part_idx", "seq");

    private final Snapshot snap;
    /** Las tablas donde vive este almacén; null sin base de datos (entonces va a archivo o a memoria). */
    private final RowSync rows;
    private final Clock clock;

    /** @param file dónde se guardan, o null para tenerlas solo en memoria */
    public Bills(Path file, Clock clock) {
        this(file, clock, null);
    }

    /** @param db la base de datos: si hay, el estado vive ahí y {@code file} solo se importa una vez */
    public Bills(Path file, Clock clock, Db db) {
        this.snap = Snapshot.of("bills", "las cuentas divididas", file, db);
        this.rows = db == null ? null : new RowSync(db, "bills", BILLS, PARTS, PART_CHARGES);
        this.clock = clock;
        load();
    }

    /**
     * @param shares lo que paga cada persona, ya validado con {@link BillSplit#plan}
     * @param names  nombre de cada una, en el mismo orden; los vacíos quedan como «Persona N»
     */
    public synchronized Bill create(String accountId, String concept, BillSplit.Plan plan, List<Long> shares,
                                    List<String> names) {
        prune();
        List<Part> parts = new ArrayList<>();
        for (int i = 0; i < shares.size(); i++) {
            String raw = names != null && i < names.size() && names.get(i) != null ? names.get(i) : "";
            String name = raw.replaceAll("[\\p{Cntrl}<>]", " ").replaceAll("\\s+", " ").strip();
            if (name.length() > MAX_NAME) {
                name = name.substring(0, MAX_NAME).strip();
            }
            parts.add(new Part(name.isEmpty() ? "Persona " + (i + 1) : name, shares.get(i), List.of()));
        }
        byte[] b = new byte[12];
        random.nextBytes(b);
        Bill bill = new Bill(HexFormat.of().formatHex(b), accountId, concept == null ? "" : concept,
                plan.totalCentavos(), plan.tipCentavos(), plan.mineCentavos(), clock.instant(), List.copyOf(parts));
        bills.put(bill.token(), bill);
        save();
        return bill;
    }

    /** La cuenta de ese link, o null si no existe o ya caducó. */
    public synchronized Bill find(String token) {
        Bill bill = token == null ? null : bills.get(token);
        return bill == null || expired(bill) ? null : bill;
    }

    /** Anota un cobro nuevo en una parte de la cuenta. */
    public synchronized Bill attach(String token, int index, String chargeId) {
        Bill bill = find(token);
        if (bill == null || index < 0 || index >= bill.parts().size()) {
            throw new PaymentException(Code.INVALID_REQUEST, "Esa parte de la cuenta no existe.");
        }
        List<Part> parts = new ArrayList<>(bill.parts());
        Part part = parts.get(index);
        List<String> ids = new ArrayList<>(part.chargeIds());
        ids.add(chargeId);
        parts.set(index, new Part(part.name(), part.amountCentavos(), List.copyOf(ids)));
        Bill updated = new Bill(bill.token(), bill.accountId(), bill.concept(), bill.totalCentavos(),
                bill.tipCentavos(), bill.mineCentavos(), bill.createdAt(), List.copyOf(parts));
        bills.put(token, updated);
        save();
        return updated;
    }

    private boolean expired(Bill bill) {
        return bill.createdAt().plus(LIFE).isBefore(clock.instant());
    }

    private void prune() {
        bills.values().removeIf(this::expired);
        while (bills.size() >= MAX_BILLS) {
            bills.remove(bills.keySet().iterator().next());
        }
    }

    // ------------------------------------------------------------------ archivo

    private void load() {
        if (rows != null && !rows.empty()) {
            loadRows();
            return;
        }
        loadDocument();
        if (rows != null && !bills.isEmpty()) {
            save(); // pasa las cuentas de antes (archivo o documento) a las tablas, una sola vez
        }
    }

    private void loadRows() {
        try {
            Map<String, Map<Integer, List<String>>> charges = new LinkedHashMap<>();
            for (Map<String, Object> r : rows.read(PART_CHARGES, "token, part_idx, seq")) {
                charges.computeIfAbsent((String) r.get("token"), k -> new LinkedHashMap<>())
                        .computeIfAbsent(((Number) r.get("part_idx")).intValue(), k -> new ArrayList<>())
                        .add((String) r.get("charge_id"));
            }
            Map<String, List<Part>> parts = new LinkedHashMap<>();
            for (Map<String, Object> r : rows.read(PARTS, "token, idx")) {
                String token = (String) r.get("token");
                int idx = ((Number) r.get("idx")).intValue();
                parts.computeIfAbsent(token, k -> new ArrayList<>()).add(new Part((String) r.get("name"),
                        ((Number) r.get("amount_centavos")).longValue(),
                        List.copyOf(charges.getOrDefault(token, Map.of()).getOrDefault(idx, List.of()))));
            }
            for (Map<String, Object> r : rows.read(BILLS, "ordinal")) {
                String token = (String) r.get("token");
                bills.put(token, new Bill(token, (String) r.get("account_id"), (String) r.get("concept"),
                        ((Number) r.get("total_centavos")).longValue(), ((Number) r.get("tip_centavos")).longValue(),
                        ((Number) r.get("mine_centavos")).longValue(),
                        Instant.ofEpochMilli(((Number) r.get("created_ms")).longValue()),
                        List.copyOf(parts.getOrDefault(token, List.of()))));
            }
            rows.prime(buildRows());
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer las cuentas de la base de datos: " + e.getMessage(), e);
        }
    }

    private Map<String, List<Map<String, Object>>> buildRows() {
        List<Map<String, Object>> billRows = new ArrayList<>();
        List<Map<String, Object>> partRows = new ArrayList<>();
        List<Map<String, Object>> chargeRows = new ArrayList<>();
        int ordinal = 0;
        for (Bill bill : bills.values()) {
            billRows.add(RowSync.row("token", bill.token(), "ordinal", ordinal++, "account_id", bill.accountId(),
                    "concept", bill.concept(), "total_centavos", bill.totalCentavos(),
                    "tip_centavos", bill.tipCentavos(), "mine_centavos", bill.mineCentavos(),
                    "created_ms", bill.createdAt().toEpochMilli()));
            for (int i = 0; i < bill.parts().size(); i++) {
                Part part = bill.parts().get(i);
                partRows.add(RowSync.row("token", bill.token(), "idx", i, "name", part.name(),
                        "amount_centavos", part.amountCentavos()));
                for (int c = 0; c < part.chargeIds().size(); c++) {
                    chargeRows.add(RowSync.row("token", bill.token(), "part_idx", i, "seq", c,
                            "charge_id", part.chargeIds().get(c)));
                }
            }
        }
        return Map.of("bills", billRows, "bill_parts", partRows, "bill_part_charges", chargeRows);
    }

    private void loadDocument() {
        JsonNode loaded = snap.read();
        if (loaded == null) {
            return;
        }
        try {
            for (JsonNode n : loaded.path("bills")) {
                List<Part> parts = new ArrayList<>();
                for (JsonNode p : n.path("parts")) {
                    List<String> ids = new ArrayList<>();
                    p.path("chargeIds").forEach(id -> ids.add(id.asText()));
                    parts.add(new Part(p.path("name").asText(), p.path("amountCentavos").asLong(), List.copyOf(ids)));
                }
                Bill bill = new Bill(n.path("token").asText(), n.path("accountId").asText(),
                        n.path("concept").asText(""), n.path("totalCentavos").asLong(),
                        n.path("tipCentavos").asLong(), n.path("mineCentavos").asLong(),
                        Instant.parse(n.path("createdAt").asText()), List.copyOf(parts));
                bills.put(bill.token(), bill);
            }
            prune();
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer las cuentas: " + e.getMessage(), e);
        }
    }

    private void save() {
        if (rows != null) {
            rows.commit(buildRows());
            return;
        }
        if (!snap.enabled()) {
            return;
        }
        ObjectNode root = json.createObjectNode();
        ArrayNode all = root.putArray("bills");
        for (Bill bill : bills.values()) {
            ObjectNode n = all.addObject();
            n.put("token", bill.token()).put("accountId", bill.accountId()).put("concept", bill.concept())
                    .put("totalCentavos", bill.totalCentavos()).put("tipCentavos", bill.tipCentavos())
                    .put("mineCentavos", bill.mineCentavos()).put("createdAt", bill.createdAt().toString());
            ArrayNode parts = n.putArray("parts");
            for (Part p : bill.parts()) {
                ObjectNode pn = parts.addObject().put("name", p.name()).put("amountCentavos", p.amountCentavos());
                ArrayNode ids = pn.putArray("chargeIds");
                p.chargeIds().forEach(ids::add);
            }
        }
        snap.write(root);
    }
}
