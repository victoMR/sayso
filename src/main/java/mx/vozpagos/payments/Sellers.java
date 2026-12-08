package mx.vozpagos.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.vozpagos.payments.PaymentException.Code;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.RowSync;
import mx.vozpagos.storage.Snapshot;
import mx.vozpagos.text.TextNormalizer;

/**
 * Vendedores del negocio. Cada uno tiene su propio código: la dirección de la tienda con su clave. Lo que
 * se paga por ese código queda a su nombre; el dinero llega siempre a la cuenta del negocio.
 */
public class Sellers {

    public static final int MAX_SELLERS = 20;
    public static final int MAX_NAME = 24;

    /**
     * @param id  va en el código de la tienda ({@code &v=}): lo ve cualquier cliente
     * @param key clave de su pantalla de ventas: solo la tiene el vendedor
     */
    public record Seller(String id, String name, String key) {
    }

    public record Found(String accountId, Seller seller) {
    }

    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, List<Seller>> teams = new LinkedHashMap<>();
    private static final RowSync.Table SELLERS = RowSync.Table.of("sellers", "account_id", "id");

    private final Snapshot snap;
    /** Las tablas donde vive este almacén; null sin base de datos (entonces va a archivo o a memoria). */
    private final RowSync rows;

    /** @param file dónde se guarda, o null para tenerlo solo en memoria */
    public Sellers(Path file) {
        this(file, null);
    }

    /** @param db la base de datos: si hay, el estado vive ahí y {@code file} solo se importa una vez */
    public Sellers(Path file, Db db) {
        this.snap = Snapshot.of("sellers", "los vendedores", file, db);
        this.rows = db == null ? null : new RowSync(db, "sellers", SELLERS);
        load();
    }

    public synchronized List<Seller> list(String accountId) {
        return List.copyOf(team(accountId));
    }

    /** Da de alta a un vendedor. Si ya hay uno con ese nombre, devuelve ese. */
    public synchronized Seller add(String accountId, String name) {
        String clean = Pools.clean(name, MAX_NAME);
        String key = TextNormalizer.normalize(clean);
        if (key.isBlank()) {
            throw new PaymentException(Code.INVALID_REQUEST, "Dime el nombre del vendedor.");
        }
        List<Seller> team = team(accountId);
        for (Seller s : team) {
            if (TextNormalizer.normalize(s.name()).equals(key)) {
                return s;
            }
        }
        if (team.size() >= MAX_SELLERS) {
            throw new PaymentException(Code.INVALID_REQUEST, "Ya tienes " + MAX_SELLERS + " vendedores.");
        }
        byte[] b = new byte[5];
        random.nextBytes(b);
        Seller seller = new Seller(HexFormat.of().formatHex(b), clean, newKey());
        team.add(seller);
        save();
        return seller;
    }

    public synchronized boolean remove(String accountId, String id) {
        boolean removed = team(accountId).removeIf(s -> s.id().equals(id));
        if (removed) {
            save();
        }
        return removed;
    }

    public synchronized Seller get(String accountId, String id) {
        return id == null ? null : team(accountId).stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
    }

    /** El vendedor nombrado en una frase ya normalizada; null si no hay uno solo que coincida. */
    public synchronized Seller find(String accountId, String normalizedName) {
        String wanted = normalizedName == null ? "" : normalizedName.strip();
        if (wanted.isEmpty()) {
            return null;
        }
        List<Seller> team = team(accountId);
        for (Seller s : team) {
            if (TextNormalizer.normalize(s.name()).equals(wanted)) {
                return s;
            }
        }
        List<Seller> partial = team.stream().filter(s -> {
            String k = " " + TextNormalizer.normalize(s.name()) + " ";
            return k.contains(" " + wanted + " ") || (" " + wanted + " ").contains(k);
        }).toList();
        return partial.size() == 1 ? partial.get(0) : null;
    }

    /** El vendedor dueño de esa clave de pantalla, con su negocio; null si no existe. */
    public synchronized Found byKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        for (Map.Entry<String, List<Seller>> e : teams.entrySet()) {
            for (Seller s : e.getValue()) {
                if (key.equals(s.key())) {
                    return new Found(e.getKey(), s);
                }
            }
        }
        return null;
    }

    private String newKey() {
        byte[] b = new byte[12];
        random.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    private List<Seller> team(String accountId) {
        return teams.computeIfAbsent(accountId, k -> new ArrayList<>());
    }

    // ------------------------------------------------------------------ archivo

    private void load() {
        if (rows != null && !rows.empty()) {
            loadRows();
            return;
        }
        loadDocument();
        if (rows != null && !teams.isEmpty()) {
            save(); // pasa los vendedores de antes (archivo o documento) a las tablas, una sola vez
        }
    }

    private void loadRows() {
        try {
            for (Map<String, Object> r : rows.read(SELLERS, "account_id, ordinal")) {
                team((String) r.get("account_id")).add(new Seller((String) r.get("id"), (String) r.get("name"),
                        (String) r.get("screen_key")));
            }
            rows.prime(buildRows());
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer los vendedores de la base de datos: " + e.getMessage(), e);
        }
    }

    private Map<String, List<Map<String, Object>>> buildRows() {
        List<Map<String, Object>> sellerRows = new ArrayList<>();
        for (Map.Entry<String, List<Seller>> e : teams.entrySet()) {
            int ordinal = 0;
            for (Seller s : e.getValue()) {
                sellerRows.add(RowSync.row("account_id", e.getKey(), "id", s.id(), "ordinal", ordinal++,
                        "name", s.name(), "name_key", TextNormalizer.normalize(s.name()), "screen_key", s.key()));
            }
        }
        return Map.of("sellers", sellerRows);
    }

    private void loadDocument() {
        JsonNode loaded = snap.read();
        if (loaded == null) {
            return;
        }
        try {
            loaded.path("teams").fields().forEachRemaining(e -> {
                for (JsonNode s : e.getValue()) {
                    // Los vendedores guardados antes de que existiera su pantalla reciben su clave ahora.
                    team(e.getKey()).add(new Seller(s.path("id").asText(), s.path("name").asText(),
                            s.hasNonNull("key") ? s.path("key").asText() : newKey()));
                }
            });
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer los vendedores: " + e.getMessage(), e);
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
        ObjectNode all = root.putObject("teams");
        teams.forEach((account, team) -> {
            ArrayNode list = all.putArray(account);
            team.forEach(s -> list.addObject().put("id", s.id()).put("name", s.name()).put("key", s.key()));
        });
        snap.write(root);
    }
}
