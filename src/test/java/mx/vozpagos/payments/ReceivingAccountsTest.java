package mx.vozpagos.payments;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import mx.vozpagos.TestSupport.MutableClock;
import mx.vozpagos.payments.ReceivingAccounts.Entry;
import mx.vozpagos.payments.ReceivingAccounts.Invalid;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** La cuenta donde el negocio recibe: registro en Pey, alta en trámite y a dónde va cada cobro. */
class ReceivingAccountsTest {

    /** CLABE inventada con prefijo de BBVA; el último dígito es el verificador que le toca. */
    private static final String CLABE = FakePey.clabe("01218000000000001");

    @TempDir
    Path tmp;
    private FakePey pey;
    private MutableClock clock;
    private PeyClient client;
    private ReceivingAccounts accounts;

    @BeforeEach
    void setUp() {
        pey = new FakePey();
        clock = new MutableClock();
        client = new PeyClient(pey.url(), FakePey.KEY, "", Duration.ofSeconds(5));
        accounts = open();
    }

    @AfterEach
    void tearDown() {
        pey.close();
    }

    private ReceivingAccounts open() {
        ReceivingAccounts opened = new ReceivingAccounts(tmp.resolve("cuenta-cobro.json"), clock);
        opened.connect(client);
        client.receiveIn(opened::receivingId);
        return opened;
    }

    @Test
    void theCheckDigitCatchesAMiscopiedClabe() {
        assertTrue(Clabe.valid(CLABE));
        char last = CLABE.charAt(17);
        assertFalse(Clabe.valid(CLABE.substring(0, 17) + (last == '9' ? '0' : (char) (last + 1))));
        assertFalse(Clabe.valid(CLABE.substring(1)));
        assertFalse(Clabe.valid(null));
        assertEquals("BBVA", Clabe.bank(CLABE));
        assertEquals("", Clabe.bank("999000000000000000"));
        assertEquals(CLABE.substring(14), Clabe.ending(CLABE));
        assertEquals(CLABE, Clabe.digits(" " + CLABE.substring(0, 3) + " " + CLABE.substring(3, 6) + "-"
                + CLABE.substring(6)));
    }

    @Test
    void registeringSendsTheClabeToPeyAndKeepsOnlyBankAndEnding() throws Exception {
        pey.nextBankId = "01BANKUNO";
        Entry entry = accounts.register("  Ana   López Ruiz ", CLABE.substring(0, 6) + " " + CLABE.substring(6), "person");

        assertEquals("POST", pey.last().method());
        assertEquals("/bank-account", pey.last().path());
        assertEquals(CLABE, pey.last().body().path("clabe").asText());
        assertEquals("Ana López Ruiz", pey.last().body().path("name").asText());
        assertEquals("PERSON", pey.last().body().path("entity").asText());
        assertFalse(pey.last().body().path("alias").asText().isBlank());

        assertEquals("01BANKUNO", entry.id());
        assertEquals("PENDING", entry.status());
        assertEquals("BBVA", entry.bank());
        assertEquals(CLABE.substring(14), entry.ending());
        assertEquals("pending", accounts.state());
        assertEquals("", accounts.receivingId());

        String saved = Files.readString(tmp.resolve("cuenta-cobro.json"));
        assertFalse(saved.contains(CLABE), "la CLABE completa no se guarda");
        assertTrue(saved.contains("01BANKUNO"));
    }

    @Test
    void whatDoesNotPassNeverReachesPey() {
        assertEquals("holder", assertThrows(Invalid.class, () -> accounts.register(" ", CLABE, "PERSON")).field());
        assertEquals("holder", assertThrows(Invalid.class, () -> accounts.register("12345", CLABE, "PERSON")).field());
        assertEquals("clabe", assertThrows(Invalid.class, () -> accounts.register("Ana López", "", "PERSON")).field());
        assertEquals("clabe", assertThrows(Invalid.class,
                () -> accounts.register("Ana López", "0121800000", "PERSON")).field());
        assertEquals("clabe", assertThrows(Invalid.class,
                () -> accounts.register("Ana López", "01218000000000001x", "PERSON")).field());
        char last = CLABE.charAt(17);
        String miscopied = CLABE.substring(0, 17) + (last == '9' ? '0' : (char) (last + 1));
        assertEquals("clabe", assertThrows(Invalid.class,
                () -> accounts.register("Ana López", miscopied, "PERSON")).field());
        assertEquals("entity", assertThrows(Invalid.class, () -> accounts.register("Ana López", CLABE, "otro")).field());
        assertEquals(0, pey.count("/bank-account"));
        assertEquals("none", accounts.state());
    }

    @Test
    void theStatusIsAskedAtMostOnceAMinuteUntilTheAccountIsActive() {
        pey.nextBankId = "01BANKDOS";
        accounts.register("Ana López", CLABE, "PERSON");

        accounts.refreshed();
        assertEquals(0, pey.count("/bank-account/"), "recién registrada no se consulta");

        clock.advance(Duration.ofSeconds(61));
        pey.bankStatus = "PROCESSING";
        assertEquals("PROCESSING", accounts.refreshed().orElseThrow().status());
        assertEquals(1, pey.count("/bank-account/"));
        accounts.refreshed();
        assertEquals(1, pey.count("/bank-account/"));

        clock.advance(Duration.ofSeconds(61));
        pey.bankStatus = "ACTIVE";
        assertEquals("ACTIVE", accounts.refreshed().orElseThrow().status());
        assertEquals("active", accounts.state());
        assertEquals("01BANKDOS", accounts.receivingId());

        // Ya activa no se vuelve a preguntar.
        clock.advance(Duration.ofHours(2));
        accounts.refreshed();
        assertEquals(2, pey.count("/bank-account/"));
    }

    @Test
    void chargesGoToTheRegisteredAccountOnlyOnceItIsActive() {
        pey.nextBankId = "01BANKTRES";
        accounts.register("Ana López", CLABE, "PERSON");
        client.createQr(15000, "tacos", 600, "1");
        assertNull(pey.last().body().get("bankAccountId"), "en trámite: el cobro sale con la cuenta de la llave");

        assertTrue(accounts.activated("01BANKTRES"));
        client.createQr(15000, "tacos", 600, "1");
        assertEquals("01BANKTRES", pey.last().body().path("bankAccountId").asText());
        client.createPush(15000, "5512345678", "tacos", 600, "1");
        assertEquals("01BANKTRES", pey.last().body().path("bankAccountId").asText());

        assertFalse(accounts.activated("01OTRACUENTA"), "un aviso de una cuenta ajena no cambia nada");
    }

    @Test
    void whileANewAccountIsPendingTheActiveOneKeepsReceiving() {
        pey.nextBankId = "01VIEJA";
        accounts.register("Ana López", CLABE, "PERSON");
        accounts.activated("01VIEJA");

        pey.nextBankId = "01NUEVA";
        accounts.register("Ana López", FakePey.clabe("07218000000000002"), "PERSON");
        assertEquals("01NUEVA", accounts.latest().orElseThrow().id());
        assertEquals("Banorte", accounts.latest().orElseThrow().bank());
        assertEquals("01VIEJA", accounts.receivingId());
        assertEquals("active", accounts.state());

        accounts.activated("01NUEVA");
        assertEquals("01NUEVA", accounts.receivingId());
    }

    @Test
    void anAccountThatBecomesActiveLaterDoesNotTakeTheMoneyUntilItIsChosen() {
        // La cuenta propia queda en trámite; después se registra otra que se activa enseguida.
        pey.nextBankId = "01PROPIA";
        accounts.register("Ana López", CLABE, "PERSON");
        clock.advance(Duration.ofMinutes(5));
        pey.nextBankId = "01PRUEBA";
        accounts.register("Cuenta De Prueba", FakePey.clabe("07218000000000002"), "PERSON");
        accounts.activated("01PRUEBA");
        assertEquals("01PRUEBA", accounts.receivingId());
        assertTrue(accounts.ready().isEmpty());

        // Días después se activa la propia: los cobros no cambian de destino solos, pero se avisa.
        clock.advance(Duration.ofDays(3));
        accounts.activated("01PROPIA");
        assertEquals("01PRUEBA", accounts.receivingId());
        assertEquals("01PROPIA", accounts.ready().orElseThrow().id());

        accounts.choose("01PROPIA");
        assertEquals("01PROPIA", accounts.receivingId());
        assertTrue(accounts.ready().isEmpty());
        client.createQr(15000, "tacos", 600, "1");
        assertEquals("01PROPIA", pey.last().body().path("bankAccountId").asText());

        // Lo elegido sobrevive a un reinicio.
        ReceivingAccounts again = open();
        assertEquals("01PROPIA", again.receivingId());
        assertTrue(again.ready().isEmpty());
        assertEquals(2, again.all().size());
        assertEquals("01PRUEBA", again.all().get(0).id(), "de la más nueva a la más vieja");
    }

    @Test
    void onlyAnActiveAccountOfThisBusinessCanBeChosen() {
        pey.nextBankId = "01ENTRAMITE";
        accounts.register("Ana López", CLABE, "PERSON");
        assertEquals("account", assertThrows(Invalid.class, () -> accounts.choose("01ENTRAMITE")).field());
        assertEquals("account", assertThrows(Invalid.class, () -> accounts.choose("01NOEXISTE")).field());
        assertEquals("account", assertThrows(Invalid.class, () -> accounts.choose("")).field());
        assertEquals("", accounts.receivingId());
    }

    @Test
    void everyPendingAccountIsFollowedNotOnlyTheLatest() {
        pey.nextBankId = "01VIEJAPEND";
        accounts.register("Ana López", CLABE, "PERSON");
        pey.nextBankId = "01NUEVAACT";
        accounts.register("Cuenta De Prueba", FakePey.clabe("07218000000000002"), "PERSON");
        accounts.activated("01NUEVAACT");

        clock.advance(Duration.ofSeconds(61));
        pey.bankStatus = "ACTIVE";
        accounts.refreshed();
        assertEquals(1, pey.count("/bank-account/"), "solo se pregunta por la que sigue en trámite");
        assertEquals("/bank-account/01VIEJAPEND", pey.last().path());
        assertEquals("01VIEJAPEND", accounts.ready().orElseThrow().id());
    }

    @Test
    void aRejectedRegistrationShowsWhyWithoutTheAccountNumber() {
        pey.nextBankId = "01MALA";
        accounts.register("Ana López", CLABE, "PERSON");
        clock.advance(Duration.ofSeconds(61));
        pey.bankStatus = "ERROR";
        pey.bankError = "Banxico rechazo la cuenta " + CLABE;

        Entry entry = accounts.refreshed().orElseThrow();
        assertEquals("ERROR", entry.status());
        assertEquals("error", accounts.state());
        assertTrue(entry.error().startsWith("Banxico rechazo la cuenta"));
        assertFalse(entry.error().contains(CLABE));
    }

    @Test
    void peyRejectingTheClabeIsToldAsSuch() {
        pey.rejectClabe = true;
        PaymentException e = assertThrows(PaymentException.class, () -> accounts.register("Ana López", CLABE, "PERSON"));
        assertEquals(PaymentException.Code.INVALID_REQUEST, e.code());
        assertTrue(e.getMessage().contains("CLABE"));
        assertFalse(e.getMessage().contains(CLABE));
        assertEquals("none", accounts.state());
    }

    @Test
    void noMoreThanThreeRegistrationsAnHour() {
        for (int i = 0; i < 3; i++) {
            accounts.register("Ana López", CLABE, "PERSON");
        }
        assertNull(assertThrows(Invalid.class, () -> accounts.register("Ana López", CLABE, "PERSON")).field());
        assertEquals(3, pey.count("/bank-account"));
        clock.advance(Duration.ofMinutes(61));
        accounts.register("Ana López", CLABE, "PERSON");
        assertEquals(4, pey.count("/bank-account"));
    }

    @Test
    void theAccountSurvivesARestart() {
        pey.nextBankId = "01GUARDADA";
        accounts.register("Tacos Ana SA de CV", CLABE, "BUSINESS");
        accounts.activated("01GUARDADA");

        ReceivingAccounts again = open();
        Entry entry = again.latest().orElseThrow();
        assertEquals("01GUARDADA", entry.id());
        assertEquals("Tacos Ana SA de CV", entry.holder());
        assertEquals("BUSINESS", entry.entity());
        assertEquals("ACTIVE", entry.status());
        assertEquals("01GUARDADA", again.receivingId());
    }

    @Test
    void withDemoChargesThereIsNothingToRegister() {
        ReceivingAccounts demo = new ReceivingAccounts(null, clock);
        assertFalse(demo.available());
        assertNull(assertThrows(Invalid.class, () -> demo.register("Ana López", CLABE, "PERSON")).field());
    }
}
