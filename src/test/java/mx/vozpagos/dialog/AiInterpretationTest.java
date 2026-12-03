package mx.vozpagos.dialog;

import static mx.vozpagos.TestSupport.INITIAL_BALANCE;
import static mx.vozpagos.TestSupport.USER;
import static mx.vozpagos.TestSupport.ownerVoice;
import static mx.vozpagos.TestSupport.spokenChallenge;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.security.ConfirmationResult.Outcome;
import mx.vozpagos.security.PendingOperation;
import mx.vozpagos.security.PendingOperation.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** El motor con un intérprete «IA» simulado: la IA propone, las reglas deciden, la voz autoriza. */
class AiInterpretationTest {

    /** Intérprete de guion: a cada frase le corresponde una interpretación fija. */
    static final class ScriptedInterpreter implements IntentInterpreter {
        final Map<String, Interpretation> script = new HashMap<>();
        final List<Context> seen = new ArrayList<>();
        boolean explode;

        ScriptedInterpreter on(String utterance, Interpretation i) {
            script.put(utterance, i);
            return this;
        }

        @Override
        public Optional<Interpretation> interpret(Context context) {
            seen.add(context);
            if (explode) {
                throw new IllegalStateException("sin red");
            }
            return Optional.ofNullable(script.get(context.utterance()));
        }

        @Override
        public String name() {
            return "claude";
        }
    }

    private Fixture f;
    private ScriptedInterpreter ai;
    private DialogEngine engine;
    private DialogSession session;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        ai = new ScriptedInterpreter();
        engine = new DialogEngine(f.gateway, f.confirmations, f.settings, ai);
        session = new DialogSession("s1", USER, f.clock.instant());
    }

    private DialogReply say(String text) {
        return engine.handle(session, text);
    }

    private static Interpretation transfer(String contact, Long amount, boolean repeat) {
        return new Interpretation(Intent.TRANSFER, contact, amount, repeat, null);
    }

    @Test
    void sameAsLastTimeTakesTheAmountFromHistoryNotFromTheModel() {
        ai.on("pásale lo mismo que la otra vez a mi mamá", transfer("María Hernández", null, true));
        DialogReply r = say("pásale lo mismo que la otra vez a mi mamá");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, r.state());
        assertEquals(50_000L, r.pending().amountCentavos());
        assertEquals("María Hernández", r.pending().recipient().displayName());
        assertTrue(r.say().startsWith("La última vez le enviaste 500 pesos."), r.say());
        assertEquals("claude", session.understoodBy());
    }

    @Test
    void repeatTheLastTransferWithoutNamingAnyone() {
        ai.on("repite el último envío", transfer(null, null, true));
        DialogReply r = say("repite el último envío");
        assertEquals("María Hernández", r.pending().recipient().displayName());
        assertEquals(50_000L, r.pending().amountCentavos());
    }

    @Test
    void sameAsLastTimeWithNoHistoryAsksForTheAmount() {
        ai.on("lo mismo que la otra vez a Luis", transfer("Luis Ramírez", null, true));
        DialogReply r = say("lo mismo que la otra vez a Luis");
        assertEquals(DialogState.AWAITING_AMOUNT, r.state());
        assertTrue(r.say().contains("No encontré envíos anteriores a Luis Ramírez"), r.say());
    }

    @Test
    void correctionDuringVoiceConfirmationReplacesTheChallenge() {
        ai.on("mándale 200 a Juan Pérez", transfer("Juan Pérez", 20_000L, false))
                .on("mejor que sean 300", new Interpretation(Intent.CORRECT, null, 30_000L, false, null));
        PendingOperation first = say("mándale 200 a Juan Pérez").pending();
        assertNotNull(first);

        DialogReply r = say("mejor que sean 300");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, r.state());
        assertTrue(r.say().startsWith("Cambié el envío."), r.say());
        assertEquals(30_000L, r.pending().amountCentavos());
        assertEquals("Juan Pérez", r.pending().recipient().displayName());
        assertNotEquals(first.id(), r.pending().id());
        assertEquals(Status.CANCELLED, first.status());

        // El reto viejo ya no sirve; el nuevo sí, y solo con la voz del titular.
        DialogReply ok = engine.confirmWithVoice(session, r.pending().id(), spokenChallenge(r.pending()),
                ownerVoice(), null);
        assertEquals(Outcome.APPROVED, ok.confirmation().outcome());
        assertEquals(INITIAL_BALANCE - 30_000L, f.balance());
    }

    @Test
    void theModelCannotSkipLimits() {
        ai.on("manda 50 mil a mi mamá", transfer("María Hernández", 5_000_000L, false));
        DialogReply r = say("manda 50 mil a mi mamá");
        assertNull(r.pending());
        assertEquals(DialogState.AWAITING_AMOUNT, r.state());
        assertTrue(r.say().contains("El máximo por envío"), r.say());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void theModelCannotInventAContact() {
        ai.on("mándale 100 a Pedro", transfer("Pedro Páramo", 10_000L, false));
        DialogReply r = say("mándale 100 a Pedro");
        assertNull(r.pending());
        assertTrue(r.say().contains("No encontré a Pedro Páramo"), r.say());
    }

    @Test
    void ambiguousNameStillAsksWhichOneAndTheAnswerIsUnderstood() {
        ai.on("mándale 100 a Juan", transfer("Juan", 10_000L, false))
                .on("al de la García", new Interpretation(Intent.CORRECT, "Juan García", null, false, null));
        assertEquals(DialogState.AWAITING_CONTACT_CHOICE, say("mándale 100 a Juan").state());
        DialogReply r = say("al de la García");
        assertEquals("Juan García", r.pending().recipient().displayName());
        assertEquals(10_000L, r.pending().amountCentavos());
    }

    @Test
    void chargeWithConceptAndConfirmation() {
        ai.on("cóbrale 150 de los tacos", new Interpretation(Intent.CHARGE, null, 15_000L, false, "tacos"))
                .on("ándale", new Interpretation(Intent.CONFIRM, null, null, false, null));
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, say("cóbrale 150 de los tacos").state());
        DialogReply r = say("ándale");
        assertNotNull(r.charge());
        assertEquals("tacos", r.charge().concept());
    }

    @Test
    void cancelNeverWaitsForTheModel() {
        ai.on("mándale 200 a Juan Pérez", transfer("Juan Pérez", 20_000L, false));
        PendingOperation op = say("mándale 200 a Juan Pérez").pending();
        int calls = ai.seen.size();
        DialogReply r = say("cancelar");
        assertEquals(calls, ai.seen.size());
        assertEquals(Status.CANCELLED, op.status());
        assertTrue(r.say().contains("No se movió dinero"));
    }

    @Test
    void whenTheModelFailsTheRulesTakeOver() {
        ai.explode = true;
        DialogReply r = say("Transfiere 200 pesos a Juan Pérez");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, r.state());
        assertEquals(20_000L, r.pending().amountCentavos());
        assertEquals("reglas", session.understoodBy());
    }

    @Test
    void theModelNeverSeesBalancesOrChallengeCodes() {
        say("¿cuál es mi saldo?");
        ai.on("mándale 200 a Juan Pérez", transfer("Juan Pérez", 20_000L, false));
        PendingOperation op = say("mándale 200 a Juan Pérez").pending();
        say("¿y cuánto me queda?");
        IntentInterpreter.Context last = ai.seen.get(ai.seen.size() - 1);
        String everything = String.join("\n", last.conversation()) + "\n" + last.inProgress();
        assertFalse(everything.contains("12,500"), everything);
        assertFalse(everything.contains(op.challenge()), everything);
        assertFalse(everything.contains(String.join(" ", op.challenge().split(""))), everything);
    }
}
