package mx.vozpagos.security;

import static mx.vozpagos.TestSupport.USER;
import static mx.vozpagos.TestSupport.impostorVoice;
import static mx.vozpagos.TestSupport.ownerVoice;
import static mx.vozpagos.TestSupport.spokenChallenge;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.payments.Contact;
import mx.vozpagos.security.ConfirmationResult.Outcome;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DbTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Los bloqueos por voz en la base de datos: un reinicio no regala intentos nuevos. */
class LockoutDbTest {

    private static final long AMOUNT = 20_000L;

    @TempDir
    Path tmp;
    private Db db;
    private Fixture f;
    private Contact juan;

    @BeforeEach
    void setUp() {
        db = DbTestSupport.fresh();
        f = new Fixture();
        juan = f.gateway.findContacts(USER, "Juan Pérez").get(0);
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    private ConfirmationService start(Path legacy) {
        return new ConfirmationService(f.gateway, f.verifier, new UnavailableSecondFactor(), SpeechTranscriber.NONE,
                f.audit, f.settings, f.clock, legacy, db);
    }

    private Outcome attempt(ConfirmationService service, byte[] voice) {
        PendingOperation op = service.create(USER, juan, AMOUNT);
        return service.confirm(USER, op.id(), spokenChallenge(op), voice, null).outcome();
    }

    private void failUntilLocked(ConfirmationService service) {
        for (int i = 0; i < f.settings.lockoutAfterFailures(); i++) {
            attempt(service, impostorVoice());
        }
        assertTrue(service.isLocked(USER));
    }

    @Test
    void unBloqueoSobreviveAlReinicioYTerminaATiempo() {
        failUntilLocked(start(null));

        ConfirmationService restarted = start(null);
        assertTrue(restarted.isLocked(USER));
        assertEquals(Outcome.LOCKED, attempt(restarted, ownerVoice()));

        f.clock.advance(f.settings.lockoutDuration().plusSeconds(1));
        ConfirmationService later = start(null);
        assertFalse(later.isLocked(USER));
        assertEquals(Outcome.APPROVED, attempt(later, ownerVoice()));
    }

    @Test
    void losIntentosFallidosSeSiguenContandoEntreArranques() {
        int limit = f.settings.lockoutAfterFailures();
        for (int i = 0; i < limit - 1; i++) {
            attempt(start(null), impostorVoice());
            assertFalse(start(null).isLocked(USER));
        }
        ConfirmationService last = start(null);
        attempt(last, impostorVoice());
        assertTrue(start(null).isLocked(USER));
    }

    @Test
    void unaConfirmacionBuenaBorraLaCuentaTambienEnLaBase() {
        ConfirmationService service = start(null);
        for (int i = 0; i < f.settings.lockoutAfterFailures() - 1; i++) {
            attempt(service, impostorVoice());
        }
        assertEquals(Outcome.APPROVED, attempt(service, ownerVoice()));

        ConfirmationService restarted = start(null);
        attempt(restarted, impostorVoice());
        assertFalse(restarted.isLocked(USER));
    }

    @Test
    void elArchivoDeAntesSeImportaUnaSolaVez() throws Exception {
        Path file = tmp.resolve("agenda").resolve("bloqueos.json");
        failUntilLocked(new ConfirmationService(f.gateway, f.verifier, new UnavailableSecondFactor(),
                SpeechTranscriber.NONE, f.audit, f.settings, f.clock, file));
        String before = Files.readString(file);

        assertTrue(start(file).isLocked(USER));
        assertTrue(start(file).isLocked(USER));
        assertEquals(1, db.jdbc().queryForObject("SELECT COUNT(*) FROM lockouts", Integer.class));
        assertEquals(before, Files.readString(file));
    }
}
