package mx.vozpagos.payments;

import static mx.vozpagos.TestSupport.USER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import mx.vozpagos.TestSupport.MutableClock;
import mx.vozpagos.config.Settings;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DbTestSupport;
import mx.vozpagos.storage.DurableFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** El libro (cobros, pagos externos y datos de práctica) guardado en la base de datos. */
class JdbcLedgerStoreTest {

    @TempDir
    Path dir;

    private final MutableClock clock = new MutableClock();
    private final Settings settings = Settings.defaults();
    private Db db;

    @BeforeEach
    void abre() {
        db = DbTestSupport.fresh();
    }

    @AfterEach
    void cierra() {
        db.close();
    }

    /** Un «arranque»: pasarela nueva sobre la misma base. */
    private InMemoryPaymentGateway arranca() {
        return InMemoryPaymentGateway.withDemoData(clock, settings, db, null);
    }

    @Test
    void unCobroYSuEstadoSobrevivenAlReinicio() {
        InMemoryPaymentGateway first = arranca();
        assertThat(first.restored()).isFalse();
        Charge charge = first.createCharge(USER, 15_000L, "tacos");
        first.simulateChargePaid(charge.id());

        InMemoryPaymentGateway second = arranca();

        assertThat(second.restored()).isTrue();
        Charge restored = second.chargeStatus(charge.id());
        assertThat(restored.status()).isEqualTo(ChargeStatus.PAID);
        assertThat(restored.amountCentavos()).isEqualTo(15_000L);
        assertThat(restored.concept()).isEqualTo("tacos");
        assertThat(restored.payload()).isEqualTo(charge.payload());
        assertThat(restored.expiresAt()).isEqualTo(charge.expiresAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
    }

    @Test
    void lasRestriccionesDeLaTablaImpidenUnMontoNegativoOUnEstadoInventado() {
        InMemoryPaymentGateway gateway = arranca();
        Charge charge = gateway.createCharge(USER, 5_000L, "agua");

        assertThatThrownBy(() -> db.jdbc().update("UPDATE ledger_charges SET amount_centavos = -1 WHERE id = ?", charge.id()))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> db.jdbc().update("UPDATE ledger_charges SET status = 'REGALADO' WHERE id = ?", charge.id()))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    void unPagoExternoNoSeAnotaDosVeces() {
        InMemoryPaymentGateway first = arranca();
        first.recordExternalCharge(USER, "pey-cobro-1", 7_000L, "tortas", "000201...", clock.instant().plusSeconds(600));
        assertThat(first.settleExternal("pey-cobro-1", "tx-1", 7_000L).result())
                .isEqualTo(InMemoryPaymentGateway.Settlement.PAID);

        InMemoryPaymentGateway second = arranca();

        // Pey repite el aviso tras un reinicio: no se vuelve a anotar.
        assertThat(second.settleExternal("pey-cobro-1", "tx-1", 7_000L).result())
                .isEqualTo(InMemoryPaymentGateway.Settlement.DUPLICATE);
        assertThat(second.chargeStatus("pey-cobro-1").status()).isEqualTo(ChargeStatus.PAID);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM ledger_external_payments", Integer.class)).isEqualTo(1);
    }

    @Test
    void laCuentaDivididaConservaEntreCuantasPersonas() {
        InMemoryPaymentGateway first = arranca();
        Charge charge = first.createCharge(USER, 60_000L, "cena");
        first.registerSplit(charge.id(), 3);

        InMemoryPaymentGateway second = arranca();

        assertThat(second.split(charge.id()).people()).isEqualTo(3);
        assertThat(db.jdbc().queryForObject("SELECT split_parts FROM ledger_charges WHERE id = ?", Integer.class, charge.id()))
                .isEqualTo(3);
    }

    @Test
    void losDatosDePracticaTambienSobreviven() {
        InMemoryPaymentGateway first = arranca();
        long before = first.balanceCentavos(USER);
        Contact juan = first.findContacts(USER, "Juan Pérez").get(0);
        first.transfer(new TransferRequest(USER, juan.id(), 10_000L, "clave-1"));

        InMemoryPaymentGateway second = arranca();

        assertThat(second.balanceCentavos(USER)).isEqualTo(before - 10_000L);
        assertThat(second.recentTransfers(USER, 10)).isNotEmpty();
    }

    @Test
    void soloSeMandaLoQueCambio() {
        InMemoryPaymentGateway gateway = arranca();
        Charge a = gateway.createCharge(USER, 1_000L, "a");
        gateway.createCharge(USER, 2_000L, "b");
        // Se cambia una fila por debajo, sin que el almacén lo sepa: si el siguiente guardado reescribiera
        // todos los cobros, esto se pisaría.
        db.jdbc().update("UPDATE ledger_charges SET concept = 'tocado' WHERE id = ?", a.id());

        gateway.createCharge(USER, 3_000L, "c");

        assertThat(db.jdbc().queryForObject("SELECT concept FROM ledger_charges WHERE id = ?", String.class, a.id()))
                .isEqualTo("tocado");
    }

    @Test
    void elLibroDeArchivoSeImportaUnaSolaVez() throws Exception {
        Path file = dir.resolve("libro-demo.json");
        InMemoryPaymentGateway legacy = InMemoryPaymentGateway.withDemoData(clock, settings, file);
        Charge charge = legacy.createCharge(USER, 12_300L, "viejo");
        legacy.simulateChargePaid(charge.id());
        String before = Files.readString(file);

        InMemoryPaymentGateway migrated = InMemoryPaymentGateway.withDemoData(clock, settings, db, file);
        assertThat(migrated.restored()).isTrue();
        assertThat(migrated.chargeStatus(charge.id()).status()).isEqualTo(ChargeStatus.PAID);

        InMemoryPaymentGateway again = InMemoryPaymentGateway.withDemoData(clock, settings, db, file);
        assertThat(again.chargeStatus(charge.id()).status()).isEqualTo(ChargeStatus.PAID);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM ledger_charges", Integer.class)).isEqualTo(1);
        assertThat(Files.readString(file)).isEqualTo(before);
    }

    @Test
    void siLaBaseFallaElCobroSigueEnMemoriaYLaFallaSeVeEnLaSalud() {
        DurableFiles.storeSaved("ledger");
        InMemoryPaymentGateway gateway = arranca();
        db.close();

        Charge charge = gateway.createCharge(USER, 15_000L, "tacos");

        assertThat(gateway.chargeStatus(charge.id())).isEqualTo(charge);
        assertThat(DurableFiles.failures()).anyMatch(f -> f.file().equals("mariadb-ledger"));
        DurableFiles.storeSaved("ledger");
    }
}
