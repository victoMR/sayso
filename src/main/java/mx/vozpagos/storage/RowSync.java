package mx.vozpagos.storage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Guarda el estado de un almacén en tablas con filas propias: solo se escribe lo que cambió, todo en una
 * transacción.
 *
 * <p>El almacén sigue siendo el que tiene las reglas de negocio y trabaja en memoria; cada vez que guarda, le
 * entrega aquí las filas que deberían existir. Esta clase las compara con las que ya están en la base y manda
 * solo los {@code INSERT}, {@code UPDATE} y {@code DELETE} necesarios, los padres primero y los hijos al
 * borrar primero. Si algo falla, la transacción se deshace y la base queda como estaba. Las llaves, los
 * {@code CHECK} y los {@code UNIQUE} de las tablas hacen cumplir las reglas aunque el código se equivoque.
 *
 * <p>Los nombres de tablas y columnas son siempre constantes del código, nunca texto de una persona; los
 * valores van como parámetros de sentencias preparadas.
 */
public final class RowSync {

    /** @param keys columnas de la llave primaria; el resto de las columnas de cada fila es lo que se actualiza */
    public record Table(String name, List<String> keys) {
        public static Table of(String name, String... keys) {
            return new Table(name, List.of(keys));
        }
    }

    private final Db db;
    private final String store;
    private final List<Table> tables;
    /** Lo último que se sabe que está en la base, por tabla y llave. */
    private final Map<String, Map<List<Object>, Map<String, Object>>> persisted = new HashMap<>();

    /** @param tables de padres a hijos */
    public RowSync(Db db, String store, Table... tables) {
        this.db = db;
        this.store = store;
        this.tables = List.of(tables);
        for (Table t : tables) {
            persisted.put(t.name(), new LinkedHashMap<>());
        }
    }

    /** Las filas de una tabla, como están en la base (para armar el estado al arrancar). */
    public List<Map<String, Object>> read(Table table, String orderBy) {
        // El nombre de la tabla y el orden son constantes del código.
        return db.jdbc().queryForList("SELECT * FROM " + table.name() + (orderBy == null ? "" : " ORDER BY " + orderBy));
    }

    /** ¿Ninguna de las tablas tiene filas? Entonces toca importar el estado de antes. */
    public boolean empty() {
        return tables.stream().allMatch(t -> db.isEmpty(t.name()));
    }

    /** Da por sabido que esas filas ya están en la base (después de armar el estado con ellas). */
    public void prime(Map<String, List<Map<String, Object>>> rows) {
        for (Table t : tables) {
            Map<List<Object>, Map<String, Object>> byKey = new LinkedHashMap<>();
            for (Map<String, Object> row : rows.getOrDefault(t.name(), List.of())) {
                byKey.put(key(t, row), row);
            }
            persisted.put(t.name(), byKey);
        }
    }

    /**
     * Deja la base igual a {@code desired}: las filas que faltan se insertan, las que cambiaron se actualizan y
     * las que ya no están se borran, todo o nada.
     */
    public synchronized void commit(Map<String, List<Map<String, Object>>> desired) {
        Map<String, Map<List<Object>, Map<String, Object>>> next = new HashMap<>();
        for (Table t : tables) {
            Map<List<Object>, Map<String, Object>> byKey = new LinkedHashMap<>();
            for (Map<String, Object> row : desired.getOrDefault(t.name(), List.of())) {
                if (byKey.put(key(t, row), row) != null) {
                    throw new IllegalStateException("Fila repetida en " + t.name());
                }
            }
            next.put(t.name(), byKey);
        }
        try {
            db.tx(() -> apply(next));
            persisted.clear();
            persisted.putAll(next);
            DurableFiles.storeSaved("rows-" + store);
        } catch (RuntimeException e) {
            DurableFiles.storeFailed("rows-" + store, e);
            throw new IllegalStateException("No pude guardar en la base de datos (" + store + "): " + e.getMessage(), e);
        }
    }

    private void apply(Map<String, Map<List<Object>, Map<String, Object>>> next) {
        for (int i = tables.size() - 1; i >= 0; i--) {
            Table t = tables.get(i);
            Map<List<Object>, Map<String, Object>> before = persisted.get(t.name());
            for (List<Object> k : before.keySet()) {
                if (!next.get(t.name()).containsKey(k)) {
                    db.jdbc().update("DELETE FROM " + t.name() + " WHERE " + where(t), k.toArray());
                }
            }
        }
        for (Table t : tables) {
            Map<List<Object>, Map<String, Object>> before = persisted.get(t.name());
            for (Map.Entry<List<Object>, Map<String, Object>> e : next.get(t.name()).entrySet()) {
                Map<String, Object> old = before.get(e.getKey());
                if (old == null) {
                    insert(t, e.getValue());
                } else if (!old.equals(e.getValue())) {
                    update(t, e.getKey(), e.getValue());
                }
            }
        }
    }

    private void insert(Table t, Map<String, Object> row) {
        String cols = String.join(", ", row.keySet());
        String marks = row.keySet().stream().map(c -> "?").collect(Collectors.joining(", "));
        db.jdbc().update("INSERT INTO " + t.name() + " (" + cols + ") VALUES (" + marks + ")", row.values().toArray());
    }

    private void update(Table t, List<Object> key, Map<String, Object> row) {
        List<String> cols = row.keySet().stream().filter(c -> !t.keys().contains(c)).toList();
        if (cols.isEmpty()) {
            return;
        }
        List<Object> args = new ArrayList<>();
        for (String c : cols) {
            args.add(row.get(c));
        }
        args.addAll(key);
        db.jdbc().update("UPDATE " + t.name() + " SET " + cols.stream().map(c -> c + " = ?")
                .collect(Collectors.joining(", ")) + " WHERE " + where(t), args.toArray());
    }

    private static String where(Table t) {
        return t.keys().stream().map(k -> k + " = ?").collect(Collectors.joining(" AND "));
    }

    private static List<Object> key(Table t, Map<String, Object> row) {
        List<Object> key = new ArrayList<>();
        for (String k : t.keys()) {
            Object v = row.get(k);
            if (v == null) {
                throw new IllegalStateException("Falta la llave " + k + " en " + t.name());
            }
            key.add(v);
        }
        return key;
    }

    /** Una fila con las columnas en el orden dado: {@code row("id", x, "name", y)}. */
    public static Map<String, Object> row(Object... pairs) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            row.put((String) pairs[i], pairs[i + 1]);
        }
        return row;
    }
}
