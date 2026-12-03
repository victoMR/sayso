package mx.vozpagos.payments;

import static mx.vozpagos.TestSupport.INITIAL_BALANCE;
import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import mx.vozpagos.TestSupport.MutableClock;
import mx.vozpagos.config.Settings;
import mx.vozpagos.payments.PaymentException.Code;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InMemoryPaymentGatewayTest {

    private static final String JUAN = "acc-juan-perez";

    private MutableClock clock;
    private InMemoryPaymentGateway gateway;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        gateway = InMemoryPaymentGateway.withDemoData(clock, Settings.defaults());
    }

    @Test
    void transferMovesMoneyBetweenAccounts() {
        long juanBefore = gateway.balanceCentavos(JUAN);
        TransferReceipt receipt = gateway.transfer(new TransferRequest(USER, JUAN, 25_000L, "k1"));
        assertEquals(INITIAL_BALANCE - 25_000L, gateway.balanceCentavos(USER));
        assertEquals(juanBefore + 25_000L, gateway.balanceCentavos(JUAN));
        assertEquals(INITIAL_BALANCE - 25_000L, receipt.balanceAfterCentavos());
        assertEquals("Juan Pérez", receipt.toDisplayName());
    }

    @Test
    void insufficientFundsIsRejectedAndNothingMoves() {
        gateway.transfer(new TransferRequest(USER, JUAN, 900_000L, "k1"));
        long before = gateway.balanceCentavos(USER);
        PaymentException e = assertThrows(PaymentException.class,
                () -> gateway.transfer(new TransferRequest(USER, JUAN, 400_000L, "k2")));
        assertEquals(Code.INSUFFICIENT_FUNDS, e.code());
        assertEquals(before, gateway.balanceCentavos(USER));
    }

    @Test
    void sameIdempotencyKeyDoesNotChargeTwice() {
        TransferRequest request = new TransferRequest(USER, JUAN, 25_000L, "same-key");
        TransferReceipt first = gateway.transfer(request);
        TransferReceipt second = gateway.transfer(request);
        assertEquals(first.transferId(), second.transferId());
        assertEquals(INITIAL_BALANCE - 25_000L, gateway.balanceCentavos(USER));
    }

    @Test
    void sameIdempotencyKeyWithDifferentRequestIsAConflict() {
        gateway.transfer(new TransferRequest(USER, JUAN, 25_000L, "same-key"));
        PaymentException e = assertThrows(PaymentException.class,
                () -> gateway.transfer(new TransferRequest(USER, JUAN, 99_000L, "same-key")));
        assertEquals(Code.IDEMPOTENCY_CONFLICT, e.code());
        assertEquals(INITIAL_BALANCE - 25_000L, gateway.balanceCentavos(USER));
    }

    @Test
    void invalidAmountsAreRejected() {
        assertEquals(Code.INVALID_AMOUNT, assertThrows(PaymentException.class,
                () -> gateway.transfer(new TransferRequest(USER, JUAN, 0L, "k0"))).code());
        assertEquals(Code.INVALID_AMOUNT, assertThrows(PaymentException.class,
                () -> gateway.transfer(new TransferRequest(USER, JUAN, -500L, "k1"))).code());
        assertEquals(Code.LIMIT_EXCEEDED, assertThrows(PaymentException.class,
                () -> gateway.transfer(new TransferRequest(USER, JUAN, 1_000_001L, "k2"))).code());
        assertEquals(INITIAL_BALANCE, gateway.balanceCentavos(USER));
    }

    @Test
    void dailyLimitIsEnforced() {
        gateway.addAccount("rica", 5_000_000L);
        gateway.addContact("rica", new Contact(JUAN, "Juan Pérez", List.of()), 0L);
        gateway.transfer(new TransferRequest("rica", JUAN, 1_000_000L, "d1"));
        PaymentException e = assertThrows(PaymentException.class,
                () -> gateway.transfer(new TransferRequest("rica", JUAN, 600_000L, "d2")));
        assertEquals(Code.LIMIT_EXCEEDED, e.code());
        // Al día siguiente el límite se renueva.
        clock.advance(Duration.ofDays(1));
        gateway.transfer(new TransferRequest("rica", JUAN, 600_000L, "d3"));
        assertEquals(5_000_000L - 1_600_000L, gateway.balanceCentavos("rica"));
    }

    @Test
    void unknownRecipientIsRejected() {
        PaymentException e = assertThrows(PaymentException.class,
                () -> gateway.transfer(new TransferRequest(USER, "acc-desconocida", 1_000L, "k1")));
        assertEquals(Code.UNKNOWN_CONTACT, e.code());
    }

    @Test
    void contactLookupHandlesExactAmbiguousAliasAndMissing() {
        assertEquals(1, gateway.findContacts(USER, "Juan Pérez").size());
        assertEquals(2, gateway.findContacts(USER, "juan").size());
        assertEquals("María Hernández", gateway.findContacts(USER, "mamá").get(0).displayName());
        assertTrue(gateway.findContacts(USER, "Pedro").isEmpty());
        assertTrue(gateway.findContacts(USER, "   ").isEmpty());
    }

    @Test
    void chargeLifecycle() {
        Charge charge = gateway.createCharge(USER, 15_000L, "tacos");
        assertEquals(ChargeStatus.PENDING, gateway.chargeStatus(charge.id()).status());
        assertEquals(INITIAL_BALANCE, gateway.balanceCentavos(USER));

        Charge paid = gateway.simulateChargePaid(charge.id());
        assertEquals(ChargeStatus.PAID, paid.status());
        assertEquals(INITIAL_BALANCE + 15_000L, gateway.balanceCentavos(USER));

        // Pagarlo otra vez no abona dos veces.
        gateway.simulateChargePaid(charge.id());
        assertEquals(INITIAL_BALANCE + 15_000L, gateway.balanceCentavos(USER));
    }

    @Test
    void chargeExpiresAndRejectsInvalidAmounts() {
        Charge charge = gateway.createCharge(USER, 15_000L, null);
        clock.advance(Duration.ofMinutes(6));
        assertEquals(ChargeStatus.EXPIRED, gateway.chargeStatus(charge.id()).status());
        assertEquals(ChargeStatus.EXPIRED, gateway.simulateChargePaid(charge.id()).status());
        assertEquals(INITIAL_BALANCE, gateway.balanceCentavos(USER));
        assertEquals(Code.INVALID_AMOUNT, assertThrows(PaymentException.class,
                () -> gateway.createCharge(USER, 0L, "nada")).code());
    }
}
