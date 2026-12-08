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
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import mx.vozpagos.payments.PaymentException.Code;
import java.util.Map.Entry;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.RowSync;
import mx.vozpagos.storage.Snapshot;
import mx.vozpagos.text.TextNormalizer;

/**
 * Catálogo de productos de un negocio y la «tienda» pública que sale de él.
 *
 * <p>Un pedido nunca trae precios: trae productos y cantidades, y el total se calcula aquí con los
 * precios guardados. Así, ni la página pública ni una frase dictada pueden cambiar cuánto se cobra.
 */
public class Catalog {

    public static final int MAX_PRODUCTS = 40;
    public static final int MAX_NAME = 30;
    public static final int MAX_QUANTITY = 99;
    private static final int MAX_CONCEPT = 40;

    /** @param stock piezas que quedan, o null si no se lleva la cuenta de este producto */
    public record Product(String id, String name, long priceCentavos, Integer stock) {
    }

    public record Line(Product product, int quantity) {
        public long totalCentavos() {
            return product.priceCentavos() * quantity;
        }
    }

    /** @param concept resumen corto del pedido, apto como concepto de un cobro CoDi */
    public record Order(List<Line> lines, long totalCentavos, String concept) {
    }

    private static final class Shop {
        String token;
        boolean closed;
        final List<Product> products = new ArrayList<>();
    }

    private static final Map<String, Integer> NUMBERS = Map.ofEntries(Map.entry("un", 1), Map.entry("una", 1),
            Map.entry("uno", 1), Map.entry("dos", 2), Map.entry("tres", 3), Map.entry("cuatro", 4),
            Map.entry("cinco", 5), Map.entry("seis", 6), Map.entry("siete", 7), Map.entry("ocho", 8),
            Map.entry("nueve", 9), Map.entry("diez", 10), Map.entry("once", 11), Map.entry("doce", 12));

    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Shop> shops = new LinkedHashMap<>();
    private static final RowSync.Table SHOPS = RowSync.Table.of("shops", "account_id");
    private static final RowSync.Table PRODUCTS = RowSync.Table.of("products", "account_id", "id");

    private final Snapshot snap;
    /** Las tablas donde vive el catálogo; null sin base de datos (entonces va a archivo o a memoria). */
    private final RowSync rows;
    private final long maxPriceCentavos;
    private boolean restored;

    /**
     * @param file             dónde se guarda, o null para tenerlo solo en memoria
     * @param maxPriceCentavos lo más que puede costar un producto o sumar un pedido
     */
    public Catalog(Path file, long maxPriceCentavos) {
        this(file, maxPriceCentavos, null);
    }

    /** @param db la base de datos: si hay, el estado vive ahí y {@code file} solo se importa una vez */
    public Catalog(Path file, long maxPriceCentavos, Db db) {
        this.snap = Snapshot.of("catalog", "el catálogo", file, db);
        this.rows = db == null ? null : new RowSync(db, "catalog", SHOPS, PRODUCTS);
        this.maxPriceCentavos = maxPriceCentavos;
        load();
    }

    /** true si al arrancar ya había un catálogo guardado. */
    public boolean restored() {
        return restored;
    }

    // ------------------------------------------------------------------ productos

    public synchronized List<Product> list(String accountId) {
        return List.copyOf(shop(accountId).products);
    }

    /** Agrega un producto. Si ya existe uno con ese nombre, le cambia el precio. */
    public synchronized Product add(String accountId, String name, long priceCentavos) {
        String clean = name == null ? "" : name.replaceAll("[\\p{Cntrl}<>]", " ").replaceAll("\\s+", " ").strip();
        if (clean.isEmpty() || clean.length() > MAX_NAME || TextNormalizer.normalize(clean).isBlank()) {
            throw new PaymentException(Code.INVALID_REQUEST,
                    "El nombre del producto debe tener entre 1 y " + MAX_NAME + " letras.");
        }
        if (priceCentavos <= 0 || priceCentavos > maxPriceCentavos) {
            throw new PaymentException(Code.INVALID_REQUEST, "El precio del producto no es válido.");
        }
        Shop shop = shop(accountId);
        String key = TextNormalizer.normalize(clean);
        for (int i = 0; i < shop.products.size(); i++) {
            Product p = shop.products.get(i);
            if (TextNormalizer.normalize(p.name()).equals(key)) {
                Product updated = new Product(p.id(), clean, priceCentavos, p.stock());
                shop.products.set(i, updated);
                save();
                return updated;
            }
        }
        if (shop.products.size() >= MAX_PRODUCTS) {
            throw new PaymentException(Code.INVALID_REQUEST,
                    "El catálogo ya tiene " + MAX_PRODUCTS + " productos. Quita alguno primero.");
        }
        Product created = new Product(randomHex(4), clean, priceCentavos, null);
        shop.products.add(created);
        save();
        return created;
    }

    public synchronized boolean remove(String accountId, String productId) {
        boolean removed = shop(accountId).products.removeIf(p -> p.id().equals(productId));
        if (removed) {
            save();
        }
        return removed;
    }

    /** Fija cuántas piezas quedan; con null se deja de llevar la cuenta. false si el producto no existe. */
    public synchronized boolean setStock(String accountId, String productId, Integer stock) {
        Shop shop = shop(accountId);
        for (int i = 0; i < shop.products.size(); i++) {
            Product p = shop.products.get(i);
            if (p.id().equals(productId)) {
                shop.products.set(i, new Product(p.id(), p.name(), p.priceCentavos(),
                        stock == null ? null : Math.max(0, stock)));
                save();
                return true;
            }
        }
        return false;
    }

    /** Regresa a existencias lo de una venta que se deshizo. Solo toca los productos que llevan cuenta. */
    public synchronized void restock(String accountId, Map<String, Integer> quantities) {
        Shop shop = shop(accountId);
        boolean changed = false;
        for (int i = 0; i < shop.products.size(); i++) {
            Product p = shop.products.get(i);
            Integer q = quantities.get(p.id());
            if (p.stock() != null && q != null && q > 0) {
                shop.products.set(i, new Product(p.id(), p.name(), p.priceCentavos(), p.stock() + q));
                changed = true;
            }
        }
        if (changed) {
            save();
        }
    }

    /** Descuenta lo vendido en una venta ya pagada. Solo toca los productos que llevan cuenta. */
    public synchronized void sold(String accountId, Map<String, Integer> quantities) {
        Shop shop = shop(accountId);
        boolean changed = false;
        for (int i = 0; i < shop.products.size(); i++) {
            Product p = shop.products.get(i);
            Integer q = quantities.get(p.id());
            if (p.stock() != null && q != null && q > 0) {
                shop.products.set(i, new Product(p.id(), p.name(), p.priceCentavos(), Math.max(0, p.stock() - q)));
                changed = true;
            }
        }
        if (changed) {
            save();
        }
    }

    /** Producto cuyo nombre aparece en la frase («quita el producto café»), o null. */
    public synchronized Product findByName(String accountId, String normalizedText) {
        return byLongestName(accountId).stream()
                .filter(p -> namePattern(p).matcher(normalizedText).find()).findFirst().orElse(null);
    }

    // ------------------------------------------------------------------ pedidos

    /** Arma un pedido con los precios del catálogo. Las cantidades van por id de producto. */
    public synchronized Order order(String accountId, Map<String, Integer> quantities) {
        return order(accountId, quantities, true);
    }

    /** @param checkStock false para solo leer qué se pidió, sin revisar si alcanza */
    private Order order(String accountId, Map<String, Integer> quantities, boolean checkStock) {
        if (quantities == null || quantities.isEmpty()) {
            throw new PaymentException(Code.INVALID_REQUEST, "El pedido está vacío.");
        }
        List<Line> lines = new ArrayList<>();
        for (Product p : shop(accountId).products) {
            Integer q = quantities.get(p.id());
            if (q == null || q == 0) {
                continue;
            }
            if (q < 0 || q > MAX_QUANTITY) {
                throw new PaymentException(Code.INVALID_REQUEST,
                        "La cantidad de cada producto va de 1 a " + MAX_QUANTITY + ".");
            }
            if (checkStock && p.stock() != null && q > p.stock()) {
                throw new PaymentException(Code.INVALID_REQUEST, p.stock() == 0 ? p.name() + " está agotado."
                        : "Solo " + (p.stock() == 1 ? "queda 1" : "quedan " + p.stock()) + " de " + p.name() + ".");
            }
            lines.add(new Line(p, q));
        }
        long known = quantities.entrySet().stream().filter(e -> e.getValue() != null && e.getValue() != 0).count();
        if (lines.isEmpty() || lines.size() != known) {
            throw new PaymentException(Code.INVALID_REQUEST,
                    "Ese pedido trae un producto que ya no está en el catálogo.");
        }
        return toOrder(lines);
    }

    /**
     * Lee productos del catálogo en una frase ya normalizada: «cobra dos cafes y un pan». Devuelve null si
     * la frase no menciona ninguno. La cantidad es el número justo antes del nombre; sin número, uno.
     */
    public synchronized Order fromSpeech(String accountId, String normalizedText) {
        return fromSpeech(accountId, normalizedText, true);
    }

    /** @param checkStock false para solo leer qué se pidió, sin revisar si alcanza */
    public synchronized Order fromSpeech(String accountId, String normalizedText, boolean checkStock) {
        String rest = " " + normalizedText + " ";
        Map<String, Integer> found = new LinkedHashMap<>();
        // Primero los nombres largos: «cafe americano» no debe contarse también como «cafe».
        for (Product p : byLongestName(accountId)) {
            Matcher m = Pattern.compile("(?:\\b([a-z]+|[0-9]{1,2})\\s+)?" + namePattern(p).pattern()).matcher(rest);
            StringBuilder masked = new StringBuilder();
            int count = 0;
            boolean any = false;
            while (m.find()) {
                any = true;
                String word = m.group(1);
                Integer n = word == null ? null : word.matches("[0-9]+") ? Integer.valueOf(word) : NUMBERS.get(word);
                count += n == null || n == 0 ? 1 : n;
                m.appendReplacement(masked, " ");
            }
            if (any) {
                m.appendTail(masked);
                rest = masked.toString();
                found.put(p.id(), Math.min(count, MAX_QUANTITY));
            }
        }
        return found.isEmpty() ? null : order(accountId, found, checkStock);
    }

    private Order toOrder(List<Line> lines) {
        long total = 0;
        List<String> parts = new ArrayList<>();
        for (Line l : lines) {
            total += l.totalCentavos();
            parts.add(l.quantity() == 1 ? l.product().name() : l.quantity() + " " + l.product().name());
        }
        if (total > maxPriceCentavos) {
            throw new PaymentException(Code.INVALID_REQUEST, "El pedido pasa del monto máximo por cobro.");
        }
        String concept = String.join(" + ", parts);
        if (concept.length() > MAX_CONCEPT) {
            int items = lines.stream().mapToInt(Line::quantity).sum();
            concept = items + " productos";
        }
        return new Order(List.copyOf(lines), total, concept);
    }

    private List<Product> byLongestName(String accountId) {
        List<Product> sorted = new ArrayList<>(shop(accountId).products);
        sorted.sort(Comparator.comparingInt((Product p) -> p.name().length()).reversed());
        return sorted;
    }

    /** El nombre como palabras completas, aceptando el plural de cada una («cafes americanos»). */
    private static Pattern namePattern(Product p) {
        StringBuilder regex = new StringBuilder("\\b");
        String[] words = TextNormalizer.normalize(p.name()).split("\\s+");
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            // «pan» → panes, «cafe» → cafes, «taco» → tacos; y si se guardó en plural, también el singular.
            String stem = w.length() > 3 && w.endsWith("es") ? w.substring(0, w.length() - 2)
                    : w.length() > 2 && w.endsWith("s") ? w.substring(0, w.length() - 1) : w;
            regex.append(i == 0 ? "" : "\\s+").append(Pattern.quote(stem)).append("(?:e?s)?");
        }
        return Pattern.compile(regex.append("\\b").toString());
    }

    // ------------------------------------------------------------------ tienda pública

    /** Clave de la tienda pública de la cuenta: va en el link que se comparte. Se crea la primera vez. */
    public synchronized String token(String accountId) {
        Shop shop = shop(accountId);
        if (shop.token == null) {
            shop.token = randomHex(12);
            save();
        }
        return shop.token;
    }

    /** false si el negocio cerró su tienda: la página se ve, pero no deja pedir. */
    public synchronized boolean open(String accountId) {
        return !shop(accountId).closed;
    }

    public synchronized void setOpen(String accountId, boolean open) {
        Shop shop = shop(accountId);
        if (shop.closed == open) {
            shop.closed = !open;
            save();
        }
    }

    /** Cuenta dueña de esa clave, o null si no existe. */
    public synchronized String accountFor(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        return shops.entrySet().stream().filter(e -> token.equals(e.getValue().token))
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    // ------------------------------------------------------------------ archivo

    private Shop shop(String accountId) {
        return shops.computeIfAbsent(accountId, k -> new Shop());
    }

    private String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    private void load() {
        if (rows != null && !rows.empty()) {
            loadRows();
            return;
        }
        loadDocument();
        if (rows != null && restored) {
            save(); // pasa el catálogo de antes (archivo o documento) a las tablas, una sola vez
        }
    }

    private void loadRows() {
        try {
            for (Map<String, Object> r : rows.read(SHOPS, "account_id")) {
                Shop shop = shop((String) r.get("account_id"));
                shop.token = (String) r.get("token");
                shop.closed = Boolean.TRUE.equals(r.get("closed")) || Integer.valueOf(1).equals(r.get("closed"));
            }
            for (Map<String, Object> r : rows.read(PRODUCTS, "account_id, ordinal")) {
                Object stock = r.get("stock");
                shop((String) r.get("account_id")).products.add(new Product((String) r.get("id"),
                        (String) r.get("name"), ((Number) r.get("price_centavos")).longValue(),
                        stock == null ? null : ((Number) stock).intValue()));
            }
            rows.prime(buildRows());
            restored = true;
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer el catálogo de la base de datos: " + e.getMessage(), e);
        }
    }

    private Map<String, List<Map<String, Object>>> buildRows() {
        List<Map<String, Object>> shopRows = new ArrayList<>();
        List<Map<String, Object>> productRows = new ArrayList<>();
        for (Entry<String, Shop> e : shops.entrySet()) {
            Shop shop = e.getValue();
            shopRows.add(RowSync.row("account_id", e.getKey(), "token", shop.token, "closed", shop.closed));
            int ordinal = 0;
            for (Product p : shop.products) {
                productRows.add(RowSync.row("account_id", e.getKey(), "id", p.id(), "ordinal", ordinal++,
                        "name", p.name(), "name_key", TextNormalizer.normalize(p.name()),
                        "price_centavos", p.priceCentavos(), "stock", p.stock()));
            }
        }
        return Map.of("shops", shopRows, "products", productRows);
    }

    private void loadDocument() {
        JsonNode loaded = snap.read();
        if (loaded == null) {
            return;
        }
        try {
            JsonNode root = loaded;
            root.path("shops").fields().forEachRemaining(e -> {
                Shop shop = shop(e.getKey());
                shop.token = e.getValue().path("token").asText(null);
                shop.closed = e.getValue().path("closed").asBoolean(false);
                for (JsonNode p : e.getValue().path("products")) {
                    shop.products.add(new Product(p.path("id").asText(), p.path("name").asText(),
                            p.path("priceCentavos").asLong(), p.hasNonNull("stock") ? p.path("stock").asInt() : null));
                }
            });
            restored = true;
        } catch (RuntimeException e) {
            throw new IllegalStateException("No pude leer el catálogo: " + e.getMessage(), e);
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
        ObjectNode all = root.putObject("shops");
        shops.forEach((account, shop) -> {
            ObjectNode node = all.putObject(account);
            node.put("token", shop.token);
            node.put("closed", shop.closed);
            ArrayNode products = node.putArray("products");
            for (Product p : shop.products) {
                ObjectNode n = products.addObject().put("id", p.id()).put("name", p.name())
                        .put("priceCentavos", p.priceCentavos());
                if (p.stock() != null) {
                    n.put("stock", p.stock());
                }
            }
        });
        snap.write(root);
    }
}
