package mx.vozpagos.storage;

import java.util.UUID;

/**
 * Una base de pruebas con las mismas tablas (Flyway) que la de verdad.
 *
 * <p>Por defecto es H2 en memoria en modo MariaDB: rápida y sin instalar nada. Si existe la variable de entorno
 * {@code SAYSO_TEST_MARIADB} (por ejemplo {@code jdbc:mariadb://127.0.0.1:3306}), cada prueba usa en cambio un
 * esquema nuevo en un MariaDB real, con el usuario de {@code SAYSO_TEST_MARIADB_USER} y la contraseña de
 * {@code SAYSO_TEST_MARIADB_PASSWORD}. Así las mismas pruebas comprueban también lo que H2 solo imita (CHECK,
 * UNIQUE, llaves foráneas, {@code ON DUPLICATE KEY}, tipos binarios).
 */
public final class DbTestSupport {

    private static final String MARIADB = System.getenv("SAYSO_TEST_MARIADB");

    private DbTestSupport() {
    }

    /** Una base nueva y vacía, con el esquema ya creado. */
    public static Db fresh() {
        return connect(newUrl());
    }

    /** Abre (o vuelve a abrir) la base de esa dirección: sirve para simular un reinicio de la app. */
    public static Db connect(String url) {
        if (url.startsWith("jdbc:mariadb:")) {
            return Db.connect(url, System.getenv().getOrDefault("SAYSO_TEST_MARIADB_USER", "root"),
                    System.getenv().getOrDefault("SAYSO_TEST_MARIADB_PASSWORD", ""), null, null);
        }
        return Db.connect(url, "sa", "", null, null);
    }

    /** La dirección de una base nueva, para poder volver a abrirla con {@link #connect}. */
    public static String newUrl() {
        if (MARIADB != null && !MARIADB.isBlank()) {
            return MARIADB + "/citest" + UUID.randomUUID().toString().replace("-", "") + "?createDatabaseIfNotExist=true";
        }
        return "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
    }
}
