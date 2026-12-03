package mx.vozpagos.payments;

import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.payments.RecurringCharges.Frequency;
import mx.vozpagos.payments.RecurringCharges.Recurring;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** La agenda de cobros recurrentes sobrevive a un reinicio. */
class RecurringChargesStoreTest {

    @TempDir
    Path dir;
    private Path file;
    private Fixture f;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        file = dir.resolve("agenda").resolve("cobros-recurrentes.json");
    }

    private RecurringCharges open() {
        return new RecurringCharges(f.gateway, f.clock, file);
    }

    @Test
    void theFirstStartHasNothingToRestoreAndWritesNothingUntilThereIsSomething() {
        RecurringCharges store = open();
        assertFalse(store.restored());
        assertFalse(Files.exists(file));
        store.create(USER, 30_000L, "clases", Frequency.WEEKLY, store.today(), null);
        assertTrue(Files.exists(file));
    }

    @Test
    void whatWasScheduledIsStillThereAfterARestart() {
        RecurringCharges store = open();
        Recurring classes = store.create(USER, 30_000L, "clases de inglés", Frequency.WEEKLY, store.today(), null);
        store.create(USER, 100_000L, null, Frequency.MONTHLY, store.today().plusDays(5), null);

        RecurringCharges again = open();
        assertTrue(again.restored());
        List<Recurring> list = again.list(USER);
        assertEquals(store.list(USER), list);
        assertEquals("clases de inglés", list.get(0).concept());
        assertNull(list.get(1).concept());
        // Los identificadores no se repiten después de recargar.
        Recurring fresh = again.create(USER, 5_000L, "agua", Frequency.DAILY, again.today(), null);
        assertFalse(list.stream().anyMatch(r -> r.id().equals(fresh.id())));
        assertTrue(again.find(USER, classes.id()).isPresent());
    }

    @Test
    void removingAndPaymentsAreSavedToo() {
        RecurringCharges store = open();
        Recurring gone = store.create(USER, 30_000L, "clases", Frequency.WEEKLY, store.today(), null);
        Recurring rent = store.create(USER, 100_000L, "renta", Frequency.MONTHLY, store.today(), null);
        store.remove(USER, gone.id());
        Charge charge = f.gateway.createCharge(USER, 100_000L, "renta");
        store.attach(USER, rent.id(), charge.id());
        f.gateway.simulateChargePaid(charge.id());
        store.list(USER); // al consultar se entera del pago y pasa al siguiente periodo

        List<Recurring> list = open().list(USER);
        assertEquals(1, list.size());
        assertEquals(store.today().plusMonths(1), list.get(0).nextDue());
        assertNull(list.get(0).openChargeId());
    }

    @Test
    void aChargeTheGatewayNoLongerKnowsMakesThePeriodDueAgain() {
        RecurringCharges store = open();
        Recurring r = store.create(USER, 30_000L, "clases", Frequency.WEEKLY, store.today(), null);
        store.attach(USER, r.id(), f.gateway.createCharge(USER, 30_000L, "clases").id());

        // Reinicio: la pasarela de demostración empieza sin cobros.
        Fixture restarted = new Fixture();
        RecurringCharges again = new RecurringCharges(restarted.gateway, restarted.clock, file);
        Recurring back = again.list(USER).get(0);
        assertNull(back.openChargeId());
        assertTrue(back.dueOn(again.today()));
    }

    @Test
    void anUnreadableFileIsSetAsideInsteadOfOverwritten() throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{ esto no es una agenda");
        RecurringCharges store = open();
        assertFalse(store.restored());
        assertTrue(store.list(USER).isEmpty());
        assertTrue(Files.exists(file.resolveSibling("cobros-recurrentes.json.ilegible")));
        store.create(USER, 30_000L, "clases", Frequency.WEEKLY, store.today(), null);
        assertEquals(1, open().list(USER).size());
    }

    @Test
    void withoutAFileNothingIsWritten() throws IOException {
        RecurringCharges memory = new RecurringCharges(f.gateway, f.clock);
        memory.create(USER, 30_000L, "clases", Frequency.WEEKLY, memory.today(), null);
        f.clock.advance(Duration.ofDays(1));
        assertEquals(1, memory.list(USER).size());
        try (var files = Files.list(dir)) {
            assertEquals(0, files.count());
        }
    }
}
