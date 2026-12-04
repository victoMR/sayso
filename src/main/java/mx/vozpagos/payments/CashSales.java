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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.vozpagos.payments.PaymentException.Code;
import mx.vozpagos.storage.DurableFiles;
import mx.vozpagos.text.Money;

/**
 * Ventas que se cobraron en efectivo. La app no las cobra ni las comprueba: el negocio las anota para que
 * su corte del día y su hoja de ventas tengan todo, no solo lo que entró por CoDi.
 *
 * <p>Viven aparte de los cobros: nunca se mezclan con lo que la pasarela dio por pagado.
 */
public class CashSales {

    public static final long MAX_CENTAVOS = 10_000_000L; // $100,000: un tope contra dedazos
    public static final int MAX_CONCEPT = 40;
    private static final int MAX_ENTRIES = 5000;
    private static final Duration KEEP = Duration.ofDays(35);

    /** @param lines productos del catálogo que llevaba (id y cantidad), o vacío si fue un monto suelto */
    public record Sale(String id, String accountId, long amountCentavos, String concept, Map<String, Integer> lines,
                       Instant at) {
    }

    public record Total(int count, long centavos) {
    }

    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final List<Sale> sales = new ArrayList<>();
    private final Path file;
    private final Clock clock;

    /** @param file dónde se guarda, o null para tenerlo solo en memoria */
    public CashSales(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
        load();
    }

    public synchronized Sale add(String accountId, long amountCentavos, String concept, Map<String, Integer> lines) {
        if (amountCentavos <= 0 || amountCentavos > MAX_CENTAVOS) {
            throw new PaymentException(Code.INVALID_REQUEST, "El monto en efectivo debe estar entre $0.01 y "
                    + Money.display(MAX_CENTAVOS) + ".");
        }
        byte[] b = new byte[6];
        random.nextBytes(b);
        Sale sale = new Sale(HexFormat.of().formatHex(b), accountId, amountCentavos,
                Pools.clean(concept, MAX_CONCEPT), lines == null ? Map.of() : Map.copyOf(lines), clock.instant());
        sales.add(sale);
        Instant limit = clock.instant().minus(KEEP);
        sales.removeIf(s -> s.at().isBefore(limit));
        while (sales.size() > MAX_ENTRIES) {
            sales.remove(0);
        }
        save();
        return sale;
    }

    /** Borra una venta anotada por error. Devuelve la que se quitó, o null si no era de esa cuenta. */
    public synchronized Sale remove(String accountId, String id) {
        for (int i = 0; i < sales.size(); i++) {
            Sale s = sales.get(i);
            if (s.id().equals(id) && s.accountId().equals(accountId)) {
                sales.remove(i);
                save();
                return s;
            }
        }
        return null;
    }

    /** La última venta en efectivo anotada hoy, o null. */
    public synchronized Sale last(String accountId, LocalDate day) {
        List<Sale> today = of(accountId, day, day);
        return today.isEmpty() ? null : today.get(today.size() - 1);
    }

    /** Ventas en efectivo entre dos días (hora de México), ambos incluidos, de la más vieja a la más nueva. */
    public synchronized List<Sale> of(String accountId, LocalDate from, LocalDate to) {
        return sales.stream().filter(s -> s.accountId().equals(accountId)).filter(s -> {
            LocalDate day = s.at().atZone(DaySales.MEXICO).toLocalDate();
            return !day.isBefore(from) && !day.isAfter(to);
        }).toList();
    }

    public synchronized Total total(String accountId, LocalDate day) {
        List<Sale> today = of(accountId, day, day);
        return new Total(today.size(), today.stream().mapToLong(Sale::amountCentavos).sum());
    }

    // ------------------------------------------------------------------ archivo

    private void load() {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            for (JsonNode n : json.readTree(file.toFile()).path("sales")) {
                Map<String, Integer> lines = new LinkedHashMap<>();
                n.path("lines").fields().forEachRemaining(l -> lines.put(l.getKey(), l.getValue().asInt()));
                sales.add(new Sale(n.path("id").asText(), n.path("accountId").asText(), n.path("amountCentavos").asLong(),
                        n.path("concept").asText(""), Map.copyOf(lines), Instant.parse(n.path("at").asText())));
            }
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("No pude leer las ventas en efectivo en " + file + ": " + e.getMessage(), e);
        }
    }

    private void save() {
        if (file == null) {
            return;
        }
        ObjectNode root = json.createObjectNode();
        ArrayNode all = root.putArray("sales");
        for (Sale s : sales) {
            ObjectNode n = all.addObject().put("id", s.id()).put("accountId", s.accountId())
                    .put("amountCentavos", s.amountCentavos()).put("concept", s.concept()).put("at", s.at().toString());
            ObjectNode lines = n.putObject("lines");
            s.lines().forEach(lines::put);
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
            throw new IllegalStateException("No pude guardar las ventas en efectivo: " + e.getMessage(), e);
        }
    }
}
