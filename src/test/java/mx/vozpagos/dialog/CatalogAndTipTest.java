package mx.vozpagos.dialog;

import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.dialog.AiInterpretationTest.ScriptedInterpreter;
import mx.vozpagos.payments.BillSplit;
import mx.vozpagos.payments.Catalog;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.PaymentException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Catálogo por voz, carrito dictado y cuenta dividida con propina. */
class CatalogAndTipTest {

    private Fixture f;
    private Catalog catalog;
    private DialogEngine engine;
    private DialogSession session;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        catalog = new Catalog(null, f.settings.maxTransferCentavos());
        engine = new DialogEngine(f.gateway, f.confirmations, f.settings, new ScriptedInterpreter());
        engine.setCatalog(catalog);
        session = new DialogSession("s1", USER, f.clock.instant());
    }

    private DialogReply say(String text) {
        return engine.handle(session, text);
    }

    @Test
    void aProductIsAddedByVoiceKeepingItsAccents() {
        assertTrue(say("Agrega el producto café de olla a 35 pesos").say().contains("café de olla queda en 35 pesos"));
        assertEquals("café de olla", catalog.list(USER).get(0).name());
        assertEquals(3_500L, catalog.list(USER).get(0).priceCentavos());
        // Mismo nombre: cambia el precio, no se duplica.
        say("agrega el producto Café de olla a 40 pesos");
        assertEquals(1, catalog.list(USER).size());
        assertEquals(4_000L, catalog.list(USER).get(0).priceCentavos());
        assertTrue(say("qué productos tengo").say().contains("40 pesos"));
        assertTrue(say("quita el producto café de olla").say().contains("Quité"));
        assertTrue(catalog.list(USER).isEmpty());
    }

    @Test
    void aDictatedCartIsChargedWithCatalogPricesAfterConfirmation() {
        catalog.add(USER, "Café", 3_500L);
        catalog.add(USER, "Café americano", 4_500L);
        catalog.add(USER, "Pan dulce", 1_800L);

        DialogReply r = say("cobra dos cafés, un café americano y 3 panes dulces");
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, r.state());
        // 2×35 + 45 + 3×18 = 169
        assertTrue(r.say().contains("169 pesos"), r.say());
        Charge charge = say("sí").charge();
        assertEquals(16_900L, charge.amountCentavos());
        assertTrue(charge.concept().contains("2 Café"), charge.concept());
    }

    @Test
    void anAmountWithAConceptIsStillAPlainCharge() {
        catalog.add(USER, "Café", 3_500L);
        // «50 pesos por café» es un monto dictado: el catálogo no lo toca.
        assertTrue(say("cobra 50 pesos por café").say().contains("50 pesos"));
        assertEquals(5_000L, say("sí").charge().amountCentavos());
        assertTrue(say("cobra 80 por café").say().contains("80 pesos"));
    }

    @Test
    void aSplitBillCanCarryATipAndSkipWhoAlreadyPaid() {
        DialogReply r = say("divide 400 pesos entre 4 con 10 por ciento de propina contándome por la cena");
        assertTrue(r.say().contains("440 pesos"), r.say());
        assertTrue(r.say().contains("10 por ciento de propina"), r.say());
        assertTrue(r.say().contains("110 pesos cada quien"), r.say());
        assertTrue(r.say().contains("los otros 3"), r.say());
        assertTrue(r.say().contains("cena"), r.say());
        Charge charge = say("sí").charge();
        assertEquals(11_000L, charge.amountCentavos());
        assertEquals(3, f.gateway.split(charge.id()).people());
    }

    @Test
    void aSplitBetweenTwoCountingMeIsASingleCharge() {
        assertTrue(say("divide 300 pesos entre 2 conmigo").say().contains("la otra persona"));
        Charge charge = say("sí").charge();
        assertEquals(15_000L, charge.amountCentavos());
        assertNull(f.gateway.split(charge.id()));
    }

    @Test
    void theSplitWithoutTipReadsAsBefore() {
        String said = say("divide 600 pesos entre 3 por la cena").say();
        assertTrue(said.contains("Vas a dividir 600 pesos entre 3: 200 pesos cada quien"), said);
        assertTrue(said.contains("Todos pagan con el mismo código."), said);
        assertFalse(said.contains("propina"), said);
    }

    @Test
    void unevenSharesGetOneCodePerAmount() {
        // Cuenta de 400 + 10 % = 440 entre 4, contándome. Ana solo paga 50; los otros dos, 130.
        BillSplit.Plan plan = BillSplit.plan(40_000L, 10, 4, true, List.of(13_000L, 5_000L, 13_000L));
        assertEquals(44_000L, plan.totalCentavos());
        assertEquals(4_000L, plan.tipCentavos());
        assertEquals(13_000L, plan.mineCentavos());
        assertEquals(List.of(new BillSplit.Group(13_000L, 2), new BillSplit.Group(5_000L, 1)), plan.groups());

        assertEquals(List.of(11_000L, 11_000L, 11_000L), BillSplit.equalShares(40_000L, 10, 4, true));
        // Nadie puede cobrar más que la cuenta, y si quien cobra no es parte, las partes deben cubrirla.
        assertThrows(PaymentException.class, () -> BillSplit.plan(40_000L, 0, 3, true, List.of(30_000L, 30_000L)));
        assertThrows(PaymentException.class, () -> BillSplit.plan(40_000L, 0, 2, false, List.of(10_000L, 10_000L)));
        assertThrows(PaymentException.class, () -> BillSplit.plan(40_000L, 40, 2, false, null));
    }

    @Test
    void anOrderNeverTrustsPricesOrUnknownProducts() {
        Catalog.Product cafe = catalog.add(USER, "Café", 3_500L);
        assertEquals(7_000L, catalog.order(USER, Map.of(cafe.id(), 2)).totalCentavos());
        assertThrows(PaymentException.class, () -> catalog.order(USER, Map.of("no-existe", 1)));
        assertThrows(PaymentException.class, () -> catalog.order(USER, Map.of(cafe.id(), 500)));
        assertThrows(PaymentException.class, () -> catalog.add(USER, "Oro", 0L));
        assertNull(catalog.accountFor("clave-inventada"));
        assertEquals(USER, catalog.accountFor(catalog.token(USER)));
    }
}
