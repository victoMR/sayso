package mx.vozpagos.security;

import static mx.vozpagos.TestSupport.INITIAL_BALANCE;
import static mx.vozpagos.TestSupport.USER;
import static mx.vozpagos.TestSupport.impostorVoice;
import static mx.vozpagos.TestSupport.ownerVoice;
import static mx.vozpagos.TestSupport.spokenChallenge;
import static mx.vozpagos.TestSupport.wrongChallenge;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.config.Settings;
import mx.vozpagos.payments.Contact;
import mx.vozpagos.security.ConfirmationResult.Outcome;
import mx.vozpagos.security.PendingOperation.Status;
import mx.vozpagos.voice.FakeSpeakerVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ConfirmationServiceTest {

    private static final long AMOUNT = 25_000L;

    private Fixture f;
    private Contact juan;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        juan = f.gateway.findContacts(USER, "Juan Pérez").get(0);
    }

    @Test
    void creatingTheOperationMovesNoMoney() {
        PendingOperation op = f.confirmations.create(USER, juan, AMOUNT);
        assertEquals(Status.PENDING, op.status());
        assertEquals(4, op.challenge().length());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void ownerVoiceWithCorrectChallengeExecutesTheTransfer() {
        PendingOperation op = f.confirmations.create(USER, juan, AMOUNT);
        ConfirmationResult result = f.confirmations.confirm(USER, op.id(), spokenChallenge(op), ownerVoice(), null);
        assertEquals(Outcome.APPROVED, result.outcome());
        assertNotNull(result.receipt());
        assertEquals(Status.COMPLETED, op.status());
        assertEquals(INITIAL_BALANCE - AMOUNT, f.balance());
    }

    @Test
    void challengeSpokenAsWordsIsAccepted() {
        assertTrue(ConfirmationService.containsChallenge("confirmo código cuatro siete uno nueve", "4719"));
        assertTrue(ConfirmationService.containsChallenge("Confirmo, código 4719.", "4719"));
        assertTrue(ConfirmationService.containsChallenge("confirmo código 4 7 1 9", "4719"));
        assertFalse(ConfirmationService.containsChallenge("confirmo código 4 7 1", "4719"));
        assertFalse(ConfirmationService.containsChallenge("4 7 y luego 1 9", "4719"));
        assertFalse(ConfirmationService.containsChallenge(null, "4719"));
    }

    @Test
    void wrongVoiceIsRejectedAndNothingMoves() {
        PendingOperation op = f.confirmations.create(USER, juan, AMOUNT);
        ConfirmationResult result = f.confirmations.confirm(USER, op.id(), spokenChallenge(op), impostorVoice(),
                null);
        assertEquals(Outcome.VOICE_MISMATCH, result.outcome());
        assertEquals(2, result.attemptsLeft());
        assertEquals(Status.PENDING, op.status());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void wrongChallengeIsRejectedEvenWithTheOwnersVoice() {
        PendingOperation op = f.confirmations.create(USER, juan, AMOUNT);
        ConfirmationResult result = f.confirmations.confirm(USER, op.id(), wrongChallenge(op), ownerVoice(), null);
        assertEquals(Outcome.CHALLENGE_MISMATCH, result.outcome());
        assertEquals(INITIAL_BALANCE, f.balance());

        ConfirmationResult noTranscript = f.confirmations.confirm(USER, op.id(), null, ownerVoice(), null);
        assertEquals(Outcome.CHALLENGE_MISMATCH, noTranscript.outcome());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void aChallengeFromAnotherOperationDoesNotWork() {
        PendingOperation first = f.confirmations.create(USER, juan, AMOUNT);
        String oldPhrase = spokenChallenge(first);
        PendingOperation second = f.confirmations.create(USER, juan, AMOUNT);
        // Crear la segunda cancela la primera.
        assertEquals(Status.CANCELLED, first.status());
        assertEquals(Outcome.NOT_PENDING,
                f.confirmations.confirm(USER, first.id(), oldPhrase, ownerVoice(), null).outcome());
        if (!first.challenge().equals(second.challenge())) {
            assertEquals(Outcome.CHALLENGE_MISMATCH,
                    f.confirmations.confirm(USER, second.id(), oldPhrase, ownerVoice(), null).outcome());
        }
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void expiredOperationCannotBeConfirmed() {
        PendingOperation op = f.confirmations.create(USER, juan, AMOUNT);
        f.clock.advance(f.settings.confirmationTtl().plusSeconds(1));
        ConfirmationResult result = f.confirmations.confirm(USER, op.id(), spokenChallenge(op), ownerVoice(), null);
        assertEquals(Outcome.EXPIRED, result.outcome());
        assertEquals(Status.EXPIRED, op.status());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void operationIsCancelledAfterTooManyAttempts() {
        PendingOperation op = f.confirmations.create(USER, juan, AMOUNT);
        assertEquals(Outcome.VOICE_MISMATCH,
                f.confirmations.confirm(USER, op.id(), spokenChallenge(op), impostorVoice(), null).outcome());
        assertEquals(Outcome.CHALLENGE_MISMATCH,
                f.confirmations.confirm(USER, op.id(), wrongChallenge(op), ownerVoice(), null).outcome());
        assertEquals(Outcome.TOO_MANY_ATTEMPTS,
                f.confirmations.confirm(USER, op.id(), spokenChallenge(op), impostorVoice(), null).outcome());
        assertEquals(Status.CANCELLED, op.status());

        // Ya cancelada, ni la voz correcta la revive.
        assertEquals(Outcome.NOT_PENDING,
                f.confirmations.confirm(USER, op.id(), spokenChallenge(op), ownerVoice(), null).outcome());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void confirmingTwiceDoesNotPayTwice() {
        PendingOperation op = f.confirmations.create(USER, juan, AMOUNT);
        assertEquals(Outcome.APPROVED,
                f.confirmations.confirm(USER, op.id(), spokenChallenge(op), ownerVoice(), null).outcome());
        assertEquals(Outcome.NOT_PENDING,
                f.confirmations.confirm(USER, op.id(), spokenChallenge(op), ownerVoice(), null).outcome());
        assertEquals(INITIAL_BALANCE - AMOUNT, f.balance());
    }

    @Test
    void anotherUserCannotConfirmTheOperation() {
        PendingOperation op = f.confirmations.create(USER, juan, AMOUNT);
        assertEquals(Outcome.NOT_FOUND,
                f.confirmations.confirm("otra-persona", op.id(), spokenChallenge(op), ownerVoice(), null).outcome());
        assertEquals(Outcome.NOT_FOUND,
                f.confirmations.confirm(USER, "no-existe", spokenChallenge(op), ownerVoice(), null).outcome());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void invalidAudioCountsAsAFailedAttempt() {
        PendingOperation op = f.confirmations.create(USER, juan, AMOUNT);
        ConfirmationResult result = f.confirmations.confirm(USER, op.id(), spokenChallenge(op),
                new byte[] {1, 2, 3}, null);
        assertEquals(Outcome.INVALID_AUDIO, result.outcome());
        assertEquals(2, result.attemptsLeft());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void amountsAboveTheThresholdNeedASecondFactor() {
        long big = f.settings.secondFactorThresholdCentavos() + 100L;
        assertFalse(f.confirmations.canAuthorize(big));
        PendingOperation op = f.confirmations.create(USER, juan, big);
        ConfirmationResult result = f.confirmations.confirm(USER, op.id(), spokenChallenge(op), ownerVoice(), null);
        assertEquals(Outcome.SECOND_FACTOR_REQUIRED, result.outcome());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void notEnrolledUserCannotConfirm() {
        FakeSpeakerVerifier empty = new FakeSpeakerVerifier();
        ConfirmationService service = new ConfirmationService(f.gateway, empty, new UnavailableSecondFactor(),
                SpeechTranscriber.NONE, f.audit, f.settings, f.clock);
        PendingOperation op = service.create(USER, juan, AMOUNT);
        assertEquals(Outcome.NOT_ENROLLED,
                service.confirm(USER, op.id(), spokenChallenge(op), ownerVoice(), null).outcome());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void repeatedVoiceFailuresLockConfirmations() {
        Settings s = f.settings;
        int failures = 0;
        while (failures < s.lockoutAfterFailures()) {
            PendingOperation op = f.confirmations.create(USER, juan, AMOUNT);
            f.confirmations.confirm(USER, op.id(), spokenChallenge(op), impostorVoice(), null);
            failures++;
        }
        PendingOperation locked = f.confirmations.create(USER, juan, AMOUNT);
        assertEquals(Outcome.LOCKED,
                f.confirmations.confirm(USER, locked.id(), spokenChallenge(locked), ownerVoice(), null).outcome());
        assertEquals(INITIAL_BALANCE, f.balance());

        f.clock.advance(s.lockoutDuration().plus(Duration.ofSeconds(1)));
        PendingOperation after = f.confirmations.create(USER, juan, AMOUNT);
        assertEquals(Outcome.APPROVED,
                f.confirmations.confirm(USER, after.id(), spokenChallenge(after), ownerVoice(), null).outcome());
    }

    @Test
    void invalidAmountsCannotBecomeOperations() {
        assertThrows(IllegalArgumentException.class, () -> f.confirmations.create(USER, juan, 0L));
        assertThrows(IllegalArgumentException.class, () -> f.confirmations.create(USER, juan, -100L));
        assertThrows(IllegalArgumentException.class,
                () -> f.confirmations.create(USER, juan, f.settings.maxTransferCentavos() + 1));
    }

    @Test
    void everyAttemptIsAuditedWithoutBiometricData() {
        PendingOperation op = f.confirmations.create(USER, juan, AMOUNT);
        f.confirmations.confirm(USER, op.id(), spokenChallenge(op), impostorVoice(), null);
        f.confirmations.confirm(USER, op.id(), spokenChallenge(op), ownerVoice(), null);
        long attempts = f.audit.recent().stream()
                .filter(e -> e.type().equals("TRANSFER_CONFIRMATION") && op.id().equals(e.operationId()))
                .count();
        assertEquals(2, attempts);
        assertNotEquals(0, f.audit.recent().size());
        // La frase de confirmación (transcripción) no debe quedar en la bitácora.
        assertTrue(f.audit.recent().stream()
                .noneMatch(e -> e.detail() != null && (e.detail().contains("confirmo")
                        || e.detail().contains(op.challengePhrase()))));
    }
}
