package mx.vozpagos.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DbTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;

/** Vendedores, sellos, efectivo y cobros recurrentes como tablas. */
class RelationalSmallStoresDbTest {

    private static final String ACCOUNT = "cuenta-1";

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

    @Test
    void losVendedoresSobrevivenConClaveUnica() {
        Sellers sellers = new Sellers(null, db);
        Sellers.Seller marta = sellers.add(ACCOUNT, "Marta");
        sellers.add(ACCOUNT, "Luis");

        Sellers again = new Sellers(null, db);
        assertThat(again.list(ACCOUNT)).extracting(Sellers.Seller::name).containsExactly("Marta", "Luis");
        assertThat(again.byKey(marta.key()).seller().id()).isEqualTo(marta.id());
        assertThatThrownBy(() -> db.jdbc().update("UPDATE sellers SET screen_key = 'x'"))
                .isInstanceOf(DataAccessException.class);
        assertThat(sellers.remove(ACCOUNT, marta.id())).isTrue();
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM sellers", Integer.class)).isEqualTo(1);
    }

    @Test
    void laTarjetaDeSellosSobreviveYLaBaseCuidaLosLimites() {
        Loyalty loyalty = new Loyalty(null, f.clock, db);
        loyalty.setProgram(ACCOUNT, 5, "Un café gratis");
        Loyalty.Card card = loyalty.create(ACCOUNT);
        loyalty.stamp(ACCOUNT, card.token());
        loyalty.stamp(ACCOUNT, card.token());

        Loyalty again = new Loyalty(null, f.clock, db);
        assertThat(again.program(ACCOUNT).goal()).isEqualTo(5);
        assertThat(again.find(ACCOUNT, card.token()).stamps()).isEqualTo(2);
        assertThatThrownBy(() -> db.jdbc().update("UPDATE loyalty_cards SET stamps = -1"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> db.jdbc().update("UPDATE loyalty_programs SET goal = 99"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void lasVentasEnEfectivoSonFilasConSusLineas() {
        CashSales cash = new CashSales(null, f.clock, db);
        CashSales.Sale sale = cash.add(ACCOUNT, 7_000L, "cafés", Map.of("p1", 2));
        cash.add(ACCOUNT, 1_500L, "suelto", Map.of());

        CashSales again = new CashSales(null, f.clock, db);
        assertThat(again.total(ACCOUNT, f.clock.instant().atZone(DaySales.MEXICO).toLocalDate()).count()).isEqualTo(2);
        assertThat(db.jdbc().queryForObject("SELECT quantity FROM cash_sale_lines WHERE sale_id = ?", Integer.class,
                sale.id())).isEqualTo(2);
        assertThat(cash.remove(ACCOUNT, sale.id())).isNotNull();
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM cash_sale_lines", Integer.class)).isZero();
        assertThatThrownBy(() -> db.jdbc().update("UPDATE cash_sales SET amount_centavos = 0"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void losCobrosRecurrentesSobrevivenConSuSecuenciaYFrecuenciaValida() {
        RecurringCharges recurring = new RecurringCharges(f.gateway, f.clock, null, db);
        LocalDate day = recurring.today();
        recurring.create(ACCOUNT, 30_000L, "clases", RecurringCharges.Frequency.WEEKLY, day, null);
        recurring.create(ACCOUNT, 10_000L, "renta", RecurringCharges.Frequency.MONTHLY, day.plusDays(3), null);

        RecurringCharges again = new RecurringCharges(f.gateway, f.clock, null, db);
        assertThat(again.restored()).isTrue();
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM recurring_charges", Integer.class)).isEqualTo(2);
        assertThat(again.create(ACCOUNT, 5_000L, "otro", RecurringCharges.Frequency.DAILY, day, null).id())
                .isEqualTo("rec-3");
        assertThatThrownBy(() -> db.jdbc().update("UPDATE recurring_charges SET frequency = 'CADA_RATO'"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void losArchivosDeAntesSePasanATablasUnaSolaVez() throws Exception {
        Path sellersFile = tmp.resolve("vendedores.json");
        Path cashFile = tmp.resolve("efectivo.json");
        Path recurringFile = tmp.resolve("cobros.json");
        Sellers.Seller marta = new Sellers(sellersFile).add(ACCOUNT, "Marta");
        new CashSales(cashFile, f.clock).add(ACCOUNT, 7_000L, "cafés", Map.of("p1", 2));
        RecurringCharges legacy = new RecurringCharges(f.gateway, f.clock, recurringFile);
        legacy.create(ACCOUNT, 30_000L, "clases", RecurringCharges.Frequency.WEEKLY, legacy.today(), null);
        String before = Files.readString(sellersFile) + Files.readString(cashFile) + Files.readString(recurringFile);

        assertThat(new Sellers(sellersFile, db).byKey(marta.key())).isNotNull();
        assertThat(new CashSales(cashFile, f.clock, db).total(ACCOUNT,
                f.clock.instant().atZone(DaySales.MEXICO).toLocalDate()).count()).isEqualTo(1);
        assertThat(new RecurringCharges(f.gateway, f.clock, recurringFile, db).restored()).isTrue();

        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM sellers", Integer.class)).isEqualTo(1);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM cash_sale_lines", Integer.class)).isEqualTo(1);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM recurring_charges", Integer.class)).isEqualTo(1);
        assertThat(Files.readString(sellersFile) + Files.readString(cashFile) + Files.readString(recurringFile))
                .isEqualTo(before);
    }
}
