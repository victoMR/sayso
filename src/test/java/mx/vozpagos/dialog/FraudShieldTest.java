package mx.vozpagos.dialog;

import static mx.vozpagos.TestSupport.INITIAL_BALANCE;
import static mx.vozpagos.TestSupport.USER;
import static mx.vozpagos.TestSupport.ownerVoice;
import static mx.vozpagos.TestSupport.spokenChallenge;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.security.ConfirmationResult.Outcome;
import mx.vozpagos.security.FraudShield;
import mx.vozpagos.security.FraudShield.Pressure;
import mx.vozpagos.text.TextNormalizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Escudo anti-fraude: pausa los envíos inusuales antes de pedir la voz. */
class FraudShieldTest {

    private Fixture f;
    private DialogEngine engine;
    private DialogSession session;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        engine = engineWith(List.of());
        session = new DialogSession("s1", USER, f.clock.instant());
    }

    private DialogEngine engineWith(List<IntentInterpreter> interpreters) {
        return new DialogEngine(f.gateway, f.confirmations, f.settings, interpreters,
                new FraudShield(f.clock, f.audit, FraudShield.Policy.defaults()));
    }

    private DialogReply say(String text) {
        return engine.handle(session, text);
    }

    private long shieldEvents(String outcome) {
        return f.audit.recent().stream()
                .filter(e -> e.type().equals("FRAUD_SHIELD") && e.outcome().equals(outcome)).count();
    }

    @Test
    void detectsPressureInWhatThePersonSays() {
        assertEquals(Pressure.URGENCY, FraudShield.pressureIn(TextNormalizer.normalize("rápido, es urgente")));
        assertEquals(Pressure.THIRD_PARTY,
                FraudShield.pressureIn(TextNormalizer.normalize("me hablaron del banco para una cuenta segura")));
        assertEquals(Pressure.THIRD_PARTY,
                FraudShield.pressureIn(TextNormalizer.normalize("mi hijo me lo está pidiendo por mensaje")));
        assertEquals(Pressure.NONE, FraudShield.pressureIn(TextNormalizer.normalize("transfiere 200 a Juan")));
    }

    @Test
    void ordinaryTransfersAreNotInterrupted() {
        // Contacto conocido y monto habitual.
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, say("Transfiere 250 pesos a Juan Pérez").state());
        say("cancelar");
        // Contacto nuevo con monto alto, pero sin ninguna otra señal: una sola señal no basta.
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, say("Transfiere 2000 pesos a Luis Ramírez").state());
        say("cancelar");
        // Prisa con un monto chico.
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, say("rápido, transfiere 100 pesos a Luis Ramírez").state());
        assertEquals(0, shieldEvents("PAUSED"));
    }

    @Test
    void newContactHighAmountAndHurryPausesBeforeAskingForTheVoice() {
        DialogReply r = say("rápido, es urgente, transfiere 2000 pesos a Luis Ramírez");
        assertEquals(DialogState.AWAITING_RISK_CONFIRMATION, r.state());
        assertNull(r.pending());
        assertTrue(r.say().contains("es la primera vez que le envías y es un monto alto"), r.say());
        assertTrue(r.say().contains("mencionaste que es urgente"), r.say());
        assertEquals(List.of("es la primera vez que le envías y es un monto alto", "mencionaste que es urgente"),
                session.riskWarning().reasons());
        assertEquals(1, shieldEvents("PAUSED"));
    }

    @Test
    void sayingYesContinuesToTheVoiceChallengeAndTheVoiceStillDecides() {
        say("rápido, es urgente, transfiere 2000 pesos a Luis Ramírez");
        DialogReply r = say("sí, continuar");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, r.state());
        assertNotNull(r.pending());
        assertNull(session.riskWarning());
        assertEquals(1, shieldEvents("CONTINUED"));
        DialogReply ok = engine.confirmWithVoice(session, r.pending().id(), spokenChallenge(r.pending()),
                ownerVoice(), null);
        assertEquals(Outcome.APPROVED, ok.confirmation().outcome());
        assertEquals(INITIAL_BALANCE - 200_000L, f.balance());
    }

    @Test
    void sayingNoCancelsWithoutMovingMoney() {
        say("rápido, es urgente, transfiere 2000 pesos a Luis Ramírez");
        DialogReply r = say("mejor no");
        assertEquals(DialogState.IDLE, r.state());
        assertTrue(r.say().contains("No se movió dinero"), r.say());
        assertEquals(INITIAL_BALANCE, f.balance());
        assertEquals(1, shieldEvents("STOPPED"));
    }

    @Test
    void anythingElseRepeatsTheQuestion() {
        say("rápido, es urgente, transfiere 2000 pesos a Luis Ramírez");
        DialogReply r = say("este... no sé");
        assertEquals(DialogState.AWAITING_RISK_CONFIRMATION, r.state());
        assertTrue(r.say().contains("¿Quieres continuar?"), r.say());
    }

    @Test
    void admittingSomeoneAsksForItStopsTheTransferEvenWithAYes() {
        say("rápido, es urgente, transfiere 2000 pesos a Luis Ramírez");
        DialogReply r = say("sí, es que me hablaron del banco");
        assertEquals(DialogState.IDLE, r.state());
        assertTrue(r.say().contains("Ningún banco"), r.say());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void thirdPartyAloneIsEnoughToPause() {
        DialogReply r = say("me hablaron del banco, transfiere 600 pesos a Juan Pérez");
        assertEquals(DialogState.AWAITING_RISK_CONFIRMATION, r.state());
        assertTrue(r.say().contains("alguien más te lo está pidiendo"), r.say());
    }

    @Test
    void muchMoreThanUsualAtNightPauses() {
        f.clock.advance(Duration.ofHours(14)); // 12:00 → 02:00 en México
        DialogReply r = say("transfiere 2000 pesos a mamá");
        assertEquals(DialogState.AWAITING_RISK_CONFIRMATION, r.state());
        assertTrue(r.say().contains("es mucho más de lo que le sueles enviar"), r.say());
        assertTrue(r.say().contains("es de madrugada"), r.say());
    }

    @Test
    void pressureSaidEarlierInTheConversationStillCounts() {
        assertEquals(DialogState.AWAITING_AMOUNT, say("es urgente, mándale dinero a Luis Ramírez").state());
        assertEquals(DialogState.AWAITING_RISK_CONFIRMATION, say("dos mil pesos").state());
    }

    @Test
    void theModelCanAddSuspicionButSayingYesThroughItStillNeedsTheVoice() {
        IntentInterpreter ai = new IntentInterpreter() {
            @Override
            public Optional<Interpretation> interpret(Context c) {
                return switch (c.utterance()) {
                    case "un señor me marcó y dice que le deposite 1500 a Luis" -> Optional.of(new Interpretation(
                            Intent.TRANSFER, "Luis Ramírez", 150_000L, false, null, Pressure.THIRD_PARTY));
                    case "va, dale" -> Optional.of(new Interpretation(Intent.CONFIRM, null, null, false, null));
                    default -> Optional.empty();
                };
            }

            @Override
            public String name() {
                return "groq";
            }
        };
        engine = engineWith(List.of(ai));
        assertEquals(DialogState.AWAITING_RISK_CONFIRMATION,
                say("un señor me marcó y dice que le deposite 1500 a Luis").state());
        DialogReply r = say("va, dale");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, r.state());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void theModelCannotRemoveSuspicionFoundByTheRules() {
        IntentInterpreter naive = new IntentInterpreter() {
            @Override
            public Optional<Interpretation> interpret(Context c) {
                return Optional.of(new Interpretation(Intent.TRANSFER, "Luis Ramírez", 200_000L, false, null,
                        Pressure.NONE));
            }

            @Override
            public String name() {
                return "groq";
            }
        };
        engine = engineWith(List.of(naive));
        assertEquals(DialogState.AWAITING_RISK_CONFIRMATION,
                say("me hablaron del banco, pásale 2000 a Luis").state());
    }

    @Test
    void changingTheAmountAfterTheWarningIsEvaluatedAgain() {
        say("rápido, es urgente, transfiere 2000 pesos a Luis Ramírez");
        DialogReply yes = say("sí, continuar");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, yes.state());
        say("cancelar");
        // Una operación nueva empieza sin el permiso anterior.
        assertEquals(DialogState.AWAITING_RISK_CONFIRMATION,
                say("es urgente, transfiere 2500 pesos a Luis Ramírez").state());
    }
}
