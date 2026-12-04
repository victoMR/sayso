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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.vozpagos.storage.DurableFiles;

/**
 * Lo que la app sabe de una venta además del cobro: qué productos llevaba, a nombre de quién, qué vendedor
 * la hizo y con qué tarjeta de sellos. De aquí salen la fila de pedidos por entregar, las existencias que
 * bajan, las ventas por vendedor y los sellos.
 *
 * <p>Nada de eso pasa al generar el cobro: pasa cuando la pasarela dice que se pagó ({@link #settle}).
 */
public class Orders {

    public static final int MAX_NAME = 24;
    public static final int MAX_PLACE = 24;
    public static final int MAX_NOTE = 60;
    private static final int MAX_ENTRIES = 3000;
    private static final Duration KEEP = Duration.ofDays(35);
    private static final Duration QUEUE_WINDOW = Duration.ofHours(24);

    /**
     * @param number      número de pedido del día (solo pedidos de la tienda; cero en ventas de mostrador)
     * @param store       true si nació en la tienda pública
     * @param paid        null mientras el cobro sigue pendiente
     * @param deliveredAt cuándo se entregó, o null
     * @param place       mesa o punto de entrega del código por el que se pidió, o null
     * @param note        lo que el cliente pidió avisar («sin cebolla»), o null
     * @param readyAt     cuándo el negocio avisó que ya está listo para recoger, o null
     */
    public record Entry(String chargeId, String accountId, int number, boolean store, String name, String sellerId,
                        String card, Map<String, Integer> lines, long amountCentavos, String concept,
                        Instant createdAt, Boolean paid, Instant deliveredAt, String place, String note,
                        Instant readyAt) {
        Entry with(Boolean nowPaid, Instant delivered) {
            return new Entry(chargeId, accountId, number, store, name, sellerId, card, lines, amountCentavos,
                    concept, createdAt, nowPaid, delivered, place, note, readyAt);
        }

        Entry ready(Instant at) {
            return new Entry(chargeId, accountId, number, store, name, sellerId, card, lines, amountCentavos,
                    concept, createdAt, paid, deliveredAt, place, note, at);
        }
    }

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Path file;
    private final Clock clock;
    private final PaymentGateway gateway;
    private final Catalog catalog;
    private final Loyalty loyalty;

    /** @param file dónde se guarda, o null para tenerlo solo en memoria */
    public Orders(Path file, Clock clock, PaymentGateway gateway, Catalog catalog, Loyalty loyalty) {
        this.file = file;
        this.clock = clock;
        this.gateway = gateway;
        this.catalog = catalog;
        this.loyalty = loyalty;
        load();
    }

    /** Anota una venta recién generada. Los pedidos de la tienda reciben su número del día. */
    public synchronized Entry record(Charge charge, boolean store, String name, String sellerId, String card,
                                     Map<String, Integer> lines) {
        return record(charge, store, name, sellerId, card, lines, null, null);
    }

    /** @param place mesa o punto de entrega; @param note lo que el cliente pidió avisar */
    public synchronized Entry record(Charge charge, boolean store, String name, String sellerId, String card,
                                     Map<String, Integer> lines, String place, String note) {
        LocalDate today = clock.instant().atZone(DaySales.MEXICO).toLocalDate();
        int number = !store ? 0 : 1 + (int) entries.values().stream()
                .filter(e -> e.store() && e.accountId().equals(charge.accountId())
                        && e.createdAt().atZone(DaySales.MEXICO).toLocalDate().equals(today)).count();
        Entry entry = new Entry(charge.id(), charge.accountId(), number, store, clean(name), sellerId, card,
                lines == null ? Map.of() : Map.copyOf(lines), charge.amountCentavos(), charge.concept(),
                clock.instant(), null, null, blankToNull(Pools.clean(place, MAX_PLACE)),
                blankToNull(Pools.clean(note, MAX_NOTE)), null);
        entries.put(entry.chargeId(), entry);
        prune();
        save();
        return entry;
    }

    public synchronized Entry find(String chargeId) {
        return chargeId == null ? null : entries.get(chargeId);
    }

    /** Pedidos de la tienda ya pagados y sin entregar, del más viejo al más nuevo. */
    public synchronized List<Entry> queue(String accountId) {
        settle(accountId);
        Instant since = clock.instant().minus(QUEUE_WINDOW);
        return entries.values().stream().filter(e -> e.accountId().equals(accountId) && e.store()
                && Boolean.TRUE.equals(e.paid()) && e.deliveredAt() == null && e.createdAt().isAfter(since)).toList();
    }

    public synchronized boolean deliver(String accountId, String chargeId) {
        Entry e = entries.get(chargeId);
        if (e == null || !e.accountId().equals(accountId) || !Boolean.TRUE.equals(e.paid()) || e.deliveredAt() != null) {
            return false;
        }
        entries.put(chargeId, e.with(true, clock.instant()));
        save();
        return true;
    }

    /** Avisa que un pedido pagado ya está listo para recoger. false si no aplica o ya se había avisado. */
    public synchronized boolean ready(String accountId, String chargeId) {
        Entry e = entries.get(chargeId);
        if (e == null || !e.accountId().equals(accountId) || !Boolean.TRUE.equals(e.paid())
                || e.deliveredAt() != null || e.readyAt() != null) {
            return false;
        }
        entries.put(chargeId, e.ready(clock.instant()));
        save();
        return true;
    }

    /** Todo lo que se pidió por el código de ese vendedor ese día, pagado o no, de lo más nuevo a lo más viejo. */
    public synchronized List<Entry> bySeller(String accountId, String sellerId, LocalDate day) {
        settle(accountId);
        List<Entry> out = new ArrayList<>(entries.values().stream().filter(e -> e.accountId().equals(accountId)
                && sellerId.equals(e.sellerId())
                && e.createdAt().atZone(DaySales.MEXICO).toLocalDate().equals(day)).toList());
        java.util.Collections.reverse(out);
        return out;
    }

    /** Ventas pagadas de ese vendedor en ese día. */
    public synchronized List<Entry> soldBy(String accountId, String sellerId, LocalDate day) {
        settle(accountId);
        return entries.values().stream().filter(e -> e.accountId().equals(accountId)
                && sellerId.equals(e.sellerId()) && Boolean.TRUE.equals(e.paid())
                && e.createdAt().atZone(DaySales.MEXICO).toLocalDate().equals(day)).toList();
    }

    /**
     * Pregunta a la pasarela por las ventas pendientes. Las que ya se pagaron descuentan existencias y dan
     * su sello, una sola vez; las que vencieron se olvidan.
     */
    public synchronized void settle(String accountId) {
        boolean changed = false;
        for (Entry e : List.copyOf(entries.values())) {
            if (e.paid() != null || !e.accountId().equals(accountId)) {
                continue;
            }
            ChargeStatus status;
            try {
                status = gateway.chargeStatus(e.chargeId()).status();
            } catch (PaymentException ex) {
                status = ChargeStatus.EXPIRED; // la pasarela ya no lo conoce: no cuenta como venta
            }
            if (status == ChargeStatus.PENDING) {
                continue;
            }
            if (status == ChargeStatus.PAID) {
                if (!e.lines().isEmpty()) {
                    catalog.sold(accountId, e.lines());
                    // El sello es por comprar algo del catálogo, no por pagar un monto suelto.
                    if (e.card() != null && loyalty != null) {
                        loyalty.stamp(accountId, e.card());
                    }
                }
                entries.put(e.chargeId(), e.with(true, null));
            } else {
                entries.put(e.chargeId(), e.with(false, null)); // quien pagaba aún puede ver que venció
            }
            changed = true;
        }
        if (changed) {
            save();
        }
    }

    private void prune() {
        Instant limit = clock.instant().minus(KEEP);
        Instant unpaidLimit = clock.instant().minus(Duration.ofDays(1));
        entries.values().removeIf(e -> e.createdAt().isBefore(limit)
                || (Boolean.FALSE.equals(e.paid()) && e.createdAt().isBefore(unpaidLimit)));
        while (entries.size() > MAX_ENTRIES) {
            entries.remove(entries.keySet().iterator().next());
        }
    }

    private static String blankToNull(String text) {
        return text == null || text.isEmpty() ? null : text;
    }

    private static String clean(String name) {
        String clean = Pools.clean(name, MAX_NAME);
        return clean.isEmpty() ? null : clean;
    }

    // ------------------------------------------------------------------ archivo

    private void load() {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            for (JsonNode n : json.readTree(file.toFile()).path("orders")) {
                Map<String, Integer> lines = new LinkedHashMap<>();
                n.path("lines").fields().forEachRemaining(l -> lines.put(l.getKey(), l.getValue().asInt()));
                Entry e = new Entry(n.path("chargeId").asText(), n.path("accountId").asText(), n.path("number").asInt(),
                        n.path("store").asBoolean(), n.path("name").asText(null), n.path("sellerId").asText(null),
                        n.path("card").asText(null), Map.copyOf(lines), n.path("amountCentavos").asLong(),
                        n.path("concept").asText(""), Instant.parse(n.path("createdAt").asText()),
                        n.hasNonNull("paid") ? n.path("paid").asBoolean() : null,
                        n.hasNonNull("deliveredAt") ? Instant.parse(n.path("deliveredAt").asText()) : null,
                        n.path("place").asText(null), n.path("note").asText(null),
                        n.hasNonNull("readyAt") ? Instant.parse(n.path("readyAt").asText()) : null);
                entries.put(e.chargeId(), e);
            }
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("No pude leer los pedidos en " + file + ": " + e.getMessage(), e);
        }
    }

    private void save() {
        if (file == null) {
            return;
        }
        ObjectNode root = json.createObjectNode();
        ArrayNode all = root.putArray("orders");
        for (Entry e : entries.values()) {
            ObjectNode n = all.addObject();
            n.put("chargeId", e.chargeId()).put("accountId", e.accountId()).put("number", e.number())
                    .put("store", e.store()).put("name", e.name()).put("sellerId", e.sellerId())
                    .put("card", e.card()).put("amountCentavos", e.amountCentavos()).put("concept", e.concept())
                    .put("createdAt", e.createdAt().toString());
            if (e.paid() != null) {
                n.put("paid", e.paid());
            }
            if (e.deliveredAt() != null) {
                n.put("deliveredAt", e.deliveredAt().toString());
            }
            if (e.readyAt() != null) {
                n.put("readyAt", e.readyAt().toString());
            }
            if (e.place() != null) {
                n.put("place", e.place());
            }
            if (e.note() != null) {
                n.put("note", e.note());
            }
            ObjectNode lines = n.putObject("lines");
            e.lines().forEach(lines::put);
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
            throw new IllegalStateException("No pude guardar los pedidos: " + e.getMessage(), e);
        }
    }
}
