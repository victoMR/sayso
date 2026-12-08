package mx.vozpagos.storage;

import java.util.UUID;

/** Una base de pruebas: H2 en memoria en modo MariaDB, con las mismas tablas (Flyway) que la de verdad. */
public final class DbTestSupport {

    private DbTestSupport() {
    }

    /** Una base nueva y vacía, con el esquema ya creado. */
    public static Db fresh() {
        return connect("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
    }

    /** Abre (o vuelve a abrir) la base de esa dirección: sirve para simular un reinicio de la app. */
    public static Db connect(String url) {
        return Db.connect(url, "sa", "", null, null);
    }

    /** La dirección de una base nueva, para poder volver a abrirla con {@link #connect}. */
    public static String newUrl() {
        return "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
    }
}
