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
 * Cooperachas: una meta («1,500 para el regalo de Ana») y un link donde cada quien pone lo que quiera.
 *
 * <p>Aquí se guarda la meta y qué cobros se generaron. Lo juntado es la suma de los cobros que la
 * pasarela dio por pagados; una aportación sin pagar no cuenta.
 */
public class Pools {

    public static final int MAX_TITLE = 40;
    public static final int MAX_NAME = 24;
    public static final int MAX_GIFTS = 200;
    private static final int MAX_POOLS = 100;
    private static final Duration LIFE = Duration.ofDays(14);
    /** Un link de anticipo se deja puesto más tiempo: es para citas y encargos. */
    private static final Duration DEPOSIT_LIFE = Duration.ofDays(60);
    public static final int MAX_NOTE = 40;

    /** @param paid se marca cuando la pasarela confirma el pago; así no se vuelve a preguntar */
    public record Gift(String chargeId, String name, long amountCentavos, boolean paid, String note) {
    }

    /**
     * @param fixedCentavos cero en una cooperacha (cada quien pone lo que quiera); en un anticipo, el monto
     *                      fijo que paga cada persona
     */
    public record Pool(String token, String accountId, String title, long goalCentavos, Instant createdAt,
                       List<Gift> gifts, long fixedCentavos) {
        public boolean deposit() {
            return fixedCentavos > 0;
        }
    }

    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Pool> pools = new LinkedHashMap<>();
    private static final RowSync.Table POOLS = RowSync.Table.of("pools", "token");
    private static final RowSync.Table GIFTS = RowSync.Table.of("pool_gifts", "pool_token", "charge_id");

    private final Snapshot snap;
    /** Las tablas donde vive este almacén; null sin base de datos (entonces va a archivo o a memoria). */
    private final RowSync rows;
    private final Clock clock;
    private final long maxCentavos;

    /** @param file dónde se guardan, o null para tenerlas solo en memoria */
    public Pools(Path file, Clock clock, long maxCentavos) {
        this(file, clock, maxCentavos, null);
    }

    /** @param db la base de datos: si hay, el estado vive ahí y {@code file} solo se importa una vez */
    public Pools(Path file, Clock clock, long maxCentavos, Db db) {
        this.snap = Snapshot.of("pools", "las cooperachas", file, db);
        this.rows = db == null ? null : new RowSync(db, "pools", POOLS, GIFTS);
        this.clock = clock;
        this.maxCentavos = maxCentavos;
        load();
    }

    public synchronized Pool create(String accountId, String title, long goalCentavos) {
        String clean = clean(title, MAX_TITLE);
        if (clean.isEmpty()) {
            throw new PaymentException(Code.INVALID_REQUEST, "Dime para qué es la cooperacha.");
        }
        if (goalCentavos <= 0 || goalCentavos > maxCentavos * 10) {
            throw new PaymentException(Code.INVALID_REQUEST, "La meta de la cooperacha no es válida.");
        }
        return open(accountId, clean, goalCentavos, 0);
    }

    /** Un anticipo o apartado: un link donde cada persona paga el mismo monto y deja su nombre. */
    public synchronized Pool createDeposit(String accountId, String title, long fixedCentavos) {
        String clean = clean(title, MAX_TITLE);
        if (clean.isEmpty()) {
            throw new PaymentException(Code.INVALID_REQUEST, "Dime para qué es el anticipo.");
        }
        if (fixedCentavos <= 0 || fixedCentavos > maxCentavos) {
            throw new PaymentException(Code.INVALID_REQUEST, "El monto del anticipo no es válido.");
        }
        return open(accountId, clean, 0, fixedCentavos);
    }

    private Pool open(String accountId, String title, long goalCentavos, long fixedCentavos) {
        pools.values().removeIf(this::expired);
        while (pools.size() >= MAX_POOLS) {
            pools.remove(pools.keySet().iterator().next());
        }
        byte[] b = new byte[12];
        random.nextBytes(b);
        Pool pool = new Pool(HexFormat.of().formatHex(b), accountId, title, goalCentavos, clock.instant(), List.of(),
                fixedCentavos);
        pools.put(pool.token(), pool);
        save();
        return pool;
    }

    /** La cooperacha de ese link, o null si no existe o ya cerró. */
    public synchronized Pool find(String token) {
        Pool pool = token == null ? null : pools.get(token);
        return pool == null || expired(pool) ? null : pool;
    }

    /** Las cooperachas abiertas de la cuenta, la más nueva primero. */
    public synchronized List<Pool> list(String accountId) {
        List<Pool> out = new ArrayList<>();
        pools.values().stream().filter(p -> p.accountId().equals(accountId) && !expired(p)).forEach(p -> out.add(0, p));
        return out;
    }

    public synchronized boolean close(String accountId, String token) {
        Pool pool = pools.get(token);
        if (pool == null || !pool.accountId().equals(accountId)) {
            return false;
        }
        pools.remove(token);
        save();
        return true;
    }

    /** Anota una aportación recién generada; devuelve su número dentro de la cooperacha. */
    public synchronized int attach(String token, String chargeId, String name, long amountCentavos) {
        return attach(token, chargeId, name, amountCentavos, null);
    }

    /** @param note en un anticipo, lo que la persona quiso avisar («sábado 4 pm»); puede ser null */
    public synchronized int attach(String token, String chargeId, String name, long amountCentavos, String note) {
        Pool pool = find(token);
        if (pool == null) {
            throw new PaymentException(Code.INVALID_REQUEST, "Esta cooperacha ya cerró.");
        }
        if (pool.gifts().size() >= MAX_GIFTS) {
            throw new PaymentException(Code.INVALID_REQUEST, "Esta cooperacha ya no admite más aportaciones.");
        }
        List<Gift> gifts = new ArrayList<>(pool.gifts());
        String who = clean(name, MAX_NAME);
        gifts.add(new Gift(chargeId, who.isEmpty() ? "Alguien" : who, amountCentavos, false, clean(note, MAX_NOTE)));
        put(pool, gifts);
        return gifts.size() - 1;
    }

    public synchronized void markPaid(String token, int index) {
        Pool pool = pools.get(token);
        if (pool == null || index < 0 || index >= pool.gifts().size() || pool.gifts().get(index).paid()) {
            return;
        }
        List<Gift> gifts = new ArrayList<>(pool.gifts());
        Gift g = gifts.get(index);
        gifts.set(index, new Gift(g.chargeId(), g.name(), g.amountCentavos(), true, g.note()));
        put(pool, gifts);
    }

    public static String clean(String text, int max) {
        String clean = text == null ? "" : text.replaceAll("[\\p{Cntrl}<>]", " ").replaceAll("\\s+", " ").strip()
                .replaceAll("[.,;:!?]+$", "");
        return clean.length() > max ? clean.substring(0, max).strip() : clean;
    }

    private void put(Pool pool, List<Gift> gifts) {
        pools.put(pool.token(), new Pool(pool.token(), pool.accountId(), pool.title(), pool.goalCentavos(),
                pool.createdAt(), List.copyOf(gifts), pool.fixedCentavos()));
        save();
    }

    private boolean expired(Pool pool) {
        return pool.createdAt().plus(pool.deposit() ? DEPOSIT_LIFE : LIFE).isBefore(clock.instant());
    }

    // ------------------------------------------------------------------ archivo

    private void load() {
        if (rows != null && !rows.empty()) {
            loadRows();
            return;
        }
        loadDocument();
        if (rows != null && !pools.isEmpty()) {
            save(); // pasa las cooperachas de antes (archivo o documento) a las tablas, una sola vez
        }
    }

    private void loadRows() {
        try {
            Map<String, List<Gift>> gifts = new LinkedHashMap<>();
            for (Map<String, Object> r : rows.read(GIFTS, "pool_token, ordinal")) {
                gifts.computeIfAbsent((String) r.get("pool_token"), k -> new ArrayList<>()).add(new Gift(
                        (String) r.get("charge_id"), (String) r.get("name"),
                        ((Number) r.get("amount_centavos")).longValue(), flag(r.get("paid")),
                        (String) r.get("note")));
            }
            for (Map<String, Object> r : rows.read(POOLS, "ordinal")) {
                String token = (String) r.get("token");
                pools.put(token, new Pool(token, (String) r.get("account_id"), (String) r.get("title"),
                        ((Number) r.get("goal_centavos")).longValue(),
                        Instant.ofEpochMilli(((Number) r.get("created_ms")).longValue()),
                        List.copyOf(gifts.getOrDefault(token, List.of())),
                        ((Number) r.get("fixed_centavos")).longValue()));
            }
            rows.prime(buildRows());
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer las cooperachas de la base de datos: " + e.getMessage(), e);
        }
    }

    private static boolean flag(Object v) {
        return Boolean.TRUE.equals(v) || (v instanceof Number n && n.intValue() != 0);
    }

    private Map<String, List<Map<String, Object>>> buildRows() {
        List<Map<String, Object>> poolRows = new ArrayList<>();
        List<Map<String, Object>> giftRows = new ArrayList<>();
        int ordinal = 0;
        for (Pool pool : pools.values()) {
            poolRows.add(RowSync.row("token", pool.token(), "ordinal", ordinal++, "account_id", pool.accountId(),
                    "title", pool.title(), "goal_centavos", pool.goalCentavos(),
                    "fixed_centavos", pool.fixedCentavos(), "created_ms", pool.createdAt().toEpochMilli()));
            int g = 0;
            for (Gift gift : pool.gifts()) {
                giftRows.add(RowSync.row("pool_token", pool.token(), "charge_id", gift.chargeId(), "ordinal", g++,
                        "name", gift.name(), "amount_centavos", gift.amountCentavos(), "paid", gift.paid(),
                        "note", gift.note() == null ? "" : gift.note()));
            }
        }
        return Map.of("pools", poolRows, "pool_gifts", giftRows);
    }

    private void loadDocument() {
        JsonNode loaded = snap.read();
        if (loaded == null) {
            return;
        }
        try {
            for (JsonNode n : loaded.path("pools")) {
                List<Gift> gifts = new ArrayList<>();
                for (JsonNode g : n.path("gifts")) {
                    gifts.add(new Gift(g.path("chargeId").asText(), g.path("name").asText(),
                            g.path("amountCentavos").asLong(), g.path("paid").asBoolean(), g.path("note").asText("")));
                }
                Pool pool = new Pool(n.path("token").asText(), n.path("accountId").asText(), n.path("title").asText(),
                        n.path("goalCentavos").asLong(), Instant.parse(n.path("createdAt").asText()),
                        List.copyOf(gifts), n.path("fixedCentavos").asLong(0));
                pools.put(pool.token(), pool);
            }
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer las cooperachas: " + e.getMessage(), e);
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
        ArrayNode all = root.putArray("pools");
        for (Pool pool : pools.values()) {
            ObjectNode n = all.addObject();
            n.put("token", pool.token()).put("accountId", pool.accountId()).put("title", pool.title())
                    .put("goalCentavos", pool.goalCentavos()).put("createdAt", pool.createdAt().toString())
                    .put("fixedCentavos", pool.fixedCentavos());
            ArrayNode gifts = n.putArray("gifts");
            for (Gift g : pool.gifts()) {
                gifts.addObject().put("chargeId", g.chargeId()).put("name", g.name())
                        .put("amountCentavos", g.amountCentavos()).put("paid", g.paid())
                        .put("note", g.note() == null ? "" : g.note());
            }
        }
        snap.write(root);
    }
}
