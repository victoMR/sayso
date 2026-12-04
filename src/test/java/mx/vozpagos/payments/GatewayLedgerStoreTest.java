package mx.vozpagos.payments;

import static mx.vozpagos.TestSupport.INITIAL_BALANCE;
import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import mx.vozpagos.TestSupport.MutableClock;
import mx.vozpagos.config.Settings;
import mx.vozpagos.payments.RecurringCharges.Frequency;
import mx.vozpagos.storage.DurableFiles;
import mx.vozpagos.storage.StorageTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** El libro de la pasarela de demostración (saldos, cobros, historial) sobrevive a un reinicio. */
class GatewayLedgerStoreTest {

    @TempDir
    Path dir;
    private Path file;
    private final MutableClock clock = new MutableClock();
    private final Settings settings = Settings.defaults();

    @BeforeEach
    void setUp() {
        file = dir.resolve("agenda").resolve("libro-demo.json");
    }

    private InMemoryPaymentGateway open() {
        return InMemoryPaymentGateway.withDemoData(clock, settings, file);
    }

    @Test
    void aSaveThatFailsKeepsTheOperationAndShowsUpAsAStorageFailure() throws IOException {
        StorageTestSupport.forgetFailures();
        InMemoryPaymentGateway gateway = open();
        // La carpeta del libro se vuelve un archivo: el siguiente guardado ya no puede escribirse.
        Files.delete(file);
        Files.delete(file.getParent());
        Files.writeString(file.getParent(), "estorbo");

        Charge charge = gateway.createCharge(USER, 15_000L, "tacos");

        // El cobro vale (está en memoria) y la falla queda a la vista para la revisión de salud.
        assertEquals(charge, gateway.chargeStatus(charge.id()));
        assertTrue(DurableFiles.failures().stream().anyMatch(f -> f.file().equals("libro-demo.json")));

        // Cuando el disco vuelve, el siguiente guardado escribe todo y la falla se borra sola.
        Files.delete(file.getParent());
        gateway.createCharge(USER, 9_000L, "tortas");
        assertTrue(Files.exists(file));
        assertTrue(DurableFiles.failures().stream().noneMatch(f -> f.file().equals("libro-demo.json")));
        assertEquals(charge, open().chargeStatus(charge.id()));
    }

    @Test
    void theFirstStartSeedsTheDemoAndLaterStartsKeepWhatHappened() {
        InMemoryPaymentGateway first = open();
        assertFalse(first.restored());
        assertTrue(Files.exists(file));
        assertEquals(INITIAL_BALANCE, first.balanceCentavos(USER));
        int seeded = first.recentTransfers(USER, 100).size();

        TransferReceipt sent = first.transfer(new TransferRequest(USER, "acc-luis-ramirez", 20_000L, "k1"));
        Charge paid = first.simulateChargePaid(first.createCharge(USER, 15_000L, "tacos").id());
        Charge waiting = first.createCharge(USER, 9_000L, "tortas");

        InMemoryPaymentGateway again = open();
        assertTrue(again.restored());
        assertEquals(INITIAL_BALANCE - 20_000L + 15_000L, again.balanceCentavos(USER));
        List<TransferReceipt> history = again.recentTransfers(USER, 100);
        assertEquals(seeded + 1, history.size()); // el historial de ejemplo no se vuelve a sembrar
        assertEquals(sent, history.get(0));
        assertEquals(first.contacts(USER), again.contacts(USER));
        assertEquals(paid, again.chargeStatus(paid.id()));
        assertEquals(waiting, again.chargeStatus(waiting.id()));
        assertEquals(2, again.charges(USER).size());
    }

    @Test
    void theDailyLimitAndIdempotencyAlsoSurvive() {
        InMemoryPaymentGateway first = open();
        TransferRequest big = new TransferRequest(USER, "acc-luis-ramirez", 1_000_000L, "k1");
        TransferReceipt receipt = first.transfer(big);

        InMemoryPaymentGateway again = open();
        assertEquals(settings.dailyLimitCentavos() - 1_000_000L, again.remainingDailyCentavos(USER));
        // Repetir la misma orden tras el reinicio no vuelve a mover dinero.
        assertEquals(receipt, again.transfer(big));
        assertEquals(INITIAL_BALANCE - 1_000_000L, again.balanceCentavos(USER));
        assertThrows(PaymentException.class,
                () -> again.transfer(new TransferRequest(USER, "acc-luis-ramirez", 600_000L, "k2")));
    }

    @Test
    void aChargeLeftWaitingExpiresByTheClockEvenAcrossARestart() {
        Charge waiting = open().createCharge(USER, 9_000L, "tortas");
        clock.advance(Duration.ofMinutes(10));
        InMemoryPaymentGateway again = open();
        assertEquals(ChargeStatus.EXPIRED, again.chargeStatus(waiting.id()).status());
        assertEquals(ChargeStatus.EXPIRED, open().chargeStatus(waiting.id()).status());
    }

    @Test
    void aRecurringChargePaidBeforeTheRestartMovesToItsNextPeriodAfterIt() {
        Path agenda = dir.resolve("agenda").resolve("cobros-recurrentes.json");
        InMemoryPaymentGateway first = open();
        RecurringCharges recurring = new RecurringCharges(first, clock, agenda);
        var rent = recurring.create(USER, 100_000L, "renta", Frequency.MONTHLY, recurring.today(), null);
        Charge charge = first.createCharge(USER, 100_000L, "renta");
        recurring.attach(USER, rent.id(), charge.id());
        first.simulateChargePaid(charge.id()); // se paga y el servidor se reinicia antes de que nadie consulte

        RecurringCharges after = new RecurringCharges(open(), clock, agenda);
        assertEquals(after.today().plusMonths(1), after.list(USER).get(0).nextDue());
    }

    @Test
    void anUnreadableLedgerIsSetAsideAndTheDemoStartsFresh() throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{ \"balances\": { \"demo\": -5 } }");
        InMemoryPaymentGateway gateway = open();
        assertFalse(gateway.restored());
        assertEquals(INITIAL_BALANCE, gateway.balanceCentavos(USER));
        assertTrue(Files.exists(file.resolveSibling("libro-demo.json.ilegible")));
        assertTrue(open().restored());
    }

    @Test
    void withoutAFileNothingIsWritten() throws IOException {
        InMemoryPaymentGateway memory = InMemoryPaymentGateway.withDemoData(clock, settings, null);
        memory.createCharge(USER, 9_000L, "tortas");
        try (var files = Files.list(dir)) {
            assertEquals(0, files.count());
        }
    }
}
