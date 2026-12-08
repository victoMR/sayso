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
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import mx.vozpagos.payments.PaymentException.Code;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.RowSync;
import mx.vozpagos.storage.Snapshot;
import mx.vozpagos.text.TextNormalizer;

/**
 * La libreta de fiado: quién le debe cuánto al negocio.
 *
 * <p>«Apúntale 50 a doña Mari» suma a su cuenta; «cóbrale a doña Mari» genera un cobro por todo lo que
 * debe. La cuenta solo baja cuando la pasarela dice que ese cobro se pagó (o cuando el negocio marca que
 * le pagaron en efectivo). Lo apuntado mientras el cobro está pendiente se queda en la libreta.
 */
public class Tabs {

    public static final int MAX_TABS = 100;
    public static final int MAX_NAME = 30;
    private static final Set<String> TITLES = Set.of("don", "dona", "senor", "senora", "sr", "sra", "el", "la", "mi");

    /**
     * @param pendingChargeId cobro generado por esta deuda que todavía no se paga, o null
     * @param pendingCentavos monto de ese cobro: lo que se descuenta cuando se pague
     * @param shareToken      clave del link con el que esa persona ve y paga su cuenta, o null si no se ha mandado
     */
    public record Tab(String id, String name, long balanceCentavos, String pendingChargeId, long pendingCentavos,
                      Instant updatedAt, String shareToken) {
    }

    /** Una cuenta vista desde su link. */
    public record Shared(String accountId, Tab tab) {
    }

    /**
     * Un cobro que nació de una cuenta compartida. Se guarda aparte porque la cuenta desaparece al saldarse
     * y quien pagó todavía necesita ver su pago y su comprobante.
     */
    public record Issued(String chargeId, String token, String accountId, String name) {
    }

    private static final int MAX_ISSUED = 400;
    private final List<Issued> issued = new ArrayList<>();

    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, List<Tab>> books = new LinkedHashMap<>();
    private static final RowSync.Table TABS = RowSync.Table.of("tabs", "account_id", "id");
    private static final RowSync.Table LINKS = RowSync.Table.of("tab_links", "charge_id");

    private final Snapshot snap;
    /** Las tablas donde vive este almacén; null sin base de datos (entonces va a archivo o a memoria). */
    private final RowSync rows;
    private final Clock clock;
    private final PaymentGateway gateway;
    private final long maxCentavos;

    /** @param file dónde se guarda, o null para tenerla solo en memoria */
    public Tabs(Path file, Clock clock, PaymentGateway gateway, long maxCentavos) {
        this(file, clock, gateway, maxCentavos, null);
    }

    /** @param db la base de datos: si hay, el estado vive ahí y {@code file} solo se importa una vez */
    public Tabs(Path file, Clock clock, PaymentGateway gateway, long maxCentavos, Db db) {
        this.snap = Snapshot.of("tabs", "la libreta de fiado", file, db);
        this.rows = db == null ? null : new RowSync(db, "tabs", TABS, LINKS);
        this.clock = clock;
        this.gateway = gateway;
        this.maxCentavos = maxCentavos;
        load();
    }

    /** Las cuentas abiertas, de la que más debe a la que menos. */
    public synchronized List<Tab> list(String accountId) {
        settle(accountId);
        List<Tab> out = new ArrayList<>(book(accountId));
        out.sort((a, b) -> Long.compare(b.balanceCentavos(), a.balanceCentavos()));
        return out;
    }

    /** Apunta un monto a la cuenta de esa persona; si no tenía cuenta, se la abre. */
    public synchronized Tab add(String accountId, String name, long amountCentavos) {
        settle(accountId);
        String clean = name == null ? "" : name.replaceAll("[\\p{Cntrl}<>]", " ").replaceAll("\\s+", " ").strip()
                .replaceAll("[.,;:!?]+$", "");
        if (clean.isEmpty() || clean.length() > MAX_NAME || key(clean).isEmpty()) {
            throw new PaymentException(Code.INVALID_REQUEST, "Dime a quién se lo apunto, por ejemplo: doña Mari.");
        }
        if (amountCentavos <= 0) {
            throw new PaymentException(Code.INVALID_REQUEST, "Dime cuánto apunto.");
        }
        List<Tab> book = book(accountId);
        Tab existing = book.stream().filter(t -> key(t.name()).equals(key(clean))).findFirst().orElse(null);
        long balance = (existing == null ? 0 : existing.balanceCentavos()) + amountCentavos;
        if (balance > maxCentavos) {
            throw new PaymentException(Code.INVALID_REQUEST, "Esa cuenta pasaría del monto máximo por cobro. "
                    + "Cóbrale primero lo que ya debe.");
        }
        if (existing == null && book.size() >= MAX_TABS) {
            throw new PaymentException(Code.INVALID_REQUEST, "La libreta ya tiene " + MAX_TABS + " cuentas abiertas.");
        }
        Tab updated = existing == null ? new Tab(randomHex(), clean, balance, null, 0, clock.instant(), null)
                : new Tab(existing.id(), existing.name(), balance, existing.pendingChargeId(),
                        existing.pendingCentavos(), clock.instant(), existing.shareToken());
        replace(book, existing, updated);
        save();
        return updated;
    }

    /**
     * La cuenta de la persona nombrada en una frase ya normalizada. Acepta el nombre sin «doña» o «don»;
     * si la frase le queda a más de una cuenta, no adivina: devuelve null.
     */
    public synchronized Tab find(String accountId, String normalizedName) {
        settle(accountId);
        String wanted = key(normalizedName);
        if (wanted.isEmpty()) {
            return null;
        }
        List<Tab> book = book(accountId);
        Tab exact = book.stream().filter(t -> key(t.name()).equals(wanted)).findFirst().orElse(null);
        if (exact != null) {
            return exact;
        }
        List<Tab> partial = book.stream().filter(t -> {
            String k = " " + key(t.name()) + " ";
            return k.contains(" " + wanted + " ") || (" " + wanted + " ").contains(k);
        }).toList();
        return partial.size() == 1 ? partial.get(0) : null;
    }

    public synchronized Tab get(String accountId, String id) {
        settle(accountId);
        return book(accountId).stream().filter(t -> t.id().equals(id)).findFirst()
                .orElseThrow(() -> new PaymentException(Code.INVALID_REQUEST, "Esa cuenta ya no está en la libreta."));
    }

    /** Anota que se generó un cobro por lo que debe: al pagarse, ese monto se descuenta solo. */
    public synchronized void attach(String accountId, String id, Charge charge) {
        List<Tab> book = book(accountId);
        Tab tab = book.stream().filter(t -> t.id().equals(id)).findFirst().orElse(null);
        if (tab == null) {
            return;
        }
        replace(book, tab, new Tab(tab.id(), tab.name(), tab.balanceCentavos(), charge.id(),
                Math.min(charge.amountCentavos(), tab.balanceCentavos()), clock.instant(), tab.shareToken()));
        if (tab.shareToken() != null) {
            remember(new Issued(charge.id(), tab.shareToken(), accountId, tab.name()));
        }
        save();
    }

    // ------------------------------------------------------------------ la cuenta por link

    /** Da a esa cuenta su link (la primera vez lo crea). Quien lo abra ve lo que debe y puede pagarlo. */
    public synchronized Tab share(String accountId, String id) {
        settle(accountId);
        List<Tab> book = book(accountId);
        Tab tab = book.stream().filter(t -> t.id().equals(id)).findFirst()
                .orElseThrow(() -> new PaymentException(Code.INVALID_REQUEST, "Esa cuenta ya no está en la libreta."));
        if (tab.shareToken() != null) {
            return tab;
        }
        byte[] b = new byte[12];
        random.nextBytes(b);
        Tab shared = new Tab(tab.id(), tab.name(), tab.balanceCentavos(), tab.pendingChargeId(),
                tab.pendingCentavos(), tab.updatedAt(), HexFormat.of().formatHex(b));
        replace(book, tab, shared);
        if (shared.pendingChargeId() != null) {
            remember(new Issued(shared.pendingChargeId(), shared.shareToken(), accountId, shared.name()));
        }
        save();
        return shared;
    }

    /** La cuenta dueña de ese link, ya al día; null si no existe o ya quedó saldada. */
    public synchronized Shared shared(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        for (String accountId : List.copyOf(books.keySet())) {
            if (book(accountId).stream().anyMatch(t -> token.equals(t.shareToken()))) {
                settle(accountId);
                return book(accountId).stream().filter(t -> token.equals(t.shareToken())).findFirst()
                        .map(t -> new Shared(accountId, t)).orElse(null);
            }
        }
        return null;
    }

    /** El cobro, si nació de ese link; null si no. */
    public synchronized Issued issued(String token, String chargeId) {
        return issued.stream().filter(i -> i.token().equals(token) && i.chargeId().equals(chargeId)).findFirst()
                .orElse(null);
    }

    /** true si ese link existió alguna vez: sirve para decir «ya quedó saldada» en vez de «no existe». */
    public synchronized Issued lastIssued(String token) {
        Issued last = null;
        for (Issued i : issued) {
            if (i.token().equals(token)) {
                last = i;
            }
        }
        return last;
    }

    private void remember(Issued i) {
        if (issued.stream().noneMatch(x -> x.chargeId().equals(i.chargeId()))) {
            issued.add(i);
            while (issued.size() > MAX_ISSUED) {
                issued.remove(0);
            }
        }
    }

    /**
     * Un abono que la persona dio por fuera (en efectivo): la cuenta baja ese monto.
     *
     * @return la cuenta como quedó, o null si con ese abono quedó saldada
     */
    public synchronized Tab pay(String accountId, String id, long amountCentavos) {
        settle(accountId);
        List<Tab> book = book(accountId);
        Tab tab = book.stream().filter(t -> t.id().equals(id)).findFirst()
                .orElseThrow(() -> new PaymentException(Code.INVALID_REQUEST, "Esa cuenta ya no está en la libreta."));
        if (amountCentavos <= 0 || amountCentavos > tab.balanceCentavos()) {
            throw new PaymentException(Code.INVALID_REQUEST, "El abono debe ser mayor a cero y no pasar de lo que debe.");
        }
        long balance = tab.balanceCentavos() - amountCentavos;
        Tab updated = balance == 0 ? null : new Tab(tab.id(), tab.name(), balance, tab.pendingChargeId(),
                Math.min(tab.pendingCentavos(), balance), clock.instant(), tab.shareToken());
        replace(book, tab, updated);
        save();
        return updated;
    }

    /** Cierra la cuenta: la persona pagó por fuera (en efectivo) o el negocio la perdona. */
    public synchronized boolean clear(String accountId, String id) {
        boolean removed = book(accountId).removeIf(t -> t.id().equals(id));
        if (removed) {
            save();
        }
        return removed;
    }

    /** Descuenta los cobros que ya se pagaron y suelta los que vencieron sin pagarse. */
    private void settle(String accountId) {
        List<Tab> book = book(accountId);
        boolean changed = false;
        for (Tab tab : List.copyOf(book)) {
            if (tab.pendingChargeId() == null) {
                continue;
            }
            ChargeStatus status;
            try {
                status = gateway.chargeStatus(tab.pendingChargeId()).status();
            } catch (PaymentException e) {
                status = ChargeStatus.EXPIRED; // la pasarela ya no lo conoce: no cuenta como pagado
            }
            if (status == ChargeStatus.PENDING) {
                continue;
            }
            long balance = status == ChargeStatus.PAID ? tab.balanceCentavos() - tab.pendingCentavos()
                    : tab.balanceCentavos();
            replace(book, tab, balance <= 0 ? null
                    : new Tab(tab.id(), tab.name(), balance, null, 0, clock.instant(), tab.shareToken()));
            changed = true;
        }
        if (changed) {
            save();
        }
    }

    private static void replace(List<Tab> book, Tab old, Tab updated) {
        int i = old == null ? -1 : book.indexOf(old);
        if (i < 0) {
            if (updated != null) {
                book.add(updated);
            }
        } else if (updated == null) {
            book.remove(i);
        } else {
            book.set(i, updated);
        }
    }

    /** El nombre sin acentos, mayúsculas ni tratamientos: «Doña Mari» y «mari» son la misma persona. */
    private static String key(String name) {
        StringBuilder out = new StringBuilder();
        for (String word : TextNormalizer.normalize(name).split("\\s+")) {
            if (!word.isEmpty() && !TITLES.contains(word)) {
                out.append(out.length() == 0 ? "" : " ").append(word);
            }
        }
        return out.toString();
    }

    private List<Tab> book(String accountId) {
        return books.computeIfAbsent(accountId, k -> new ArrayList<>());
    }

    private String randomHex() {
        byte[] b = new byte[5];
        random.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    // ------------------------------------------------------------------ archivo

    private void load() {
        if (rows != null && !rows.empty()) {
            loadRows();
            return;
        }
        loadDocument();
        if (rows != null && !books.isEmpty() || !issued.isEmpty()) {
            save(); // pasa la libreta de antes (archivo o documento) a las tablas, una sola vez
        }
    }

    private void loadRows() {
        try {
            for (Map<String, Object> r : rows.read(TABS, "account_id, ordinal")) {
                book((String) r.get("account_id")).add(new Tab((String) r.get("id"), (String) r.get("name"),
                        ((Number) r.get("balance_centavos")).longValue(), (String) r.get("pending_charge_id"),
                        ((Number) r.get("pending_centavos")).longValue(),
                        Instant.ofEpochMilli(((Number) r.get("updated_ms")).longValue()),
                        (String) r.get("share_token")));
            }
            for (Map<String, Object> r : rows.read(LINKS, "ordinal")) {
                issued.add(new Issued((String) r.get("charge_id"), (String) r.get("token"),
                        (String) r.get("account_id"), (String) r.get("name")));
            }
            rows.prime(buildRows());
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer la libreta de fiado de la base de datos: " + e.getMessage(), e);
        }
    }

    private Map<String, List<Map<String, Object>>> buildRows() {
        List<Map<String, Object>> tabRows = new ArrayList<>();
        List<Map<String, Object>> linkRows = new ArrayList<>();
        for (Map.Entry<String, List<Tab>> e : books.entrySet()) {
            int ordinal = 0;
            for (Tab t : e.getValue()) {
                tabRows.add(RowSync.row("account_id", e.getKey(), "id", t.id(), "ordinal", ordinal++, "name", t.name(),
                        "balance_centavos", t.balanceCentavos(), "pending_charge_id", t.pendingChargeId(),
                        "pending_centavos", t.pendingCentavos(), "updated_ms", t.updatedAt().toEpochMilli(),
                        "share_token", t.shareToken()));
            }
        }
        int ordinal = 0;
        for (Issued i : issued) {
            linkRows.add(RowSync.row("charge_id", i.chargeId(), "ordinal", ordinal++, "token", i.token(),
                    "account_id", i.accountId(), "name", i.name()));
        }
        return Map.of("tabs", tabRows, "tab_links", linkRows);
    }

    private void loadDocument() {
        JsonNode loaded = snap.read();
        if (loaded == null) {
            return;
        }
        try {
            JsonNode root = loaded;
            for (JsonNode n : root.path("issued")) {
                issued.add(new Issued(n.path("chargeId").asText(), n.path("token").asText(),
                        n.path("accountId").asText(), n.path("name").asText()));
            }
            root.path("books").fields().forEachRemaining(e -> {
                for (JsonNode n : e.getValue()) {
                    book(e.getKey()).add(new Tab(n.path("id").asText(), n.path("name").asText(),
                            n.path("balanceCentavos").asLong(), n.path("pendingChargeId").asText(null),
                            n.path("pendingCentavos").asLong(), Instant.parse(n.path("updatedAt").asText()),
                            n.path("shareToken").asText(null)));
                }
            });
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer la libreta de fiado: " + e.getMessage(), e);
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
        ObjectNode all = root.putObject("books");
        books.forEach((account, book) -> {
            ArrayNode list = all.putArray(account);
            for (Tab t : book) {
                list.addObject().put("id", t.id()).put("name", t.name()).put("balanceCentavos", t.balanceCentavos())
                        .put("pendingChargeId", t.pendingChargeId()).put("pendingCentavos", t.pendingCentavos())
                        .put("updatedAt", t.updatedAt().toString()).put("shareToken", t.shareToken());
            }
        });
        ArrayNode links = root.putArray("issued");
        for (Issued i : issued) {
            links.addObject().put("chargeId", i.chargeId()).put("token", i.token()).put("accountId", i.accountId())
                    .put("name", i.name());
        }
        snap.write(root);
    }
}
