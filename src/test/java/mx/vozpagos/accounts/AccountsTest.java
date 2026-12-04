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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Cuentas y sesiones: validación, contraseñas que no se guardan y sesiones que caducan. */
class AccountsTest {

    /** Contraseña de prueba: solo existe aquí. */
    private static final String PASSWORD = "mostrador-de-prueba-7";
    private static final int FAST = 1_000;

    @TempDir
    Path dir;

    private final Instant start = Instant.parse("2026-12-03T18:00:00Z");

    private Clock at(Duration later) {
        return Clock.fixed(start.plus(later), ZoneOffset.UTC);
    }

    @Test
    void creaLaCuentaYSoloEntraConSuContrasena() {
        Accounts accounts = new Accounts(null, at(Duration.ZERO), FAST);

        Account account = accounts.register("  Ana   López ", "Ana@Ejemplo.MX", PASSWORD);

        assertThat(account).isEqualTo(new Account("Ana López", "ana@ejemplo.mx"));
        assertThat(accounts.authenticate("ANA@ejemplo.mx ", PASSWORD)).contains(account);
        assertThat(accounts.authenticate("ana@ejemplo.mx", PASSWORD + "x")).isEmpty();
        assertThat(accounts.authenticate("otra@ejemplo.mx", PASSWORD)).isEmpty();
        assertThat(accounts.authenticate(null, null)).isEmpty();
    }

    @Test
    void rechazaDatosQueNoPasanYDiceCualCampo() {
        Accounts accounts = new Accounts(null, at(Duration.ZERO), FAST);

        assertInvalid(() -> accounts.register(" ", "ana@ejemplo.mx", PASSWORD), "name");
        assertInvalid(() -> accounts.register("A", "ana@ejemplo.mx", PASSWORD), "name");
        assertInvalid(() -> accounts.register("Ana", "", PASSWORD), "email");
        assertInvalid(() -> accounts.register("Ana", "ana@ejemplo", PASSWORD), "email");
        assertInvalid(() -> accounts.register("Ana", "ana ejemplo.mx", PASSWORD), "email");
        assertInvalid(() -> accounts.register("Ana", "ana@ejemplo.mx", "corta1"), "password");
        assertInvalid(() -> accounts.register("Ana", "ana@ejemplo.mx", "sinnumeros"), "password");
        assertInvalid(() -> accounts.register("Ana", "ana@ejemplo.mx", "1234567890"), "password");
        assertInvalid(() -> accounts.register("Ana", "ana7@ejemplo.mx", "ANA7@ejemplo.mx"), "password");
        assertThat(accounts.count()).isZero();
    }

    @Test
    void unCorreoNoPuedeTenerDosCuentas() {
        Accounts accounts = new Accounts(null, at(Duration.ZERO), FAST);
        accounts.register("Ana", "ana@ejemplo.mx", PASSWORD);

        assertThatThrownBy(() -> accounts.register("Otra Ana", "ANA@ejemplo.mx", PASSWORD))
                .isInstanceOfSatisfying(Accounts.Invalid.class, e -> {
                    assertThat(e.field()).isEqualTo("email");
                    assertThat(e.duplicate()).isTrue();
                });
        assertThat(accounts.count()).isEqualTo(1);
    }

    @Test
    void elArchivoNoLlevaLaContrasenaNiLaFichaDeSesion() throws Exception {
        Path file = dir.resolve("usuarios.json");
        Accounts accounts = new Accounts(file, at(Duration.ZERO), FAST);
        Account ana = accounts.register("Ana", "ana@ejemplo.mx", PASSWORD);
        String token = accounts.openSession(ana);

        String saved = Files.readString(file);

        assertThat(saved).contains("ana@ejemplo.mx").doesNotContain(PASSWORD).doesNotContain(token);
    }

    @Test
    void cuentasYSesionesSobrevivenAUnReinicio() {
        Path file = dir.resolve("usuarios.json");
        Accounts before = new Accounts(file, at(Duration.ZERO), FAST);
        Account ana = before.register("Ana", "ana@ejemplo.mx", PASSWORD);
        String token = before.openSession(ana);

        Accounts after = new Accounts(file, at(Duration.ofHours(1)), FAST);

        assertThat(after.authenticate("ana@ejemplo.mx", PASSWORD)).contains(ana);
        assertThat(after.session(token)).contains(ana);
    }

    @Test
    void laSesionCaducaYSeCierraAlSalir() {
        Path file = dir.resolve("usuarios.json");
        Accounts accounts = new Accounts(file, at(Duration.ZERO), FAST);
        Account ana = accounts.register("Ana", "ana@ejemplo.mx", PASSWORD);
        String token = accounts.openSession(ana);
        String other = accounts.openSession(ana);

        assertThat(accounts.session(token)).contains(ana);
        assertThat(accounts.session("no-es-una-ficha")).isEmpty();
        assertThat(accounts.session(null)).isEmpty();

        accounts.closeSession(token);
        assertThat(accounts.session(token)).isEmpty();
        assertThat(accounts.session(other)).contains(ana);

        Accounts later = new Accounts(file, at(Accounts.SESSION_TTL.plusSeconds(1)), FAST);
        assertThat(later.session(other)).isEmpty();
    }

    private static void assertInvalid(Runnable action, String field) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(Accounts.Invalid.class, e -> {
            assertThat(e.field()).isEqualTo(field);
            assertThat(e.getMessage()).isNotBlank();
        });
    }
}
