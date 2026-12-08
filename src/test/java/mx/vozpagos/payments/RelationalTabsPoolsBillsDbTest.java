package mx.vozpagos.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DbTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;

/** Fiado, cooperachas y cuentas divididas como tablas: filas, llaves foráneas y restricciones. */
class RelationalTabsPoolsBillsDbTest {

    private static final String ACCOUNT = "cuenta-1";
    private static final long MAX = 1_000_000L;

    @TempDir
    Path tmp;
    private Db db;
    private Fixture f;

    @BeforeEach
    void setUp() {
        db = DbTestSupport.fresh();
        f = new Fixture();
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    private Tabs tabs() {
        return new Tabs(null, f.clock, f.gateway, MAX, db);
    }

    private Charge charge(String id, long amount) {
        return new Charge(id, ACCOUNT, amount, "fiado", ChargeStatus.PENDING, "payload", f.clock.instant(),
                f.clock.instant().plus(Duration.ofMinutes(10)));
    }

    // ------------------------------------------------------------------ fiado

    @Test
    void elFiadoSobreviveAlReinicioConSuCobroPendienteYSuLink() {
        Tabs tabs = tabs();
        Tabs.Tab mari = tabs.add(ACCOUNT, "Doña Mari", 5_000L);
        tabs.add(ACCOUNT, "Doña Mari", 2_500L);
        tabs.attach(ACCOUNT, mari.id(), charge("c-1", 7_500L));
        // El cobro pendiente quedó en su fila (al leer, la libreta lo contrasta con la pasarela, que no conoce c-1).
        assertThat(db.jdbc().queryForMap("SELECT pending_charge_id, pending_centavos FROM tabs"))
                .containsEntry("pending_charge_id", "c-1").containsEntry("pending_centavos", 7_500L);
        String token = tabs.share(ACCOUNT, mari.id()).shareToken();

        Tabs again = tabs();
        assertThat(again.get(ACCOUNT, mari.id()).balanceCentavos()).isEqualTo(7_500L);
        assertThat(again.shared(token).accountId()).isEqualTo(ACCOUNT);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM tabs", Integer.class)).isEqualTo(1);
    }

    @Test
    void saldarUnaCuentaBorraSuFila() {
        Tabs tabs = tabs();
        Tabs.Tab mari = tabs.add(ACCOUNT, "Doña Mari", 5_000L);

        tabs.pay(ACCOUNT, mari.id(), 5_000L);

        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM tabs", Integer.class)).isZero();
    }

    @Test
    void laBaseNoAdmiteSaldosNegativosNiCobrosMayoresALaDeuda() {
        tabs().add(ACCOUNT, "Doña Mari", 5_000L);

        assertThatThrownBy(() -> db.jdbc().update("UPDATE tabs SET balance_centavos = 0"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> db.jdbc().update("UPDATE tabs SET pending_centavos = 9000"))
                .isInstanceOf(DataAccessException.class);
    }

    // ------------------------------------------------------------------ cooperachas

    @Test
    void unaCooperachaConSusAportacionesSobreviveAlReinicio() {
        Pools pools = new Pools(null, f.clock, MAX, db);
        Pools.Pool pool = pools.create(ACCOUNT, "Regalo de Ana", 150_000L);
        pools.attach(pool.token(), "g-1", "Beto", 20_000L, "con cariño");
        pools.attach(pool.token(), "g-2", "Carla", 10_000L);

        Pools.Pool again = new Pools(null, f.clock, MAX, db).find(pool.token());
        assertThat(again.title()).isEqualTo("Regalo de Ana");
        assertThat(again.gifts()).extracting(Pools.Gift::name, Pools.Gift::note)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Beto", "con cariño"),
                        org.assertj.core.groups.Tuple.tuple("Carla", ""));
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM pool_gifts", Integer.class)).isEqualTo(2);
    }

    @Test
    void cerrarUnaCooperachaBorraTambienSusAportaciones() {
        Pools pools = new Pools(null, f.clock, MAX, db);
        Pools.Pool pool = pools.create(ACCOUNT, "Fiesta", 80_000L);
        pools.attach(pool.token(), "g-1", "Beto", 20_000L);

        assertThat(pools.close(ACCOUNT, pool.token())).isTrue();

        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM pools", Integer.class)).isZero();
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM pool_gifts", Integer.class)).isZero();
    }

    @Test
    void unaAportacionSinCooperachaNoPuedeExistir() {
        assertThatThrownBy(() -> db.jdbc().update("INSERT INTO pool_gifts (pool_token, charge_id, ordinal, name, "
                + "amount_centavos, paid, note) VALUES ('no-existe', 'x', 0, 'a', 100, FALSE, '')"))
                .isInstanceOf(DataAccessException.class);
    }

    // ------------------------------------------------------------------ cuentas divididas

    @Test
    void unaCuentaDivididaConSusPartesYCobrosSobreviveAlReinicio() {
        Bills bills = new Bills(null, f.clock, db);
        BillSplit.Plan plan = BillSplit.plan(40_000L, 10, 4, true, List.of(13_000L, 5_000L, 13_000L));
        Bills.Bill bill = bills.create(ACCOUNT, "Cena", plan, List.of(13_000L, 5_000L, 13_000L),
                List.of("Ana", "", "Carla"));
        bills.attach(bill.token(), 0, "c-1");
        bills.attach(bill.token(), 0, "c-2");

        Bills.Bill again = new Bills(null, f.clock, db).find(bill.token());
        assertThat(again.concept()).isEqualTo("Cena");
        assertThat(again.parts()).extracting(Bills.Part::name).containsExactly("Ana", "Persona 2", "Carla");
        assertThat(again.parts().get(0).chargeIds()).containsExactly("c-1", "c-2");
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM bill_parts", Integer.class)).isEqualTo(3);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM bill_part_charges", Integer.class)).isEqualTo(2);
    }

    @Test
    void unCobroNoPuedeColgarDeUnaParteQueNoExiste() {
        assertThatThrownBy(() -> db.jdbc().update(
                "INSERT INTO bill_part_charges (token, part_idx, seq, charge_id) VALUES ('x', 9, 0, 'c')"))
                .isInstanceOf(DataAccessException.class);
    }

    // ------------------------------------------------------------------ importación

    @Test
    void losArchivosDeAntesSePasanATablasUnaSolaVezYQuedanIntactos() throws Exception {
        Path fiado = tmp.resolve("fiado.json");
        Path coop = tmp.resolve("cooperachas.json");
        Path cuentas = tmp.resolve("cuentas.json");
        Tabs.Tab mari = new Tabs(fiado, f.clock, f.gateway, MAX).add(ACCOUNT, "Doña Mari", 5_000L);
        Pools.Pool pool = new Pools(coop, f.clock, MAX).create(ACCOUNT, "Regalo", 50_000L);
        new Pools(coop, f.clock, MAX).attach(pool.token(), "g-1", "Beto", 10_000L);
        Bills legacyBills = new Bills(cuentas, f.clock);
        Bills.Bill bill = legacyBills.create(ACCOUNT, "Cena", BillSplit.plan(20_000L, 0, 2, false, List.of()),
                List.of(10_000L, 10_000L), List.of("Ana", "Beto"));
        String before = Files.readString(fiado) + Files.readString(coop) + Files.readString(cuentas);

        assertThat(new Tabs(fiado, f.clock, f.gateway, MAX, db).get(ACCOUNT, mari.id()).balanceCentavos())
                .isEqualTo(5_000L);
        assertThat(new Pools(coop, f.clock, MAX, db).find(pool.token()).gifts()).hasSize(1);
        assertThat(new Bills(cuentas, f.clock, db).find(bill.token()).parts()).hasSize(2);

        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM tabs", Integer.class)).isEqualTo(1);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM pool_gifts", Integer.class)).isEqualTo(1);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM bill_parts", Integer.class)).isEqualTo(2);
        assertThat(Files.readString(fiado) + Files.readString(coop) + Files.readString(cuentas)).isEqualTo(before);
    }
}
