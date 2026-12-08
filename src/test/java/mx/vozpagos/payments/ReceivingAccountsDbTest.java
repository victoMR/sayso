package mx.vozpagos.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import mx.vozpagos.TestSupport.MutableClock;
import mx.vozpagos.payments.ReceivingAccounts.Entry;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DbTestSupport;
import mx.vozpagos.storage.DurableFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** La cuenta donde el negocio recibe, guardada en la base de datos. */
class ReceivingAccountsDbTest {

    private static final String CLABE = FakePey.clabe("01218000000000001");

    @TempDir
    Path tmp;
    private FakePey pey;
    private MutableClock clock;
    private PeyClient client;
    private Db db;

    @BeforeEach
    void setUp() {
        pey = new FakePey();
        clock = new MutableClock();
        client = new PeyClient(pey.url(), FakePey.KEY, "", Duration.ofSeconds(5));
        db = DbTestSupport.fresh();
    }

    @AfterEach
    void tearDown() {
        pey.close();
        db.close();
    }

    private ReceivingAccounts open(Path legacy) {
        ReceivingAccounts opened = new ReceivingAccounts(legacy, clock, db);
        opened.connect(client);
        client.receiveIn(opened::receivingId);
        return opened;
    }

    @Test
    void laCuentaRegistradaYElEstadoSobrevivenAlReinicio() {
        pey.nextBankId = "01BANKUNO";
        ReceivingAccounts first = open(null);
        first.register("Ana López", CLABE, "PERSON");
        clock.advance(Duration.ofSeconds(61));
        pey.bankStatus = "ACTIVE";
        first.refreshed();
        first.choose("01BANKUNO");

        ReceivingAccounts second = open(null);

        assertThat(second.all()).hasSize(1);
        Entry entry = second.latest().orElseThrow();
        assertThat(entry.id()).isEqualTo("01BANKUNO");
        assertThat(entry.status()).isEqualTo("ACTIVE");
        assertThat(entry.bank()).isEqualTo("BBVA");
        assertThat(entry.ending()).isEqualTo(CLABE.substring(14));
        assertThat(entry.activatedAt()).isNotNull();
        assertThat(second.receivingId()).isEqualTo("01BANKUNO");
        assertThat(second.state()).isEqualTo("active");
    }

    @Test
    void laClabeCompletaNuncaLlegaALaBase() {
        pey.nextBankId = "01BANKDOS";
        open(null).register("Ana López", CLABE, "PERSON");

        String everything = db.jdbc().queryForList("SELECT id, holder, entity, bank, ending, status, error FROM receiving_accounts")
                .toString();

        assertThat(everything).doesNotContain(CLABE).contains("01BANKDOS");
    }

    @Test
    void soloQuedanLasUltimasCincoYLaTablaLoRefleja() {
        ReceivingAccounts accounts = open(null);
        for (int i = 1; i <= 6; i++) {
            pey.nextBankId = "01BANK" + i;
            accounts.register("Ana López", CLABE, "PERSON");
            clock.advance(Duration.ofHours(1));
        }

        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM receiving_accounts", Integer.class)).isEqualTo(5);
        assertThat(open(null).all()).extracting(Entry::id).containsExactly("01BANK6", "01BANK5", "01BANK4", "01BANK3", "01BANK2");
    }

    @Test
    void laBaseNoAdmiteUnEstadoOEntidadInventados() {
        pey.nextBankId = "01BANKTRES";
        open(null).register("Ana López", CLABE, "PERSON");

        assertThatThrownBy(() -> db.jdbc().update("UPDATE receiving_accounts SET status = 'REGALADA'"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> db.jdbc().update("UPDATE receiving_accounts SET entity = 'ROBOT'"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    void elArchivoDeAntesSeImportaUnaSolaVezYQuedaIntacto() throws Exception {
        Path file = tmp.resolve("cuenta-cobro.json");
        pey.nextBankId = "01BANKVIEJA";
        ReceivingAccounts legacy = new ReceivingAccounts(file, clock);
        legacy.connect(client);
        legacy.register("Ana López", CLABE, "BUSINESS");
        String before = Files.readString(file);

        ReceivingAccounts migrated = open(file);
        assertThat(migrated.latest().orElseThrow().id()).isEqualTo("01BANKVIEJA");
        assertThat(migrated.latest().orElseThrow().entity()).isEqualTo("BUSINESS");

        assertThat(open(file).all()).hasSize(1);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM receiving_accounts", Integer.class)).isEqualTo(1);
        assertThat(Files.readString(file)).isEqualTo(before);
    }

    @Test
    void siLaBaseFallaElRegistroSeAvisaEnLaSalud() {
        DurableFiles.storeSaved("receiving_accounts");
        pey.nextBankId = "01BANKCUATRO";
        ReceivingAccounts accounts = open(null);
        db.close();

        assertThatThrownBy(() -> accounts.register("Ana López", CLABE, "PERSON"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(DurableFiles.failures()).anyMatch(f -> f.file().equals("mariadb-receiving_accounts"));
        DurableFiles.storeSaved("receiving_accounts");
    }
}
