package mx.vozpagos.dialog;

import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.dialog.AiInterpretationTest.ScriptedInterpreter;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.Pools;
import mx.vozpagos.payments.Tabs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** La libreta de fiado y las cooperachas, dichas en voz alta. */
class SideBooksTest {

    private Fixture f;
    private Tabs tabs;
    private Pools pools;
    private DialogEngine engine;
    private DialogSession session;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        tabs = new Tabs(null, f.clock, f.gateway, f.settings.maxTransferCentavos());
        pools = new Pools(null, f.clock, f.settings.maxTransferCentavos());
        engine = new DialogEngine(f.gateway, f.confirmations, f.settings, new ScriptedInterpreter());
        engine.setBooks(new SideBooks(tabs, pools));
        session = new DialogSession("s1", USER, f.clock.instant());
    }

    private DialogReply say(String text) {
        return engine.handle(session, text);
    }

    @Test
    void aDebtIsWrittenDownAndAddsUp() {
        String first = say("Apúntale 50 pesos a doña Mari por refrescos").say();
        assertTrue(first.contains("doña Mari te debe 50 pesos"), first);
        String second = say("fíale treinta a Mari").say();
        assertTrue(second.contains("ya te debe 80 pesos"), second);
        assertEquals(1, tabs.list(USER).size());
        assertEquals(8_000L, tabs.list(USER).get(0).balanceCentavos());

        say("anota 20 a Luis");
        String list = say("¿quién me debe?").say();
        assertTrue(list.contains("100 pesos entre 2 personas"), list);
        assertTrue(say("cuánto me debe doña Mari").say().contains("80 pesos"));
    }

    @Test
    void somethingThatIsNotMoneyIsNeverWrittenDownAsPesos() {
        String r = say("apúntale dos refrescos a Luis").say();
        assertTrue(r.contains("¿Cuánto le apunto?"), r);
        assertTrue(tabs.list(USER).isEmpty());
    }

    @Test
    void chargingADebtIsAChargeLikeAnyOtherAndPayingItClosesTheTab() {
        say("apúntale 80 pesos a doña Mari");
        DialogReply r = say("cóbrale a doña Mari");
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, r.state());
        assertTrue(r.say().contains("80 pesos"), r.say());
        // Hasta que se confirma no hay cobro.
        assertNull(tabs.list(USER).get(0).pendingChargeId());

        Charge charge = say("sí").charge();
        assertEquals(8_000L, charge.amountCentavos());
        assertEquals("fiado · doña Mari", charge.concept());
        // Sin pagar, la deuda sigue en la libreta.
        assertEquals(8_000L, tabs.list(USER).get(0).balanceCentavos());

        f.gateway.simulateChargePaid(charge.id());
        assertTrue(tabs.list(USER).isEmpty());
        assertTrue(say("quién me debe").say().contains("Nadie te debe"));
    }

    @Test
    void whatWasAddedAfterTheChargeStaysOwed() {
        say("apúntale 80 pesos a Luis");
        say("cóbrale a Luis");
        Charge charge = say("sí").charge();
        say("apúntale 15 pesos a Luis");
        f.gateway.simulateChargePaid(charge.id());
        assertEquals(1_500L, tabs.list(USER).get(0).balanceCentavos());
    }

    @Test
    void cashPaymentClosesTheTabAndAnAmountIsStillAPlainCharge() {
        say("apúntale 40 pesos a Luis");
        // Con monto, es un cobro normal: la libreta no se toca.
        DialogReply plain = say("cobra 25 pesos por una torta");
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, plain.state());
        assertTrue(plain.say().contains("25 pesos"), plain.say());
        say("no");

        assertTrue(say("Luis ya me pagó").say().contains("Cerré la cuenta de Luis"));
        assertTrue(tabs.list(USER).isEmpty());
    }

    @Test
    void aPoolIsOpenedByVoiceWithItsGoal() {
        String r = say("Junta 1,500 pesos para el regalo de Ana").say();
        assertTrue(r.contains("cooperacha"), r);
        assertEquals(1, pools.list(USER).size());
        assertEquals(150_000L, pools.list(USER).get(0).goalCentavos());
        assertEquals("el regalo de Ana", pools.list(USER).get(0).title());
        assertTrue(say("abre una cooperacha para la carne asada").say().contains("¿De cuánto es la meta?"));
        assertEquals(1, pools.list(USER).size());
    }
}
