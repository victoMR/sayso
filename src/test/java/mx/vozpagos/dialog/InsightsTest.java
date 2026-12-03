package mx.vozpagos.dialog;

import static mx.vozpagos.TestSupport.INITIAL_BALANCE;
import static mx.vozpagos.TestSupport.USER;
import static mx.vozpagos.TestSupport.ownerVoice;
import static mx.vozpagos.TestSupport.spokenChallenge;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.dialog.Insights.Insight;
import mx.vozpagos.dialog.Insights.Kind;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.Contact;
import mx.vozpagos.payments.InMemoryPaymentGateway;
import mx.vozpagos.payments.TransferRequest;
import mx.vozpagos.security.ConfirmationResult.Outcome;
import mx.vozpagos.security.FraudShield;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Avisos que se adelantan: qué se avisa, cuándo, y que aceptar una propuesta no salta la voz. */
class InsightsTest {

    private static final String HABIT = "Cada semana le envías 500 pesos a María Hernández y hoy toca. ¿Se los envío?";

    private Fixture f;
    private Insights insights;
    private DialogEngine engine;
    private DialogSession session;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        insights = new Insights(f.gateway, f.clock, f.settings);
        engine = new DialogEngine(f.gateway, f.confirmations, f.settings, List.of(), FraudShield.DISABLED, f.clock,
                insights);
        session = new DialogSession("s1", USER, f.clock.instant());
    }

    private List<Insight> of(Kind kind) {
        return insights.current(USER).stream().filter(i -> i.kind() == kind).toList();
    }

    @Test
    void theGreetingLeadsWithTheWeeklyTransferThatIsDueToday() {
        DialogReply r = engine.start(session);
        assertEquals("Hola. Tu saldo es de 12,500 pesos. " + HABIT, r.say());
        assertEquals(Kind.HABIT_DUE, session.insight().kind());
        assertEquals("Envía 500 pesos a María Hernández", session.insight().offer());
        // Un solo envío a Juan Pérez no es costumbre.
        assertEquals(1, of(Kind.HABIT_DUE).size());
    }

    @Test
    void sayingYesOnlyDictatesTheTransferAndTheVoiceStillDecides() {
        engine.start(session);
        DialogReply r = engine.handle(session, "sí");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, r.state());
        assertEquals(50_000L, r.pending().amountCentavos());
        assertEquals("María Hernández", r.pending().recipient().displayName());
        assertEquals(INITIAL_BALANCE, f.balance());
        DialogReply ok = engine.confirmWithVoice(session, r.pending().id(), spokenChallenge(r.pending()),
                ownerVoice(), null);
        assertEquals(Outcome.APPROVED, ok.confirmation().outcome());
        assertEquals(INITIAL_BALANCE - 50_000L, f.balance());
        // Ya se envió: deja de tocar.
        assertTrue(of(Kind.HABIT_DUE).isEmpty());
    }

    @Test
    void aLongerYesAlsoAcceptsButAPhraseWithItsOwnAmountIsANewOrder() {
        engine.start(session);
        DialogReply r = engine.handle(session, "sí, envíaselos");
        assertEquals(DialogState.AWAITING_VOICE_CONFIRMATION, r.state());
        assertEquals(50_000L, r.pending().amountCentavos());

        DialogSession other = new DialogSession("s3", USER, f.clock.instant());
        engine.start(other);
        DialogReply own = engine.handle(other, "sí, pero envíale 300 pesos a María Hernández");
        assertEquals(30_000L, own.pending().amountCentavos());
    }

    @Test
    void sayingNoDropsTheOfferAndALaterYesMeansNothing() {
        engine.start(session);
        DialogReply r = engine.handle(session, "no, gracias");
        assertEquals("De acuerdo, no lo envío.", r.say());
        assertEquals(DialogState.IDLE, r.state());
        assertEquals(DialogState.IDLE, engine.handle(session, "sí").state());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void theOfferExpiresSoAStrayYesDoesNotStartATransfer() {
        engine.start(session);
        f.clock.advance(Duration.ofMinutes(3));
        DialogReply r = engine.handle(session, "sí");
        assertEquals(DialogState.IDLE, r.state());
        assertNull(r.pending());
    }

    @Test
    void anyOtherPhraseIsHandledNormallyAndForgetsTheOffer() {
        engine.start(session);
        assertTrue(engine.handle(session, "¿cuál es mi saldo?").say().contains("12,500 pesos"));
        assertEquals(DialogState.IDLE, engine.handle(session, "sí").state());
    }

    @Test
    void whenTheBalanceIsShortItSaysHowMuchIsMissingAndOffersNothing() {
        InMemoryPaymentGateway poor = new InMemoryPaymentGateway(f.clock, f.settings);
        poor.addAccount(USER, 20_000L);
        poor.addContact(USER, new Contact("acc-renta", "Renta Depto", List.of()), 0L);
        for (int days : new int[] {90, 60, 30}) {
            poor.addPastTransfer(USER, "acc-renta", 100_000L, f.clock.instant().minus(Duration.ofDays(days)));
        }
        List<Insight> list = new Insights(poor, f.clock, f.settings).current(USER);
        assertEquals(1, list.size());
        assertEquals("Cada mes le envías 1,000 pesos a Renta Depto y hoy toca, pero te faltan 800 pesos.",
                list.get(0).text());
        assertNull(list.get(0).offer());
    }

    @Test
    void aHabitIsOnlyAnnouncedAroundItsDay() {
        f.clock.advance(Duration.ofDays(1));
        assertTrue(of(Kind.HABIT_DUE).get(0).text().contains("y ya tocaba"));
        f.clock.advance(Duration.ofDays(2));
        assertTrue(of(Kind.HABIT_DUE).isEmpty());
        // Antes de que toque tampoco: un día antes sería ruido.
        Fixture early = new Fixture();
        early.gateway.addPastTransfer(USER, "acc-maria-hernandez", 50_000L, early.clock.instant());
        assertTrue(new Insights(early.gateway, early.clock, early.settings).current(USER).isEmpty());
    }

    @Test
    void differentAmountsOrIrregularDatesAreNotAHabit() {
        for (int days : new int[] {30, 20, 10}) {
            f.gateway.addPastTransfer(USER, "acc-luis-ramirez", 10_000L * days,
                    f.clock.instant().minus(Duration.ofDays(days)));
        }
        for (int days : new int[] {40, 12, 6}) {
            f.gateway.addPastTransfer(USER, "acc-juan-garcia", 30_000L, f.clock.instant().minus(Duration.ofDays(days)));
        }
        assertEquals(1, of(Kind.HABIT_DUE).size());
    }

    @Test
    void aPaymentReceivedIsAnnouncedOnceAndOldOnesAreNotNews() {
        Charge before = f.gateway.createCharge(USER, 9_000L, "tortas");
        f.gateway.simulateChargePaid(before.id());
        engine.start(session); // el saludo ya dio el aviso de la costumbre
        assertTrue(engine.nextInsight(session).isEmpty());
        Charge c = f.gateway.createCharge(USER, 15_000L, "tacos");
        assertTrue(engine.nextInsight(session).isEmpty());
        f.gateway.simulateChargePaid(c.id());
        Insight i = engine.nextInsight(session).orElseThrow();
        assertEquals("Te pagaron 150 pesos por tacos.", i.text());
        assertNull(i.offer());
        assertTrue(engine.nextInsight(session).isEmpty());
    }

    @Test
    void aChargeAboutToExpireIsFlaggedOnlyNearTheEnd() {
        f.gateway.createCharge(USER, 9_000L, "");
        assertTrue(of(Kind.CHARGE_EXPIRING).isEmpty());
        f.clock.advance(Duration.ofMinutes(4));
        assertEquals("Tu cobro de 90 pesos está por vencer y no lo han pagado.", of(Kind.CHARGE_EXPIRING).get(0).text());
        f.clock.advance(Duration.ofMinutes(2));
        assertTrue(of(Kind.CHARGE_EXPIRING).isEmpty());
    }

    @Test
    void theDailyLimitIsMentionedWhenLittleIsLeft() {
        assertTrue(of(Kind.DAILY_LIMIT_LOW).isEmpty());
        f.gateway.transfer(new TransferRequest(USER, "acc-luis-ramirez", 1_000_000L, "k1"));
        f.gateway.transfer(new TransferRequest(USER, "acc-luis-ramirez", 240_000L, "k2"));
        assertEquals("Hoy ya casi llegas a tu límite de envíos: te quedan 2,600 pesos.",
                of(Kind.DAILY_LIMIT_LOW).get(0).text());
    }

    @Test
    void anInsightNeverInterruptsAnOperationInProgress() {
        Charge c = f.gateway.createCharge(USER, 15_000L, "tacos");
        f.gateway.simulateChargePaid(c.id());
        engine.handle(session, "transfiere 200 pesos");
        assertFalse(session.state() == DialogState.IDLE);
        assertTrue(engine.nextInsight(session).isEmpty());
        engine.handle(session, "cancelar");
        assertNotNull(engine.nextInsight(session).orElse(null));
    }

    @Test
    void withoutInsightsTheGreetingIsTheUsualOne() {
        DialogSession plain = new DialogSession("s2", USER, f.clock.instant());
        assertTrue(f.engine.start(plain).say().contains("¿Qué quieres hacer?"));
        assertTrue(f.engine.nextInsight(plain).isEmpty());
    }
}
