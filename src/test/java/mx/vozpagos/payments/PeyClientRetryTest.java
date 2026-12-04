package mx.vozpagos.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import mx.vozpagos.payments.PaymentException.Code;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Reintentos del cliente de Pey: las lecturas se repiten ante fallas pasajeras; los POST, nunca. */
class PeyClientRetryTest {

    private FakePey pey;
    private PeyClient client;

    @BeforeEach
    void setUp() {
        pey = new FakePey();
        client = new PeyClient(pey.url(), FakePey.KEY, "", Duration.ofSeconds(5), Duration.ofMillis(1));
    }

    @AfterEach
    void tearDown() {
        pey.close();
    }

    @Test
    void unaLecturaSeReintentaAnte503y429YTerminaBien() {
        pey.qrPayments.add("{\"id\":\"t1\",\"status\":\"PAID\",\"amount\":150}");
        pey.failNext.addAll(List.of(503, 429));

        List<PeyClient.Payment> payments = client.qrPayments("qr1");

        assertThat(payments).containsExactly(new PeyClient.Payment("t1", 15_000, true));
        assertThat(pey.count("/transaction/codi/qr/")).isEqualTo(3);
    }

    @Test
    void unaLecturaSeReintentaSiLaConexionSeCaeSinRespuesta() {
        pey.pushStatus = "PAID";
        pey.failNext.add(FakePey.NO_RESPONSE);

        PeyClient.Payment payment = client.transaction("tx1");

        assertThat(payment.paid()).isTrue();
        assertThat(pey.count("/transaction/tx1")).isEqualTo(2);
    }

    @Test
    void unaLecturaSeRindeDespuesDeTresIntentos() {
        pey.failNext.addAll(List.of(503, 503, 503, 503));

        assertThatThrownBy(() -> client.transaction("tx1"))
                .isInstanceOf(PaymentException.class)
                .extracting(e -> ((PaymentException) e).code()).isEqualTo(Code.GATEWAY_UNAVAILABLE);

        assertThat(pey.count("/transaction/tx1")).isEqualTo(PeyClient.READ_ATTEMPTS);
    }

    @Test
    void crearUnCobroNoSeReintentaParaNoDuplicarlo() {
        pey.failNext.add(503);

        assertThatThrownBy(() -> client.createQr(15_000, "tacos", 600, "1234567"))
                .isInstanceOf(PaymentException.class)
                .extracting(e -> ((PaymentException) e).code()).isEqualTo(Code.GATEWAY_UNAVAILABLE);

        assertThat(pey.count("/codi/qr")).isEqualTo(1);
    }

    @Test
    void crearUnCobroTampocoSeReintentaSiSePierdeLaRespuesta() {
        pey.failNext.add(FakePey.NO_RESPONSE);

        assertThatThrownBy(() -> client.createPush(15_000, "5512345678", "tacos", 600, "1234567"))
                .isInstanceOf(PaymentException.class);

        assertThat(pey.count("/codi/pn")).isEqualTo(1);
    }

    @Test
    void unErrorDefinitivoNoSeReintenta() {
        pey.failNext.add(404);

        assertThatThrownBy(() -> client.transaction("no-existe"))
                .isInstanceOf(PaymentException.class)
                .extracting(e -> ((PaymentException) e).code()).isEqualTo(Code.UNKNOWN_CHARGE);

        assertThat(pey.count("/transaction/no-existe")).isEqualTo(1);
    }

    @Test
    void noEmpiezaOtroIntentoSiYaSeAgotoElTiempo() {
        // Con un tiempo de espera menor que la pausa entre intentos, no hay margen para reintentar.
        PeyClient impatient = new PeyClient(pey.url(), FakePey.KEY, "", Duration.ofMillis(200), Duration.ofSeconds(2));
        pey.failNext.addAll(List.of(503, 503));

        assertThatThrownBy(() -> impatient.transaction("tx1")).isInstanceOf(PaymentException.class);

        assertThat(pey.count("/transaction/tx1")).isEqualTo(1);
    }
}
