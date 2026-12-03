package mx.vozpagos.dialog;

import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.DaySales;
import mx.vozpagos.security.FraudShield;
import mx.vozpagos.text.TextNormalizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Caja que habla: ventas de hoy, cobros sin pagar y corte del día. */
class SalesDeskTest {

    private Fixture f;
    private DialogEngine engine;
    private DialogSession session;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        engine = new DialogEngine(f.gateway, f.confirmations, f.settings, List.of(), FraudShield.DISABLED, f.clock);
        session = new DialogSession("s1", USER, f.clock.instant());
    }

    private DialogReply say(String text) {
        return engine.handle(session, text);
    }

    private Charge charge(long centavos, String concept, boolean paid) {
        Charge c = f.gateway.createCharge(USER, centavos, concept);
        return paid ? f.gateway.simulateChargePaid(c.id()) : c;
    }

    private static Intent intent(String phrase) {
        return IntentParser.parse(TextNormalizer.normalize(phrase));
    }

    @Test
    void rulesUnderstandTheThreeQuestionsWithoutConfusingThemWithACharge() {
        assertEquals(Intent.SALES, intent("¿Cuánto vendí hoy?"));
        assertEquals(Intent.SALES, intent("cuánto llevo"));
        assertEquals(Intent.SALES, intent("¿cuánto he cobrado?"));
        assertEquals(Intent.PENDING_CHARGES, intent("¿Quién no me ha pagado?"));
        assertEquals(Intent.PENDING_CHARGES, intent("cobros pendientes"));
        assertEquals(Intent.CLOSE_DAY, intent("cierra el día"));
        assertEquals(Intent.CLOSE_DAY, intent("hazme el corte de caja"));
        assertEquals(Intent.CHARGE, intent("cobra 150 pesos por tacos"));
        assertEquals(Intent.TRANSFER, intent("págale 200 a Juan"));
    }

    @Test
    void emptyDay() {
        DialogReply r = say("¿Cuánto vendí hoy?");
        assertEquals("Hoy todavía no tienes ventas cobradas. No tienes cobros sin pagar.", r.say());
        assertEquals(0, session.report().sales().salesCount());
    }

    @Test
    void salesOfTheDayCountOnlyPaidCharges() {
        charge(15_000L, "tacos", true);
        charge(15_000L, "Tacos", true);
        charge(4_000L, "refresco", true);
        charge(9_000L, "tortas", false);
        DialogReply r = say("¿Cuánto vendí hoy?");
        assertEquals("Hoy llevas 3 ventas por 340 pesos. Lo que más vendiste: tacos, con 300 pesos. "
                + "Tienes 1 cobro sin pagar por 90 pesos.", r.say());
        DaySales s = session.report().sales();
        assertEquals(34_000L, s.salesCentavos());
        assertEquals(2, s.byConcept().size());
        assertEquals(new DaySales.ConceptTotal("tacos", 2, 30_000L), s.byConcept().get(0));
        assertEquals(DialogState.IDLE, r.state());
    }

    @Test
    void pendingChargesAreListedOldestFirstAndHonestAboutWho() {
        charge(9_000L, "tortas", false);
        f.clock.advance(Duration.ofMinutes(3));
        charge(5_000L, "", false);
        DialogReply r = say("¿Quién no me ha pagado?");
        assertEquals("Tienes 2 cobros sin pagar por 140 pesos: 90 pesos por tortas, de hace 3 minutos; "
                + "50 pesos, de hace un momento. El cobro no dice quién es el cliente, solo el concepto.", r.say());
        assertEquals("PENDING_CHARGES", session.report().kind());
    }

    @Test
    void closingTheDayReadsTotalsByConceptAndWhatWasLeftUnpaid() {
        charge(15_000L, "tacos", true);
        charge(4_000L, "refresco", true);
        charge(9_000L, "tortas", false);
        Charge old = charge(7_000L, "aguas", false);
        f.clock.advance(Duration.ofMinutes(20)); // los cobros vencen a los pocos minutos
        Charge fresh = charge(2_000L, "propina", false);
        assertNotNull(old);
        DialogReply r = say("cierra el día");
        assertTrue(r.say().startsWith("Corte del día: 2 ventas por 190 pesos. Por concepto: tacos, 150 pesos; "
                + "refresco, 40 pesos."), r.say());
        assertTrue(r.say().contains("Queda 1 cobro sin pagar por 20 pesos; no cuenta en el total."), r.say());
        assertTrue(r.say().contains("2 cobros vencieron sin pagarse."), r.say());
        // El corte solo lee: no cancela ni paga nada.
        assertEquals(fresh.status(), f.gateway.chargeStatus(fresh.id()).status());
    }

    @Test
    void yesterdaysSalesDoNotCount() {
        charge(15_000L, "tacos", true);
        f.clock.advance(Duration.ofHours(24));
        assertTrue(say("¿cuánto llevo?").say().startsWith("Hoy todavía no tienes ventas cobradas."));
    }

    @Test
    void askingDoesNotInterruptAChargeInProgress() {
        charge(15_000L, "tacos", true);
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, say("cobra 80 pesos por tortas").state());
        DialogReply r = say("¿cuánto vendí hoy?");
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, r.state());
        assertTrue(r.say().startsWith("Hoy llevas 1 venta por 150 pesos."), r.say());
        assertNotNull(say("sí").charge());
    }

    @Test
    void theReportIsOnlyForItsTurnAndSalesFiguresStayOutOfTheModelContext() {
        charge(15_000L, "tacos", true);
        say("¿cuánto vendí hoy?");
        assertNotNull(session.report());
        assertFalse(String.join("\n", session.history).contains("150 pesos"));
        say("ayuda");
        assertNull(session.report());
    }
}
