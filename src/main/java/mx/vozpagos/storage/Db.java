package mx.vozpagos.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * La base de datos (MariaDB, InnoDB): conexión, tablas y transacciones.
 *
 * <p>Las tablas las crea Flyway al arrancar ({@code db/migration}); cada cambio de esquema es una migración
 * nueva, nunca se edita una vieja. Todo se consulta con sentencias preparadas: ningún texto del usuario se
 * pega en una consulta, así que no hay inyección de SQL posible por esa vía.
 *
 * <p>Una transacción ({@link #tx}) es todo o nada: si algo falla a la mitad, la base queda como estaba. Es lo
 * que faltaba con los archivos, donde cada uno se guardaba por su lado.
 */
public final class Db implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(Db.class);

    private final DataSource dataSource;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public Db(DataSource dataSource) {
        this.dataSource = dataSource;
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /**
     * Crea las tablas que falten (con el usuario de migración, que tiene permisos de esquema) y abre el
     * grupo de conexiones de la app (con su usuario, que solo puede leer y escribir filas).
     *
     * @param migrateUser vacío = se migra con el mismo usuario de la app
     */
    public static Db connect(String url, String user, String password, String migrateUser, String migratePassword) {
        migrate(url, user, password, migrateUser, migratePassword);

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(user);
        config.setPassword(password);
        config.setPoolName("sayso-db");
        config.setMaximumPoolSize(8);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(5_000);
        config.setValidationTimeout(3_000);
        config.setMaxLifetime(25 * 60_000L);
        return new Db(new HikariDataSource(config));
    }

    /**
     * Solo las migraciones, sin abrir el grupo de conexiones. El despliegue las corre antes de cambiar el jar
     * ({@code --solo-migrar}): así las tablas nuevas ya existen y tienen sus permisos cuando arranca la versión
     * nueva, y el sitio no se cae esperando.
     */
    public static void migrate(String url, String user, String password, String migrateUser, String migratePassword) {
        boolean separate = migrateUser != null && !migrateUser.isBlank();
        Flyway flyway = Flyway.configure()
                .dataSource(url, separate ? migrateUser : user, separate ? migratePassword : password)
                .locations("classpath:db/migration")
                .load();
        var result = flyway.migrate();
        log.info("Base de datos lista (esquema en la versión {}; {} migraciones aplicadas ahora).",
                result.targetSchemaVersion, result.migrationsExecuted);
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    /** Corre {@code work} en una transacción: si lanza una excepción, se deshace todo lo que hizo. */
    public void tx(Runnable work) {
        transaction.executeWithoutResult(status -> work.run());
    }

    public <T> T txResult(Supplier<T> work) {
        return transaction.execute(status -> work.get());
    }

    /** ¿Responde la base? Una consulta mínima con tiempo límite corto: la usa la revisión de salud. */
    public boolean ping() {
        try {
            Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
            return one != null && one == 1;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** ¿La tabla no tiene ninguna fila? Sirve para importar los archivos viejos una sola vez. */
    public boolean isEmpty(String table) {
        // El nombre de la tabla es siempre una constante del código, nunca algo que escriba una persona.
        Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return rows == null || rows == 0;
    }

    @Override
    public void close() {
        if (dataSource instanceof HikariDataSource pool) {
            pool.close();
        }
    }
}
