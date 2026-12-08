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
 * Tarjeta de sellos del negocio: cada compra pagada en su tienda da un sello y, al juntar los que pide el
 * programa, hay premio. La tarjeta es una clave que guarda el teléfono del cliente; no pide nombre, correo
 * ni cuenta.
 *
 * <p>Un sello solo se da cuando la pasarela confirma el pago ({@link Orders#settle}); la página del cliente
 * no puede sumarse sellos.
 */
public class Loyalty {

    public static final int MIN_GOAL = 2;
    public static final int MAX_GOAL = 20;
    public static final int MAX_REWARD = 40;
    private static final int MAX_CARDS = 5000;
    private static final Duration IDLE = Duration.ofDays(180);

    /** @param goal sellos que hay que juntar; @param reward el premio, en palabras del negocio */
    public record Program(int goal, String reward) {
    }

    /** @param redeemed premios ya canjeados con esta tarjeta */
    public record Card(String token, String accountId, int stamps, int redeemed, Instant lastRedeemedAt,
                       Instant updatedAt) {
    }

    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Program> programs = new LinkedHashMap<>();
    private final Map<String, Card> cards = new LinkedHashMap<>();
    private static final RowSync.Table PROGRAMS = RowSync.Table.of("loyalty_programs", "account_id");
    private static final RowSync.Table CARDS = RowSync.Table.of("loyalty_cards", "token");

    private final Snapshot snap;
    /** Las tablas donde vive este almacén; null sin base de datos (entonces va a archivo o a memoria). */
    private final RowSync rows;
    private final Clock clock;

    /** @param file dónde se guarda, o null para tenerlo solo en memoria */
    public Loyalty(Path file, Clock clock) {
        this(file, clock, null);
    }

    /** @param db la base de datos: si hay, el estado vive ahí y {@code file} solo se importa una vez */
    public Loyalty(Path file, Clock clock, Db db) {
        this.snap = Snapshot.of("loyalty", "la tarjeta de sellos", file, db);
        this.rows = db == null ? null : new RowSync(db, "loyalty", PROGRAMS, CARDS);
        this.clock = clock;
        load();
    }

    /** El programa del negocio, o null si no tiene tarjeta de sellos. */
    public synchronized Program program(String accountId) {
        return programs.get(accountId);
    }

    public synchronized Program setProgram(String accountId, int goal, String reward) {
        String clean = Pools.clean(reward, MAX_REWARD);
        if (goal < MIN_GOAL || goal > MAX_GOAL) {
            throw new PaymentException(Code.INVALID_REQUEST,
                    "Los sellos para el premio van de " + MIN_GOAL + " a " + MAX_GOAL + ".");
        }
        if (clean.isEmpty()) {
            throw new PaymentException(Code.INVALID_REQUEST, "Dime cuál es el premio, por ejemplo: un café gratis.");
        }
        Program program = new Program(goal, clean);
        programs.put(accountId, program);
        save();
        return program;
    }

    /** Apaga el programa. Las tarjetas se conservan por si se vuelve a encender. */
    public synchronized void disable(String accountId) {
        if (programs.remove(accountId) != null) {
            save();
        }
    }

    public synchronized Card create(String accountId) {
        if (programs.get(accountId) == null) {
            throw new PaymentException(Code.INVALID_REQUEST, "Este negocio no tiene tarjeta de sellos.");
        }
        Instant limit = clock.instant().minus(IDLE);
        cards.values().removeIf(c -> c.updatedAt().isBefore(limit));
        while (cards.size() >= MAX_CARDS) {
            cards.remove(cards.keySet().iterator().next());
        }
        byte[] b = new byte[12];
        random.nextBytes(b);
        Card card = new Card(HexFormat.of().formatHex(b), accountId, 0, 0, null, clock.instant());
        cards.put(card.token(), card);
        save();
        return card;
    }

    /** La tarjeta, si es de ese negocio; si no, null. */
    public synchronized Card find(String accountId, String token) {
        Card card = token == null ? null : cards.get(token);
        return card == null || !card.accountId().equals(accountId) ? null : card;
    }

    /** Un sello por una compra pagada. */
    public synchronized void stamp(String accountId, String token) {
        Card card = find(accountId, token);
        if (card == null || programs.get(accountId) == null) {
            return;
        }
        cards.put(token, new Card(token, accountId, card.stamps() + 1, card.redeemed(), card.lastRedeemedAt(),
                clock.instant()));
        save();
    }

    /** Canjea el premio: gasta los sellos de la meta. Falla si todavía no los junta. */
    public synchronized Card redeem(String accountId, String token) {
        Card card = find(accountId, token);
        Program program = programs.get(accountId);
        if (card == null || program == null) {
            throw new PaymentException(Code.INVALID_REQUEST, "No encontré esa tarjeta de sellos.");
        }
        if (card.stamps() < program.goal()) {
            throw new PaymentException(Code.INVALID_REQUEST, "Todavía te faltan "
                    + (program.goal() - card.stamps()) + " sellos para el premio.");
        }
        Card updated = new Card(token, accountId, card.stamps() - program.goal(), card.redeemed() + 1,
                clock.instant(), clock.instant());
        cards.put(token, updated);
        save();
        return updated;
    }

    /** Tarjetas del negocio que ya tienen al menos un sello o un canje. */
    public synchronized List<Card> active(String accountId) {
        return cards.values().stream()
                .filter(c -> c.accountId().equals(accountId) && (c.stamps() > 0 || c.redeemed() > 0)).toList();
    }

    // ------------------------------------------------------------------ archivo

    private void load() {
        if (rows != null && !rows.empty()) {
            loadRows();
            return;
        }
        loadDocument();
        if (rows != null && !programs.isEmpty() || !cards.isEmpty()) {
            save(); // pasa las tarjetas de antes (archivo o documento) a las tablas, una sola vez
        }
    }

    private void loadRows() {
        try {
            for (Map<String, Object> r : rows.read(PROGRAMS, "account_id")) {
                programs.put((String) r.get("account_id"),
                        new Program(((Number) r.get("goal")).intValue(), (String) r.get("reward")));
            }
            for (Map<String, Object> r : rows.read(CARDS, "ordinal")) {
                Card card = new Card((String) r.get("token"), (String) r.get("account_id"),
                        ((Number) r.get("stamps")).intValue(), ((Number) r.get("redeemed")).intValue(),
                        r.get("last_redeemed_ms") == null ? null
                                : Instant.ofEpochMilli(((Number) r.get("last_redeemed_ms")).longValue()),
                        Instant.ofEpochMilli(((Number) r.get("updated_ms")).longValue()));
                cards.put(card.token(), card);
            }
            rows.prime(buildRows());
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer las tarjetas de sellos de la base de datos: "
                    + e.getMessage(), e);
        }
    }

    private Map<String, List<Map<String, Object>>> buildRows() {
        List<Map<String, Object>> programRows = new ArrayList<>();
        List<Map<String, Object>> cardRows = new ArrayList<>();
        programs.forEach((account, p) -> programRows.add(
                RowSync.row("account_id", account, "goal", p.goal(), "reward", p.reward())));
        int ordinal = 0;
        for (Card c : cards.values()) {
            cardRows.add(RowSync.row("token", c.token(), "ordinal", ordinal++, "account_id", c.accountId(),
                    "stamps", c.stamps(), "redeemed", c.redeemed(),
                    "last_redeemed_ms", c.lastRedeemedAt() == null ? null : c.lastRedeemedAt().toEpochMilli(),
                    "updated_ms", c.updatedAt().toEpochMilli()));
        }
        return Map.of("loyalty_programs", programRows, "loyalty_cards", cardRows);
    }

    private void loadDocument() {
        JsonNode loaded = snap.read();
        if (loaded == null) {
            return;
        }
        try {
            JsonNode root = loaded;
            root.path("programs").fields().forEachRemaining(e -> programs.put(e.getKey(),
                    new Program(e.getValue().path("goal").asInt(), e.getValue().path("reward").asText())));
            for (JsonNode c : root.path("cards")) {
                Card card = new Card(c.path("token").asText(), c.path("accountId").asText(), c.path("stamps").asInt(),
                        c.path("redeemed").asInt(),
                        c.hasNonNull("lastRedeemedAt") ? Instant.parse(c.path("lastRedeemedAt").asText()) : null,
                        Instant.parse(c.path("updatedAt").asText()));
                cards.put(card.token(), card);
            }
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer las tarjetas de sellos: " + e.getMessage(), e);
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
        ObjectNode all = root.putObject("programs");
        programs.forEach((account, p) -> all.putObject(account).put("goal", p.goal()).put("reward", p.reward()));
        ArrayNode list = root.putArray("cards");
        for (Card c : cards.values()) {
            ObjectNode n = list.addObject().put("token", c.token()).put("accountId", c.accountId())
                    .put("stamps", c.stamps()).put("redeemed", c.redeemed()).put("updatedAt", c.updatedAt().toString());
            if (c.lastRedeemedAt() != null) {
                n.put("lastRedeemedAt", c.lastRedeemedAt().toString());
            }
        }
        snap.write(root);
    }
}
