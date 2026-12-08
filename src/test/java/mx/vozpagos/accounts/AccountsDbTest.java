package mx.vozpagos.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import mx.vozpagos.accounts.Accounts.Account;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DbTestSupport;
import mx.vozpagos.storage.DurableFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Cuentas y sesiones guardadas en la base de datos: sobreviven al reinicio y la base hace cumplir las reglas. */
class AccountsDbTest {

    private static final String PASSWORD = "mostrador-de-prueba-7";
    private static final int FAST = 1_000;

    @TempDir
    Path dir;

    private final Instant start = Instant.parse("2026-12-03T18:00:00Z");
    private String url;
    private Db db;

    private Clock at(Duration later) {
        return Clock.fixed(start.plus(later), ZoneOffset.UTC);
    }

    @BeforeEach
    void abre() {
        url = DbTestSupport.newUrl();
        db = DbTestSupport.connect(url);
    }

    @AfterEach
    void cierra() {
        db.close();
    }

    /** Un «arranque» de la app: objeto nuevo sobre la misma base. */
    private Accounts arranca(Duration later) {
        return new Accounts(null, at(later), FAST, db);
    }

    @Test
    void laCuentaYLaSesionSobrevivenAlReinicio() {
        Accounts first = arranca(Duration.ZERO);
        Account ana = first.register("Ana López", "ana@ejemplo.mx", PASSWORD);
        String token = first.openSession(ana);

        Accounts restarted = arranca(Duration.ofHours(1));
        assertThat(restarted.count()).isEqualTo(1);
        assertThat(restarted.authenticate("ana@ejemplo.mx", PASSWORD)).contains(ana);
        assertThat(restarted.session(token)).contains(ana);
        assertThat(restarted.first()).contains(ana);
    }

    @Test
    void laContrasenaNoSeGuardaYDeLaFichaSoloElHash() {
        Accounts accounts = arranca(Duration.ZERO);
        String token = accounts.openSession(accounts.register("Ana López", "ana@ejemplo.mx", PASSWORD));

        String stored = db.jdbc().queryForObject("SELECT CONCAT(salt, hash) FROM accounts", String.class)
                + db.jdbc().queryForObject("SELECT id FROM sessions", String.class);
        assertThat(stored).doesNotContain(PASSWORD).doesNotContain(token);
        assertThat(db.jdbc().queryForObject("SELECT id FROM sessions", String.class)).hasSize(44);
    }

    @Test
    void elCorreoRepetidoLoRechazaLaBaseAunqueLaMemoriaNoLoSepa() {
        // Otro proceso (o una carrera) que todavía no vio la cuenta: su memoria está vacía.
        Accounts stale = arranca(Duration.ZERO);
        arranca(Duration.ZERO).register("Ana López", "ana@ejemplo.mx", PASSWORD);
        assertThat(stale.count()).isZero();

        // La restricción única de la tabla la frena, no solo la revisión del código.
        assertThatThrownBy(() -> stale.register("Otra Ana", "ANA@ejemplo.mx", PASSWORD))
                .isInstanceOfSatisfying(Accounts.Invalid.class, e -> assertThat(e.duplicate()).isTrue());
        assertThat(stale.count()).isZero();
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isEqualTo(1);
    }

    @Test
    void cerrarLaSesionLaBorraDeLaBase() {
        Accounts accounts = arranca(Duration.ZERO);
        Account ana = accounts.register("Ana López", "ana@ejemplo.mx", PASSWORD);
        String token = accounts.openSession(ana);

        accounts.closeSession(token);

        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM sessions", Integer.class)).isZero();
        assertThat(arranca(Duration.ofMinutes(1)).session(token)).isEmpty();
    }

    @Test
    void lasSesionesVencidasSeLimpianAlAbrirOtra() {
        Accounts accounts = arranca(Duration.ZERO);
        Account ana = accounts.register("Ana López", "ana@ejemplo.mx", PASSWORD);
        accounts.openSession(ana);

        Accounts later = arranca(Accounts.SESSION_TTL.plusMinutes(1));
        assertThat(later.session("x")).isEmpty();
        later.openSession(ana);

        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM sessions", Integer.class)).isEqualTo(1);
    }

    @Test
    void borrarUnaCuentaSeLlevaSusSesiones() {
        Accounts accounts = arranca(Duration.ZERO);
        accounts.openSession(accounts.register("Ana López", "ana@ejemplo.mx", PASSWORD));

        db.jdbc().update("DELETE FROM accounts WHERE email = ?", "ana@ejemplo.mx");

        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM sessions", Integer.class)).isZero();
    }

    @Test
    void elArchivoDeAntesSeImportaUnaSolaVezYQuedaIntacto() throws Exception {
        Path file = dir.resolve("usuarios.json");
        Accounts legacy = new Accounts(file, at(Duration.ZERO), FAST);
        Account ana = legacy.register("Ana López", "ana@ejemplo.mx", PASSWORD);
        String token = legacy.openSession(ana);
        String before = Files.readString(file);

        Accounts migrated = new Accounts(file, at(Duration.ofMinutes(5)), FAST, db);
        assertThat(migrated.authenticate("ana@ejemplo.mx", PASSWORD)).contains(ana);
        assertThat(migrated.session(token)).contains(ana);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isEqualTo(1);

        // Un segundo arranque lee la base y no vuelve a importar (ni duplica nada).
        Accounts again = new Accounts(file, at(Duration.ofMinutes(6)), FAST, db);
        assertThat(again.count()).isEqualTo(1);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isEqualTo(1);
        assertThat(Files.readString(file)).isEqualTo(before);
    }

    @Test
    void siLaBaseFallaElAltaNoQuedaEnMemoriaYSeAvisaEnLaSalud() {
        DurableFiles.storeSaved("accounts");
        Accounts accounts = arranca(Duration.ZERO);
        db.close();

        assertThatThrownBy(() -> accounts.register("Ana López", "ana@ejemplo.mx", PASSWORD))
                .isInstanceOf(IllegalStateException.class);
        assertThat(accounts.count()).isZero();
        assertThat(DurableFiles.failures()).anyMatch(f -> f.file().equals("mariadb-accounts"));
        DurableFiles.storeSaved("accounts");
    }
}
