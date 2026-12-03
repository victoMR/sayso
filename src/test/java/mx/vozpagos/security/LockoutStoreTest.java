package mx.vozpagos.security;

import static mx.vozpagos.TestSupport.INITIAL_BALANCE;
import static mx.vozpagos.TestSupport.USER;
import static mx.vozpagos.TestSupport.impostorVoice;
import static mx.vozpagos.TestSupport.ownerVoice;
import static mx.vozpagos.TestSupport.spokenChallenge;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.payments.Contact;
import mx.vozpagos.security.ConfirmationResult.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Reiniciar el servidor no borra el bloqueo ni regala intentos nuevos. */
class LockoutStoreTest {

    private static final long AMOUNT = 20_000L;

    @TempDir
    Path tmp;
    private Path file;
    private Fixture f;
    private Contact juan;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        file = tmp.resolve("agenda").resolve("bloqueos.json");
        juan = f.gateway.findContacts(USER, "Juan Pérez").get(0);
    }

    /** Un «arranque»: servicio nuevo sobre el mismo archivo. */
    private ConfirmationService start() {
        return new ConfirmationService(f.gateway, f.verifier, new UnavailableSecondFactor(), SpeechTranscriber.NONE,
                f.audit, f.settings, f.clock, file);
    }

    private static Outcome attempt(ConfirmationService service, Contact to, byte[] voice) {
        PendingOperation op = service.create(USER, to, AMOUNT);
        return service.confirm(USER, op.id(), spokenChallenge(op), voice, null).outcome();
    }

    private void failUntilLocked(ConfirmationService service) {
        for (int i = 0; i < f.settings.lockoutAfterFailures(); i++) {
            attempt(service, juan, impostorVoice());
        }
        assertTrue(service.isLocked(USER));
    }

    @Test
    void aLockSurvivesARestartAndStillEndsOnTime() {
        failUntilLocked(start());

        ConfirmationService restarted = start();
        assertTrue(restarted.isLocked(USER));
        assertEquals(Outcome.LOCKED, attempt(restarted, juan, ownerVoice()));
        assertEquals(INITIAL_BALANCE, f.balance());

        f.clock.advance(f.settings.lockoutDuration().plusSeconds(1));
        ConfirmationService later = start();
        assertFalse(later.isLocked(USER));
        assertEquals(Outcome.APPROVED, attempt(later, juan, ownerVoice()));
    }

    @Test
    void failedAttemptsKeepCountingAcrossRestarts() {
        int limit = f.settings.lockoutAfterFailures();
        // Un intento fallido por arranque: sin guardar la cuenta, nunca se llegaría al bloqueo.
        for (int i = 0; i < limit - 1; i++) {
            ConfirmationService service = start();
            attempt(service, juan, impostorVoice());
            assertFalse(service.isLocked(USER));
        }
        ConfirmationService last = start();
        attempt(last, juan, impostorVoice());
        assertTrue(last.isLocked(USER));
        assertTrue(start().isLocked(USER));
    }

    @Test
    void aGoodConfirmationResetsTheCountOnDiskToo() {
        ConfirmationService service = start();
        for (int i = 0; i < f.settings.lockoutAfterFailures() - 1; i++) {
            attempt(service, juan, impostorVoice());
        }
        assertEquals(Outcome.APPROVED, attempt(service, juan, ownerVoice()));

        ConfirmationService restarted = start();
        attempt(restarted, juan, impostorVoice());
        assertFalse(restarted.isLocked(USER));
    }

    @Test
    void anUnreadableFileStartsWithoutLocksAndIsRewrittenOnTheNextFailure() throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{ roto");
        ConfirmationService service = start();
        assertFalse(service.isLocked(USER));
        failUntilLocked(service);
        assertTrue(start().isLocked(USER));
    }

    @Test
    void withoutAFileTheLockLivesOnlyInMemory() throws IOException {
        failUntilLocked(f.confirmations);
        try (var files = Files.list(tmp)) {
            assertEquals(0, files.count());
        }
        f.clock.advance(Duration.ofSeconds(1));
        assertTrue(f.confirmations.isLocked(USER));
    }
}
