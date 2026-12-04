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
import mx.vozpagos.storage.DurableFiles;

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
    private final Path file;
    private final Clock clock;

    /** @param file dónde se guardan, o null para tenerlas solo en memoria */
    public Bills(Path file, Clock clock) {
        this.file = file;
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
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            for (JsonNode n : json.readTree(file.toFile()).path("bills")) {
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
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("No pude leer las cuentas en " + file + ": " + e.getMessage(), e);
        }
    }

    private void save() {
        if (file == null) {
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
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            json.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), root);
            DurableFiles.replace(tmp, file);
        } catch (IOException e) {
            DurableFiles.failed(file, e);
            throw new IllegalStateException("No pude guardar las cuentas: " + e.getMessage(), e);
        }
    }
}
