package mx.vozpagos.dialog;

import static mx.vozpagos.TestSupport.INITIAL_BALANCE;
import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.dialog.AiInterpretationTest.ScriptedInterpreter;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.PaymentGateway.Split;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Link de cobro por voz y cuenta dividida. */
class LinkAndSplitTest {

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

    @Test
    void sendMeALinkIsAChargeNotATransfer() {
        DialogReply r = say("mándale un link de 300 pesos por clases");
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, r.state());
        assertTrue(r.say().contains("300 pesos"), r.say());
        assertTrue(r.say().contains("link de pago"), r.say());
        assertTrue(r.say().contains("clases"), r.say());

        Charge charge = say("sí").charge();
        assertTrue(charge.link());
        assertEquals(30_000L, charge.amountCentavos());
        assertEquals(INITIAL_BALANCE, f.balance());
    }

    @Test
    void theLinkCanBeAskedAtTheEndOrWhileConfirming() {
        assertTrue(say("cobra 150 pesos por tacos con link").say().contains("link de pago"));
        assertTrue(say("sí").charge().link());

        say("cobra 80 pesos por café");
        DialogReply r = say("mejor por link");
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, r.state());
        assertTrue(r.say().contains("80 pesos") && r.say().contains("link de pago"), r.say());
        assertTrue(say("sí").charge().link());
    }

    @Test
    void aLinkWithoutAmountAsksForIt() {
        DialogReply r = say("genera un link de cobro");
        assertEquals(DialogState.IDLE, r.state());
        assertTrue(r.say().contains("cuánto"), r.say());
    }

    @Test
    void splittingTheBillMakesOneCodeForEachOnesShare() {
        DialogReply r = say("divide 600 pesos entre 3 por la cena");
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, r.state());
        assertTrue(r.say().contains("600 pesos entre 3"), r.say());
        assertTrue(r.say().contains("200 pesos cada quien"), r.say());
        assertTrue(ai.seen.isEmpty(), "dividir lo leen solo las reglas");

        Charge charge = say("sí").charge();
        assertNotNull(charge);
        assertEquals(20_000L, charge.amountCentavos());
        assertEquals(new Split(3, 0), f.gateway.split(charge.id()));

        // Cada persona paga el mismo código.
        f.gateway.simulateChargePaid(charge.id());
        f.gateway.simulateChargePaid(charge.id());
        assertEquals(new Split(3, 2), f.gateway.split(charge.id()));
        f.gateway.simulateChargePaid(charge.id());
        f.gateway.simulateChargePaid(charge.id()); // un cuarto intento no cuenta
        assertEquals(new Split(3, 3), f.gateway.split(charge.id()));
        assertEquals(INITIAL_BALANCE + 60_000L, f.balance());
    }

    @Test
    void anUnevenBillRoundsEachShareUp() {
        say("divide 100 pesos entre tres");
        assertEquals(3_334L, say("sí").charge().amountCentavos());
    }

    @Test
    void aChargeBeingBuiltCanBeSplit() {
        say("cobra 900 pesos por la comida");
        DialogReply r = say("divídelo entre 4");
        assertTrue(r.say().contains("225 pesos cada quien"), r.say());
        assertTrue(r.say().contains("comida"), r.say());
    }

    @Test
    void splitNeedsASensibleNumberOfPeopleAndAnAmount() {
        assertTrue(say("divide 600 pesos entre 1").say().contains("entre 2"));
        assertTrue(say("divide la cuenta entre 3").say().contains("Cuánto es la cuenta"));
        assertNull(f.gateway.split("no-existe"));
        assertFalse(say("cobra 50 pesos").say().contains("cada quien"));
    }
}
