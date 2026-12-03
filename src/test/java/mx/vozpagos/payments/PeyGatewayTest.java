package mx.vozpagos.payments;

import static mx.vozpagos.TestSupport.INITIAL_BALANCE;
import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import mx.vozpagos.TestSupport.MutableClock;
import mx.vozpagos.config.Settings;
import mx.vozpagos.payments.PaymentException.Code;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Cobros reales con la API de Pey, contra un servidor local que la imita. */
class PeyGatewayTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path tmp;
    private FakePey pey;
    private MutableClock clock;
    private InMemoryPaymentGateway ledger;
    private PeyGateway gateway;

    @BeforeEach
    void setUp() {
        pey = new FakePey();
        clock = new MutableClock();
        ledger = InMemoryPaymentGateway.withDemoData(clock, Settings.defaults(), tmp.resolve("libro.json"));
        gateway = gateway(Duration.ZERO);
    }

    @AfterEach
    void tearDown() {
        pey.close();
    }

    private PeyGateway gateway(Duration pollEvery) {
        return new PeyGateway(ledger, new PeyClient(pey.url(), FakePey.KEY, "", Duration.ofSeconds(5)), clock, 600,
                pollEvery);
    }

    private static JsonNode qrPaid(String qrId, String transactionId, double pesos) throws Exception {
        return JSON.readTree("{\"type\":\"codi.qr.payment_received\",\"codiQrId\":\"" + qrId
                + "\",\"transactionId\":\"" + transactionId + "\",\"amount\":" + pesos + ",\"numRef\":\"1\"}");
    }

    @Test
    void aChargeIsCreatedInPeyAndCarriesTheRealCodiString() {
        Charge charge = gateway.createCharge(USER, 15_050L, "tacos al pastor");

        FakePey.Call call = pey.last();
        assertEquals("POST", call.method());
        assertEquals("/codi/qr", call.path());
        assertEquals("Bearer " + FakePey.KEY, call.authorization());
        assertEquals("150.5", call.body().get("amount").decimalValue().stripTrailingZeros().toPlainString());
        assertTrue(call.body().get("amount").isNumber());
        assertEquals("tacos al pastor", call.body().get("concept").asText());
        assertEquals(600, call.body().get("expiration").asInt());
        assertTrue(call.body().get("numRef").asText().matches("[0-9]{1,7}"));
        assertFalse(call.body().has("bankAccountId"));

        assertEquals("35a13c183a", charge.id());
        assertEquals(ChargeStatus.PENDING, charge.status());
        assertTrue(charge.payload().contains("\"IDC\":\"35a13c183a\""));
        assertFalse(charge.push());
        assertEquals(clock.instant().plusSeconds(600), charge.expiresAt());
        assertEquals(List.of(charge), gateway.charges(USER));
    }

    @Test
    void theWebhookMarksTheChargePaidOnceAndDoesNotTouchTheDemoBalance() throws Exception {
        Charge charge = gateway.createCharge(USER, 15_000L, "tacos");

        Charge paid = gateway.onWebhook(qrPaid(charge.id(), "TX1", 150));
        assertNotNull(paid);
        assertEquals(ChargeStatus.PAID, gateway.chargeStatus(charge.id()).status());
        // El mismo aviso otra vez (Pey reintenta): no cambia nada.
        assertNull(gateway.onWebhook(qrPaid(charge.id(), "TX1", 150)));
        assertEquals(1, gateway.charges(USER).size());
        assertEquals(INITIAL_BALANCE, gateway.balanceCentavos(USER));
    }

    @Test
    void aSecondPaymentOfTheSameCodeCountsAsAnotherSale() throws Exception {
        Charge charge = gateway.createCharge(USER, 15_000L, "tacos");
        gateway.onWebhook(qrPaid(charge.id(), "TX1", 150));

        Charge extra = gateway.onWebhook(qrPaid(charge.id(), "TX2", 150));
        assertNotNull(extra);
        assertEquals(ChargeStatus.PAID, extra.status());
        assertEquals(2, gateway.charges(USER).size());
        assertEquals(30_000L, gateway.charges(USER).stream().mapToLong(Charge::amountCentavos).sum());
    }

    @Test
    void aPaymentThatArrivesAfterTheChargeExpiredHereStillCounts() throws Exception {
        Charge charge = gateway.createCharge(USER, 15_000L, "tacos");
        clock.advance(Duration.ofSeconds(601));
        assertEquals(ChargeStatus.EXPIRED, gateway.chargeStatus(charge.id()).status());

        gateway.onWebhook(qrPaid(charge.id(), "TX1", 150));
        assertEquals(ChargeStatus.PAID, gateway.chargeStatus(charge.id()).status());
    }

    @Test
    void eventsThatAreNotOursAreIgnored() throws Exception {
        gateway.createCharge(USER, 15_000L, "tacos");
        assertNull(gateway.onWebhook(qrPaid("otro-codigo", "TX9", 150)));
        assertNull(gateway.onWebhook(JSON.readTree("{\"type\":\"bank_account.updated\"}")));
        assertEquals(ChargeStatus.PENDING, gateway.charges(USER).get(0).status());
    }

    @Test
    void aPushChargeGoesToThePhoneAndOnlyItsEndingIsKept() throws Exception {
        Charge charge = gateway.createPushCharge(USER, 30_000L, "clases", "5512345678");

        assertEquals("/codi/pn", pey.last().path());
        assertEquals("5512345678", pey.last().body().get("phoneNumber").asText());
        assertEquals(300, pey.last().body().get("amount").asInt());
        assertTrue(charge.push());
        assertEquals("5678", charge.phoneTail());
        assertFalse(java.nio.file.Files.readString(tmp.resolve("libro.json")).contains("5512345678"));

        assertNotNull(gateway.onWebhook(JSON.readTree("{\"type\":\"codi.pn.payment_received\",\"transactionId\":\""
                + charge.id() + "\",\"amount\":300}")));
        assertEquals(ChargeStatus.PAID, gateway.chargeStatus(charge.id()).status());
    }

    @Test
    void withoutAWebhookThePendingChargeIsCheckedInPeyButNotOnEveryLook() {
        PeyGateway polling = gateway(Duration.ofSeconds(5));
        Charge charge = polling.createCharge(USER, 10_000L, "café");

        assertEquals(ChargeStatus.PENDING, polling.chargeStatus(charge.id()).status());
        assertEquals(ChargeStatus.PENDING, polling.chargeStatus(charge.id()).status());
        assertEquals(1, pey.count("/transaction/codi/qr/"));

        pey.qrPayments.add("{\"id\":\"TX7\",\"status\":\"PAID\",\"amount\":100}");
        clock.advance(Duration.ofSeconds(5));
        assertEquals(ChargeStatus.PAID, polling.chargeStatus(charge.id()).status());
        // Ya pagado, no se vuelve a preguntar.
        clock.advance(Duration.ofSeconds(60));
        polling.chargeStatus(charge.id());
        assertEquals(2, pey.count("/transaction/codi/qr/"));
    }

    @Test
    void listingChargesAlsoAsksPeyAboutThePendingOnes() {
        PeyGateway polling = gateway(Duration.ofSeconds(5));
        Charge charge = polling.createCharge(USER, 10_000L, "café");
        pey.qrPayments.add("{\"id\":\"TX8\",\"status\":\"PAID\",\"amount\":100}");

        // El modo mostrador solo lista: sin webhook, así se entera del pago.
        assertTrue(polling.charges(USER).stream()
                .anyMatch(c -> c.id().equals(charge.id()) && c.status() == ChargeStatus.PAID));
        polling.charges(USER);
        assertEquals(1, pey.count("/transaction/codi/qr/"));
        // Con el sondeo apagado, listar no llama a Pey.
        pey.nextQrId = "ff00ee11dd";
        gateway.createCharge(USER, 5_000L, "pan");
        gateway.charges(USER);
        assertEquals(1, pey.count("/transaction/codi/qr/"));
    }

    @Test
    void aPushChargeIsCheckedByItsTransaction() {
        PeyGateway polling = gateway(Duration.ofSeconds(5));
        Charge charge = polling.createPushCharge(USER, 10_000L, "café", "5512345678");
        assertEquals(ChargeStatus.PENDING, polling.chargeStatus(charge.id()).status());
        pey.pushStatus = "PAID";
        clock.advance(Duration.ofSeconds(5));
        assertEquals(ChargeStatus.PAID, polling.chargeStatus(charge.id()).status());
    }

    @Test
    void aRejectedKeyFailsClearlyWithoutLeavingAChargeBehind() {
        pey.failWith = 401;
        PaymentException e = assertThrows(PaymentException.class, () -> gateway.createCharge(USER, 10_000L, "x"));
        assertEquals(Code.GATEWAY_UNAVAILABLE, e.code());
        assertFalse(e.getMessage().contains(FakePey.KEY));
        assertTrue(gateway.charges(USER).isEmpty());
    }

    @Test
    void invalidAmountsNeverReachPey() {
        assertThrows(PaymentException.class, () -> gateway.createCharge(USER, 0L, "x"));
        assertThrows(PaymentException.class, () -> gateway.createPushCharge(USER, 100L, "x", "55123"));
        assertTrue(pey.calls.isEmpty());
    }

    @Test
    void paidChargesSurviveARestart() throws Exception {
        Charge charge = gateway.createCharge(USER, 15_000L, "tacos");
        gateway.onWebhook(qrPaid(charge.id(), "TX1", 150));

        ledger = InMemoryPaymentGateway.withDemoData(clock, Settings.defaults(), tmp.resolve("libro.json"));
        gateway = gateway(Duration.ZERO);
        assertEquals(ChargeStatus.PAID, gateway.chargeStatus(charge.id()).status());
        assertNull(gateway.onWebhook(qrPaid(charge.id(), "TX1", 150)));
    }

    @Test
    void aPaymentLinkNeedsThePublicAddressAndIsPaidByItsWebhook() throws Exception {
        PaymentException e = assertThrows(PaymentException.class,
                () -> gateway.createLinkCharge(USER, 30_000L, "clases"));
        assertTrue(e.getMessage().contains("vozpagos.public-url"));
        assertTrue(pey.calls.isEmpty());

        PeyGateway withUrl = new PeyGateway(ledger, new PeyClient(pey.url(), FakePey.KEY, "", Duration.ofSeconds(5)),
                clock, 600, Duration.ofSeconds(5), "https://demo.example.mx/");
        Charge charge = withUrl.createLinkCharge(USER, 30_000L, "clases");
        assertEquals("/payment-link/create", pey.last().path());
        assertEquals(300, pey.last().body().get("amount").asInt());
        assertEquals("https://demo.example.mx/gracias.html", pey.last().body().get("successUrl").asText());
        assertTrue(charge.link());
        assertEquals("https://app.pey.mx/payment-link/" + charge.id(), charge.linkUrl());
        // Un link no se consulta: solo el aviso lo paga.
        withUrl.chargeStatus(charge.id());
        assertEquals(0, pey.count("/transaction/"));

        String event = "{\"type\":\"payment_link.status_updated\",\"paymentLinkId\":\"" + charge.id()
                + "\",\"status\":\"%s\",\"remainingAmount\":0,\"transactions\":[]}";
        assertNull(withUrl.onWebhook(JSON.readTree(event.formatted("PROCESSING"))));
        assertEquals(ChargeStatus.PENDING, withUrl.chargeStatus(charge.id()).status());
        assertNotNull(withUrl.onWebhook(JSON.readTree(event.formatted("PAID"))));
        assertEquals(ChargeStatus.PAID, withUrl.chargeStatus(charge.id()).status());
        assertNull(withUrl.onWebhook(JSON.readTree(event.formatted("PAID"))));
    }

    @Test
    void aSplitBillCountsEachPaymentOfTheSameCode() throws Exception {
        PeyGateway polling = gateway(Duration.ofSeconds(5));
        Charge charge = polling.createCharge(USER, 20_000L, "cena");
        polling.registerSplit(charge.id(), 3);
        assertEquals(new PaymentGateway.Split(3, 0), polling.split(charge.id()));

        polling.onWebhook(qrPaid(charge.id(), "TX1", 200));
        assertEquals(new PaymentGateway.Split(3, 1), polling.split(charge.id()));
        // Ya hay un pago, pero faltan dos: se sigue consultando a Pey.
        pey.qrPayments.add("{\"id\":\"TX1\",\"status\":\"PAID\",\"amount\":200}");
        pey.qrPayments.add("{\"id\":\"TX2\",\"status\":\"PAID\",\"amount\":200}");
        polling.chargeStatus(charge.id());
        assertEquals(new PaymentGateway.Split(3, 2), polling.split(charge.id()));
        polling.onWebhook(qrPaid(charge.id(), "TX3", 200));
        assertEquals(new PaymentGateway.Split(3, 3), polling.split(charge.id()));
        assertEquals(60_000L, polling.charges(USER).stream().mapToLong(Charge::amountCentavos).sum());
        // Completa: ya no se consulta más.
        long before = pey.count("/transaction/");
        clock.advance(Duration.ofSeconds(30));
        polling.chargeStatus(charge.id());
        assertEquals(before, pey.count("/transaction/"));
    }

    @Test
    void sendingStaysInTheDemoLedger() {
        assertEquals(INITIAL_BALANCE, gateway.balanceCentavos(USER));
        assertEquals(1, gateway.findContacts(USER, "Luis Ramírez").size());
        assertTrue(pey.calls.isEmpty());
    }
}
