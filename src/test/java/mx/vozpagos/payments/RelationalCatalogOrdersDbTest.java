package mx.vozpagos.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DbTestSupport;
import mx.vozpagos.storage.DurableFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;

/** Catálogo y pedidos como tablas: filas propias, restricciones y el paso desde el documento de antes. */
class RelationalCatalogOrdersDbTest {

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

    private Charge charge(String id, long amount) {
        return new Charge(id, ACCOUNT, amount, "pedido", ChargeStatus.PENDING, "payload", f.clock.instant(),
                f.clock.instant().plus(Duration.ofMinutes(10)));
    }

    private Orders orders(Catalog catalog) {
        return new Orders(null, f.clock, f.gateway, catalog, new Loyalty(null, f.clock), db);
    }

    @Test
    void cadaProductoEsUnaFilaYSobreviveAlReinicio() {
        Catalog catalog = new Catalog(null, MAX, db);
        Catalog.Product coffee = catalog.add(ACCOUNT, "Café", 3_500L);
        catalog.add(ACCOUNT, "Pan dulce", 1_800L);
        catalog.setStock(ACCOUNT, coffee.id(), 12);
        String token = catalog.token(ACCOUNT);

        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM products", Integer.class)).isEqualTo(2);
        Catalog again = new Catalog(null, MAX, db);
        assertThat(again.restored()).isTrue();
        assertThat(again.list(ACCOUNT)).extracting(Catalog.Product::name, Catalog.Product::stock)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Café", 12),
                        org.assertj.core.groups.Tuple.tuple("Pan dulce", null));
        assertThat(again.accountFor(token)).isEqualTo(ACCOUNT);
    }

    @Test
    void soloSeEscribeLaFilaQueCambio() {
        Catalog catalog = new Catalog(null, MAX, db);
        Catalog.Product coffee = catalog.add(ACCOUNT, "Café", 3_500L);
        Catalog.Product bread = catalog.add(ACCOUNT, "Pan", 1_800L);
        db.jdbc().update("UPDATE products SET name = 'MARCA' WHERE id = ?", bread.id());

        catalog.setStock(ACCOUNT, coffee.id(), 5); // solo toca el café

        assertThat(db.jdbc().queryForObject("SELECT name FROM products WHERE id = ?", String.class, bread.id()))
                .isEqualTo("MARCA");
        assertThat(db.jdbc().queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, coffee.id()))
                .isEqualTo(5);
    }

    @Test
    void quitarUnProductoBorraSuFila() {
        Catalog catalog = new Catalog(null, MAX, db);
        Catalog.Product coffee = catalog.add(ACCOUNT, "Café", 3_500L);
        catalog.add(ACCOUNT, "Pan", 1_800L);

        assertThat(catalog.remove(ACCOUNT, coffee.id())).isTrue();

        assertThat(db.jdbc().queryForList("SELECT name FROM products", String.class)).containsExactly("Pan");
    }

    @Test
    void laBaseNoAdmitePreciosNiExistenciasInvalidos() {
        new Catalog(null, MAX, db).add(ACCOUNT, "Café", 3_500L);

        assertThatThrownBy(() -> db.jdbc().update("UPDATE products SET price_centavos = 0"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> db.jdbc().update("UPDATE products SET stock = -1"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> db.jdbc().update("INSERT INTO products (account_id, id, ordinal, name, name_key, "
                + "price_centavos) VALUES ('otra', 'x', 0, 'a', 'a', 100)")).isInstanceOf(DataAccessException.class);
    }

    @Test
    void elDocumentoDeAntesSePasaATablasUnaSolaVez() throws Exception {
        Path file = tmp.resolve("catalogo.json");
        Catalog legacy = new Catalog(file, MAX);
        legacy.add(ACCOUNT, "Torta", 6_500L);
        String token = legacy.token(ACCOUNT);
        String before = Files.readString(file);

        Catalog migrated = new Catalog(file, MAX, db);
        assertThat(migrated.list(ACCOUNT)).extracting(Catalog.Product::name).containsExactly("Torta");
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM products", Integer.class)).isEqualTo(1);

        legacy.add(ACCOUNT, "Intruso", 100L); // lo que cambie el archivo viejo ya no cuenta
        assertThat(new Catalog(file, MAX, db).list(ACCOUNT)).extracting(Catalog.Product::name).containsExactly("Torta");
        assertThat(new Catalog(file, MAX, db).token(ACCOUNT)).isEqualTo(token);
        assertThat(before).contains("Torta");
    }

    @Test
    void unPedidoSonFilasConSusLineasYSobreviveAlReinicio() {
        Catalog catalog = new Catalog(null, MAX, db);
        Catalog.Product coffee = catalog.add(ACCOUNT, "Café", 3_500L);
        Orders orders = orders(catalog);

        Orders.Entry entry = orders.record(charge("c-1", 7_000L), true, "Ana", null, null, Map.of(coffee.id(), 2));
        assertThat(entry.number()).isEqualTo(1);
        assertThat(orders.deliver(ACCOUNT, "c-1")).isFalse(); // sin pagar no se entrega
        db.jdbc().update("UPDATE orders SET paid = TRUE WHERE charge_id = ?", "c-1");
        Orders paid = orders(catalog);
        assertThat(paid.deliver(ACCOUNT, "c-1")).isTrue();

        assertThat(db.jdbc().queryForObject("SELECT quantity FROM order_lines WHERE charge_id = 'c-1'", Integer.class))
                .isEqualTo(2);
        Orders.Entry again = orders(catalog).find("c-1");
        assertThat(again.lines()).containsEntry(coffee.id(), 2);
        assertThat(again.deliveredAt()).isNotNull();
        assertThat(again.name()).isEqualTo("Ana");
        assertThat(again.createdAt()).isEqualTo(entry.createdAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
    }

    @Test
    void elNumeroDePedidoDelDiaNoSeRepiteYLaBaseLoGarantiza() {
        Catalog catalog = new Catalog(null, MAX, db);
        Orders orders = orders(catalog);
        orders.record(charge("c-1", 1_000L), true, "Ana", null, null, Map.of());
        orders.record(charge("c-2", 1_000L), true, "Beto", null, null, Map.of());

        assertThat(db.jdbc().queryForList("SELECT queue_number FROM orders ORDER BY queue_number", Integer.class))
                .containsExactly(1, 2);
        assertThatThrownBy(() -> db.jdbc().update("UPDATE orders SET queue_number = 1")).isInstanceOf(DataAccessException.class);
    }

    @Test
    void siLaBaseFallaAlGuardarUnPedidoSeAvisaYSeMarcaEnLaSalud() {
        DurableFiles.storeSaved("rows-orders");
        Orders orders = orders(new Catalog(null, MAX, db));
        db.close();

        assertThatThrownBy(() -> orders.record(charge("c-9", 1_000L), true, "Ana", null, null, Map.of()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(DurableFiles.failures()).anyMatch(x -> x.file().equals("mariadb-rows-orders"));
        DurableFiles.storeSaved("rows-orders");
    }
}
