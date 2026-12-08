package mx.vozpagos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import mx.vozpagos.payments.CashSales;
import mx.vozpagos.payments.Catalog;
import mx.vozpagos.payments.Pools;
import mx.vozpagos.payments.Sellers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Los almacenes del negocio guardados en la base de datos: sobreviven al reinicio y se importan una sola vez. */
class SnapshotDbTest {

    private static final String ACCOUNT = "cuenta-1";

    @TempDir
    Path tmp;
    private Db db;
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-07T18:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        db = DbTestSupport.fresh();
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    @Test
    void elCatalogoYLosVendedoresSobrevivenAlReinicio() {
        Catalog first = new Catalog(null, 1_000_000L, db);
        first.add(ACCOUNT, "Café", 3_500L);
        Sellers sellers = new Sellers(null, db);
        sellers.add(ACCOUNT, "Marta");

        Catalog second = new Catalog(null, 1_000_000L, db);
        assertThat(second.restored()).isTrue();
        assertThat(second.list(ACCOUNT)).extracting(Catalog.Product::name).containsExactly("Café");
        assertThat(new Sellers(null, db).list(ACCOUNT)).extracting(Sellers.Seller::name).containsExactly("Marta");
    }

    @Test
    void cadaGuardadoSubeLaRevisionYDejaSuSumaDeControl() {
        Pools pools = new Pools(null, clock, 1_000_000L, db);
        pools.create(ACCOUNT, "Regalo", 50_000L);
        pools.create(ACCOUNT, "Fiesta", 80_000L);

        Map<String, Object> row = db.jdbc().queryForMap("SELECT revision, checksum FROM store_documents WHERE name = 'pools'");
        assertThat(((Number) row.get("revision")).longValue()).isEqualTo(2);
        assertThat(String.valueOf(row.get("checksum"))).hasSize(64);
        assertThat(new Pools(null, clock, 1_000_000L, db).list(ACCOUNT)).hasSize(2);
    }

    @Test
    void cadaAlmacenTieneSuPropioRegistro() {
        new Catalog(null, 1_000_000L, db).add(ACCOUNT, "Pan", 1_800L);
        new CashSales(null, clock, db).add(ACCOUNT, 5_000L, "venta", Map.of());
        new Sellers(null, db).add(ACCOUNT, "Luis");

        assertThat(db.jdbc().queryForList("SELECT name FROM store_documents ORDER BY name", String.class))
                .containsExactly("cash", "catalog", "sellers");
    }

    @Test
    void elArchivoDeAntesSeImportaUnaSolaVezYQuedaIntacto() throws Exception {
        Path file = tmp.resolve("agenda").resolve("catalogo.json");
        new Catalog(file, 1_000_000L).add(ACCOUNT, "Torta", 6_500L);
        String before = Files.readString(file);

        Catalog migrated = new Catalog(file, 1_000_000L, db);
        assertThat(migrated.list(ACCOUNT)).extracting(Catalog.Product::name).containsExactly("Torta");
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM store_documents", Integer.class)).isEqualTo(1);

        // Ya en la base, lo que cambie el archivo viejo no cuenta: manda la base.
        new Catalog(file, 1_000_000L).add(ACCOUNT, "Intruso", 100L);
        assertThat(new Catalog(file, 1_000_000L, db).list(ACCOUNT)).extracting(Catalog.Product::name)
                .containsExactly("Torta");
        assertThat(before).contains("Torta");
    }

    @Test
    void sinBaseSigueGuardandoEnArchivoComoSiempre() {
        Path file = tmp.resolve("vendedores.json");
        new Sellers(file).add(ACCOUNT, "Marta");

        assertThat(Files.isRegularFile(file)).isTrue();
        assertThat(new Sellers(file).list(ACCOUNT)).hasSize(1);
    }

    @Test
    void siLaBaseFallaElGuardadoSeAvisaYSeMarcaEnLaSalud() {
        DurableFiles.storeSaved("documents-sellers");
        Sellers sellers = new Sellers(null, db);
        db.close();

        assertThatThrownBy(() -> sellers.add(ACCOUNT, "Marta")).isInstanceOf(IllegalStateException.class);
        assertThat(DurableFiles.failures()).anyMatch(f -> f.file().equals("mariadb-documents-sellers"));
        DurableFiles.storeSaved("documents-sellers");
    }

    @Test
    void siLaBaseNoSeAlcanzaAlArrancarNoSeArrancaConElAlmacenVacio() {
        Sellers seed = new Sellers(null, db);
        seed.add(ACCOUNT, "Marta");
        db.close();

        assertThatThrownBy(() -> new Sellers(null, db)).isInstanceOf(IllegalStateException.class);
    }
}
