package mx.vozpagos.dialog;

import static mx.vozpagos.TestSupport.INITIAL_BALANCE;
import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.dialog.Insights.Insight;
import mx.vozpagos.dialog.Insights.Kind;
import mx.vozpagos.payments.RecurringCharges;
import mx.vozpagos.payments.RecurringCharges.Frequency;
import mx.vozpagos.payments.RecurringCharges.Recurring;
import mx.vozpagos.security.FraudShield;
import mx.vozpagos.text.TextNormalizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Cobros recurrentes: programar, avisar el día que toca, generar, pasar al siguiente periodo y quitar. */
class RecurringChargesTest {

    private Fixture f;
    private RecurringCharges recurring;
    private Insights insights;
    private DialogEngine engine;
    private DialogSession session;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        recurring = new RecurringCharges(f.gateway, f.clock);
        insights = new Insights(f.gateway, f.clock, f.settings, recurring);
        engine = new DialogEngine(f.gateway, f.confirmations, f.settings, List.of(), FraudShield.DISABLED, f.clock,
                insights, recurring);
        session = new DialogSession("s1", USER, f.clock.instant());
    }

    private DialogReply say(String text) {
        return engine.handle(session, text);
    }

    private static Intent intent(String phrase) {
        return IntentParser.parse(TextNormalizer.normalize(phrase));
    }

    private List<Insight> due() {
        return insights.current(USER).stream().filter(i -> i.kind() == Kind.RECURRING_DUE).toList();
    }

    private Recurring only() {
        List<Recurring> list = recurring.list(USER);
        assertEquals(1, list.size());
        return list.get(0);
    }

    @Test
    void frequenciesAreReadWithOrWithoutAccentsAndStrippedFromThePhrase() {
        assertEquals(Frequency.WEEKLY, Frequency.in("cobra 200 pesos cada semana por clases"));
        assertEquals(Frequency.WEEKLY, Frequency.in("un cobro semanal"));
        assertEquals(Frequency.MONTHLY, Frequency.in("cobra 1000 al mes por renta"));
        assertEquals(Frequency.BIWEEKLY, Frequency.in("cada 15 días"));
        assertEquals(Frequency.DAILY, Frequency.in("cada dia"));
        assertNull(Frequency.in("cobra 150 pesos por tacos"));
        assertNull(Frequency.in("semanalidad"));
        assertEquals("cobra 80 pesos por comida", Frequency.strip("cobra 80 pesos cada 15 dias por comida"));
    }

    @Test
    void rulesTellTheRecurringCommandsApart() {
        assertEquals(Intent.RECURRING_LIST, intent("¿qué cobros recurrentes tengo?"));
        assertEquals(Intent.RECURRING_LIST, intent("mis cobros programados"));
        assertEquals(Intent.RECURRING_CANCEL, intent("cancela el cobro semanal de clases"));
        assertEquals(Intent.RECURRING_CANCEL, intent("quita el cobro recurrente de renta"));
        assertEquals(Intent.RECURRING_CANCEL, intent("ya no quiero el cobro recurrente de inglés, quítalo"));
        assertEquals(Intent.RECURRING_RUN, intent("genera el cobro recurrente de clases de guitarra"));
        assertEquals(Intent.CHARGE, intent("programa un cobro recurrente de 200 pesos cada semana por clases"));
        assertEquals(Intent.CHARGE, intent("cobra 200 pesos cada semana por clases"));
        assertEquals(Intent.CANCEL, intent("cancelar"));
        assertEquals(Intent.PENDING_CHARGES, intent("cobros pendientes"));
    }

    @Test
    void schedulingReadsItBackGeneratesTheFirstChargeAndWaitsForPayment() {
        DialogReply ask = say("cobra 300 pesos cada semana por clases de guitarra");
        assertEquals("Vas a programar un cobro de 300 pesos cada semana por concepto de clases de guitarra. "
                + "El primero se genera ahora. ¿Es correcto?", ask.say());
        assertTrue(recurring.list(USER).isEmpty());
        DialogReply done = say("sí");
        assertTrue(done.say().startsWith("Listo. Programé el cobro de 300 pesos cada semana por clases de guitarra "
                + "y generé el primero."), done.say());
        assertEquals(30_000L, done.charge().amountCentavos());
        Recurring r = only();
        assertEquals(done.charge().id(), r.openChargeId());
        assertEquals(Frequency.WEEKLY, r.frequency());
        // Mientras ese cobro siga sin pagar no hay nada que avisar.
        assertTrue(due().isEmpty());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void sayingNoSchedulesNothing() {
        say("cobra 300 pesos cada semana por clases");
        assertEquals(DialogState.IDLE, say("no").state());
        assertTrue(recurring.list(USER).isEmpty());
    }

    @Test
    void onceThePeriodIsPaidTheNextOneIsDueAWeekLaterAndYesGeneratesIt() {
        say("cobra 300 pesos cada semana por clases de guitarra");
        f.gateway.simulateChargePaid(say("sí").charge().id());
        LocalDate today = recurring.today();
        assertEquals(today.plusWeeks(1), only().nextDue());
        assertTrue(due().isEmpty());

        f.clock.advance(Duration.ofDays(7));
        assertEquals("Hoy toca cobrar 300 pesos por clases de guitarra, como cada semana. ¿Genero el cobro?",
                due().get(0).text());
        // La sesión nueva recibe el aviso; «sí» genera el cobro sin volver a preguntar.
        DialogSession later = new DialogSession("s2", USER, f.clock.instant());
        Insight i = engine.nextInsight(later).orElse(null);
        while (i != null && i.kind() != Kind.RECURRING_DUE) {
            i = engine.nextInsight(later).orElse(null);
        }
        assertNotNull(i);
        DialogReply r = engine.handle(later, "sí");
        assertEquals("Listo. Generé el cobro de 300 pesos cada semana por clases de guitarra. Muestra el código a "
                + "quien te va a pagar.", r.say());
        assertEquals(r.charge().id(), only().openChargeId());
        assertTrue(due().isEmpty());
    }

    @Test
    void decliningTheReminderGeneratesNothing() {
        recurring.create(USER, 30_000L, "clases", Frequency.WEEKLY, recurring.today(), null);
        Insight i = engine.nextInsight(session).orElse(null);
        while (i != null && i.kind() != Kind.RECURRING_DUE) {
            i = engine.nextInsight(session).orElse(null);
        }
        assertNotNull(i);
        assertEquals("De acuerdo, no genero el cobro.", say("no").say());
        assertTrue(f.gateway.charges(USER).isEmpty());
    }

    @Test
    void anUnpaidChargeThatExpiresMakesItDueAgain() {
        say("cobra 300 pesos cada semana por clases");
        say("sí");
        f.clock.advance(Duration.ofMinutes(10)); // el cobro venció sin pagarse
        assertEquals(1, due().size());
        assertNull(only().openChargeId());
        assertEquals(recurring.today(), only().nextDue());
    }

    @Test
    void lateIsSaidAsLateAndSkippedPeriodsDoNotPileUp() {
        recurring.create(USER, 100_000L, "renta", Frequency.MONTHLY, recurring.today().minusDays(40), null);
        assertTrue(due().get(0).text().startsWith("Ya tocaba cobrar 1,000 pesos por renta, como cada mes."));
        DialogReply r = say("genera el cobro recurrente de renta");
        f.gateway.simulateChargePaid(r.charge().id());
        assertTrue(only().nextDue().isAfter(recurring.today()));
        assertTrue(only().nextDue().isBefore(recurring.today().plusDays(32)));
    }

    @Test
    void listingSaysWhenEachOneIsDue() {
        assertTrue(say("¿qué cobros recurrentes tengo?").say().startsWith("No tienes cobros recurrentes."));
        recurring.create(USER, 30_000L, "clases de guitarra", Frequency.WEEKLY, recurring.today(), null);
        recurring.create(USER, 100_000L, "renta", Frequency.MONTHLY, LocalDate.of(2026, 2, 1), null);
        DialogReply r = say("¿qué cobros recurrentes tengo?");
        assertEquals("Tienes 2 cobros recurrentes: 300 pesos cada semana por clases de guitarra, toca hoy; "
                + "1,000 pesos cada mes por renta, toca el 1 de febrero.", r.say());
        assertEquals(2, session.recurringList().size());
        assertEquals(DialogState.IDLE, r.state());
    }

    @Test
    void removingNeedsToKnowWhichOneAndDoesNotCancelWhatIsInProgress() {
        recurring.create(USER, 30_000L, "clases de guitarra", Frequency.WEEKLY, recurring.today(), null);
        recurring.create(USER, 100_000L, "renta", Frequency.MONTHLY, recurring.today(), null);
        assertTrue(say("quita el cobro recurrente").say().startsWith("¿Cuál de ellos?"));
        assertTrue(say("quita el cobro recurrente de luz").say().startsWith("No encontré ese cobro recurrente."));
        assertEquals(2, recurring.list(USER).size());

        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, say("cobra 80 pesos por tortas").state());
        DialogReply r = say("cancela el cobro mensual de renta");
        assertTrue(r.say().startsWith("Listo, quité el cobro recurrente de 1,000 pesos cada mes por renta."), r.say());
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, r.state());
        assertEquals("clases de guitarra", only().concept());
    }

    @Test
    void generatingOneThatIsNotDueYetOrAlreadyOpenDoesNotDuplicateIt() {
        recurring.create(USER, 100_000L, "renta", Frequency.MONTHLY, recurring.today().plusDays(5), null);
        DialogReply early = say("genera el cobro recurrente de renta");
        assertNull(early.charge());
        assertTrue(early.say().contains("Todavía no lo genero."), early.say());

        recurring.create(USER, 30_000L, "clases", Frequency.WEEKLY, recurring.today(), null);
        DialogReply first = say("genera el cobro recurrente de clases");
        DialogReply again = say("genera el cobro recurrente de clases");
        assertEquals(first.charge().id(), again.charge().id());
        assertEquals(1, f.gateway.charges(USER).size());
    }

    @Test
    void theFrequencyCanBeAddedWhileTheChargeIsBeingConfirmedAndAVagueRequestAsksForIt() {
        assertTrue(say("programa un cobro recurrente de 200 pesos por clases").say().startsWith("¿Cada cuánto?"));
        assertEquals(DialogState.IDLE, session.state());
        say("cobra 200 pesos por clases");
        DialogReply r = say("que sea cada quincena");
        assertEquals("Vas a programar un cobro de 200 pesos cada quincena por concepto de clases. "
                + "El primero se genera ahora. ¿Es correcto?", r.say());
        say("sí");
        assertEquals(Frequency.BIWEEKLY, only().frequency());
    }

    @Test
    void aOneTimeChargeStaysAOneTimeCharge() {
        say("cobra 150 pesos por tacos");
        assertNotNull(say("sí").charge());
        assertTrue(recurring.list(USER).isEmpty());
    }
}
