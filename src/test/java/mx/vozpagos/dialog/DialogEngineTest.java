package mx.vozpagos.dialog;

import static mx.vozpagos.TestSupport.INITIAL_BALANCE;
import static mx.vozpagos.TestSupport.USER;
import static mx.vozpagos.TestSupport.impostorVoice;
import static mx.vozpagos.TestSupport.ownerVoice;
import static mx.vozpagos.TestSupport.spokenChallenge;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.payments.ChargeStatus;
import mx.vozpagos.security.ConfirmationResult.Outcome;
import mx.vozpagos.security.PendingOperation;
import mx.vozpagos.security.PendingOperation.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DialogEngineTest {

    private Fixture f;
    private DialogSession session;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        session = new DialogSession("s1", USER, f.clock.instant());
    }

    private DialogReply say(String text) {
        return f.engine.handle(session, text);
    }

    // ------------------------------------------------------------------ saldo

    @Test
    void theConversationStartsEmptyAndThePersonSpeaksFirst() {
        DialogReply reply = f.engine.start(session);
        assertEquals("", reply.say(), "sin aviso propio no hay saludo ni texto de relleno");
        assertEquals(DialogState.IDLE, reply.state());
    }

    @Test
    void whoAreYouIsAnsweredInsteadOfNotUnderstood() {
        for (String ask : new String[] {"quien eres", "¿Quién eres?", "quién eres tú", "hola, ¿quién eres?", "cómo te llamas",
                "qué haces", "para qué sirves"}) {
            DialogReply reply = say(ask);
            assertTrue(reply.say().contains("Soy SaySo"), ask + " -> " + reply.say());
            assertEquals(DialogState.IDLE, reply.state());
        }
    }

    @Test
    void greetingsAndThanksGetAShortAnswerButACommandIsNotSwallowed() {
        assertTrue(say("hola").say().contains("¿Qué necesitas?"));
        assertEquals("A la orden.", say("gracias").say());
        DialogReply charge = say("hola, cobra 150 pesos por tacos");
        assertTrue(!charge.say().contains("¿Qué necesitas?"), charge.say());
    }

    @Test
    void balanceQuestion() {
        assertTrue(say("¿Cuál es mi saldo?").say().contains("12,500 pesos"));
        assertTrue(say("cuánto tengo").say().contains("12,500 pesos"));
        assertEquals(DialogState.IDLE, session.state());
    }

    // ------------------------------------------------------------------ transferir

    @Test
    void fullTransferCommandGoesStraightToVoiceConfirmation() {
        DialogReply reply = say("Haz una transferencia a Juan Pérez de doscientos cincuenta pesos");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, reply.state());
        PendingOperation op = reply.pending();
        assertNotNull(op);
        assertEquals(25_000L, op.amountCentavos());
        assertEquals("Juan Pérez", op.recipient().displayName());
        assertTrue(reply.say().contains("Juan Pérez"), reply.say());
        assertTrue(reply.say().contains("250 pesos"), reply.say());
        assertTrue(reply.say().contains(op.challengePhrase()), reply.say());
        // El diálogo por sí solo no mueve dinero.
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void dailyLimitIsCheckedBeforeAskingForTheVoice() {
        // Límite diario de 15,000 pesos: seis envíos aprobados de 2,500 lo agotan.
        f.gateway.addAccount(USER, 5_000_000L); // saldo de sobra para que el tope sea el límite diario
        for (int i = 0; i < 6; i++) {
            PendingOperation op = say("envía 2500 pesos a Juan Pérez").pending();
            assertNotNull(op);
            DialogReply ok = f.engine.confirmWithVoice(session, op.id(), spokenChallenge(op), ownerVoice(), null);
            assertEquals(Outcome.APPROVED, ok.confirmation().outcome());
        }
        DialogReply reply = say("envía 100 pesos a Juan Pérez");
        assertNull(reply.pending());
        assertEquals(DialogState.AWAITING_AMOUNT, reply.state());
        assertTrue(reply.say().contains("límite"), reply.say());
    }

    @Test
    void lockedUserDoesNotGetAChallenge() {
        for (int i = 0; i < 5; i++) {
            PendingOperation op = say("envía 100 pesos a Juan Pérez").pending();
            f.engine.confirmWithVoice(session, op.id(), spokenChallenge(op), impostorVoice(), null);
            say("cancelar");
        }
        DialogReply reply = say("envía 100 pesos a Juan Pérez");
        assertNull(reply.pending());
        assertEquals(DialogState.IDLE, reply.state());
        assertTrue(reply.say().contains("bloqueados"), reply.say());
    }

    @Test
    void transferWithDigitsAndAlias() {
        DialogReply reply = say("mándale 300 pesos a mi mamá");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, reply.state());
        assertEquals(30_000L, reply.pending().amountCentavos());
        assertEquals("María Hernández", reply.pending().recipient().displayName());
    }

    @Test
    void missingSlotsAreAskedOneByOne() {
        DialogReply first = say("quiero hacer una transferencia");
        assertEquals(DialogState.AWAITING_CONTACT, first.state());

        DialogReply second = say("a María");
        assertEquals(DialogState.AWAITING_AMOUNT, second.state());
        assertTrue(second.say().contains("María Hernández"), second.say());

        DialogReply third = say("quinientos");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, third.state());
        assertEquals(50_000L, third.pending().amountCentavos());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void contactOnlyThenAmount() {
        DialogReply first = say("haz una transferencia a Luis");
        assertEquals(DialogState.AWAITING_AMOUNT, first.state());
        DialogReply second = say("cien pesos");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, second.state());
        assertEquals(10_000L, second.pending().amountCentavos());
        assertEquals("Luis Ramírez", second.pending().recipient().displayName());
    }

    @Test
    void ambiguousContactAsksWhichOne() {
        DialogReply first = say("transfiere 100 pesos a Juan");
        assertEquals(DialogState.AWAITING_CONTACT_CHOICE, first.state());
        assertTrue(first.say().contains("Juan Pérez") && first.say().contains("Juan García"), first.say());

        DialogReply stillAmbiguous = say("Juan");
        assertEquals(DialogState.AWAITING_CONTACT_CHOICE, stillAmbiguous.state());

        DialogReply chosen = say("García");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, chosen.state());
        assertEquals("Juan García", chosen.pending().recipient().displayName());
        assertEquals(10_000L, chosen.pending().amountCentavos());
    }

    @Test
    void ambiguousContactCanBeChosenByPosition() {
        say("transfiere 100 pesos a Juan");
        DialogReply chosen = say("el primero");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, chosen.state());
        assertEquals("Juan Pérez", chosen.pending().recipient().displayName());
    }

    @Test
    void unknownContactIsReportedAndAmountIsKept() {
        DialogReply first = say("envíale 50 pesos a Pedro");
        assertEquals(DialogState.AWAITING_CONTACT, first.state());
        assertTrue(first.say().contains("pedro"), first.say());
        assertNull(first.pending());

        DialogReply second = say("Luis");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, second.state());
        assertEquals(5_000L, second.pending().amountCentavos());
        assertEquals("Luis Ramírez", second.pending().recipient().displayName());
    }

    @Test
    void invalidAmountsAreRejected() {
        assertEquals(DialogState.AWAITING_AMOUNT, say("transfiere cero pesos a Luis").state());
        say("cancelar");
        // Más que el máximo por envío.
        assertEquals(DialogState.AWAITING_AMOUNT, say("transfiere 50000 pesos a Luis").state());
        say("cancelar");
        // Más que el saldo no existe aquí porque el máximo es menor; arriba del umbral pide segundo factor.
        DialogReply big = say("transfiere 5000 pesos a Luis");
        assertEquals(DialogState.AWAITING_AMOUNT, big.state());
        assertTrue(big.say().contains("segundo factor"), big.say());
        assertNull(big.pending());
        // Con una cantidad válida continúa.
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, say("mejor 200 pesos").state());
    }

    @Test
    void insufficientFundsIsToldBeforeAskingForVoice() {
        f.gateway.addAccount("pobre", 5_000L);
        f.gateway.addContact("pobre", f.gateway.findContacts(USER, "Luis").get(0), 0L);
        f.verifier.enroll("pobre", java.util.List.of(ownerVoice()));
        DialogSession poor = new DialogSession("s2", "pobre", f.clock.instant());
        DialogReply reply = f.engine.handle(poor, "transfiere 100 pesos a Luis");
        assertEquals(DialogState.AWAITING_AMOUNT, reply.state());
        assertTrue(reply.say().contains("No te alcanza"), reply.say());
    }

    @Test
    void cancelStopsThePendingTransfer() {
        PendingOperation op = say("transfiere 250 pesos a Juan Pérez").pending();
        DialogReply reply = say("cancelar");
        assertEquals(DialogState.IDLE, reply.state());
        assertEquals(Status.CANCELLED, op.status());
        assertEquals(INITIAL_BALANCE, f.balance());
        // Ya cancelada, la voz correcta no la ejecuta.
        DialogReply late = f.engine.confirmWithVoice(session, op.id(), spokenChallenge(op), ownerVoice(), null);
        assertNull(late.confirmation());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void cancelInTheMiddleOfSlotFilling() {
        say("quiero hacer una transferencia");
        assertEquals(DialogState.IDLE, say("mejor no").state());
        assertEquals(DialogState.IDLE, say("cancelar").state());
    }

    @Test
    void whilePendingOtherPhrasesOnlyRemindTheChallenge() {
        PendingOperation op = say("transfiere 250 pesos a Juan Pérez").pending();
        DialogReply reply = say("sí, hazlo ya");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, reply.state());
        assertTrue(reply.say().contains(op.challengePhrase()), reply.say());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void expiredPendingTransferIsForgotten() {
        PendingOperation op = say("transfiere 250 pesos a Juan Pérez").pending();
        f.clock.advance(f.settings.confirmationTtl().plusSeconds(5));
        DialogReply reply = say("cuál es mi saldo");
        assertEquals(DialogState.IDLE, reply.state());
        assertEquals(Status.EXPIRED, op.status());
        assertTrue(reply.say().contains("12,500 pesos"), reply.say());
    }

    // ------------------------------------------------------------------ confirmación por voz

    @Test
    void transferExecutesOnlyAfterVoiceConfirmation() {
        PendingOperation op = say("transfiere 250 pesos a Juan Pérez").pending();

        DialogReply rejected = f.engine.confirmWithVoice(session, op.id(), spokenChallenge(op), impostorVoice(),
                null);
        assertEquals(Outcome.VOICE_MISMATCH, rejected.confirmation().outcome());
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, rejected.state());
        assertEquals(INITIAL_BALANCE, f.balance());

        DialogReply approved = f.engine.confirmWithVoice(session, op.id(), spokenChallenge(op), ownerVoice(), null);
        assertEquals(Outcome.APPROVED, approved.confirmation().outcome());
        assertEquals(DialogState.IDLE, approved.state());
        assertEquals(INITIAL_BALANCE - 25_000L, f.balance());
        assertTrue(approved.say().contains("12,250 pesos"), approved.say());
    }

    @Test
    void sayingCancelInsteadOfTheChallengeCancels() {
        PendingOperation op = say("transfiere 250 pesos a Juan Pérez").pending();
        DialogReply reply = f.engine.confirmWithVoice(session, op.id(), "cancelar", ownerVoice(), null);
        assertEquals(DialogState.IDLE, reply.state());
        assertEquals(Status.CANCELLED, op.status());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void confirmationForADifferentOperationIdIsIgnored() {
        PendingOperation op = say("transfiere 250 pesos a Juan Pérez").pending();
        DialogReply reply = f.engine.confirmWithVoice(session, "otro-id", spokenChallenge(op), ownerVoice(), null);
        assertNull(reply.confirmation());
        assertEquals(Status.PENDING, op.status());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void transferNeedsEnrolledVoice() {
        f.verifier.delete(USER);
        DialogReply reply = say("transfiere 250 pesos a Juan Pérez");
        assertEquals(DialogState.IDLE, reply.state());
        assertNull(reply.pending());
        assertTrue(reply.say().contains("registrar tu voz"), reply.say());
    }

    // ------------------------------------------------------------------ cobrar

    @Test
    void chargeHappyPath() {
        DialogReply readBack = say("quiero cobrar ciento veinte pesos por tacos");
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, readBack.state());
        assertTrue(readBack.say().contains("120 pesos"), readBack.say());
        assertTrue(readBack.say().contains("tacos"), readBack.say());
        assertNull(readBack.charge());

        DialogReply done = say("sí");
        assertEquals(DialogState.IDLE, done.state());
        assertNotNull(done.charge());
        assertEquals(12_000L, done.charge().amountCentavos());
        assertEquals("tacos", done.charge().concept());
        assertEquals(ChargeStatus.PENDING, done.charge().status());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void chargeAsksForMissingAmountAndCanBeDeclined() {
        assertEquals(DialogState.AWAITING_CHARGE_AMOUNT, say("quiero cobrar").state());
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, say("ochenta pesos").state());
        DialogReply declined = say("no");
        assertEquals(DialogState.IDLE, declined.state());
        assertNull(declined.charge());
    }

    // ------------------------------------------------------------------ varios

    @Test
    void helpAndUnknownPhrases() {
        assertTrue(say("ayuda").say().contains("saldo"));
        DialogReply unknown = say("cuéntame un chiste");
        assertEquals(DialogState.IDLE, unknown.state());
        assertTrue(unknown.say().contains("No te entendí"), unknown.say());
        assertEquals(DialogState.IDLE, say("   ").state());
        assertEquals(DialogState.IDLE, say("x".repeat(500)).state());
    }
}
