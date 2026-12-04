package mx.vozpagos.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import mx.vozpagos.payments.FakePey;
import mx.vozpagos.security.WebhookSignature;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** La aplicación completa con la pasarela de Pey, hablando con un servidor local que la imita. */
// Servidor propio para esta clase: lo que deja una clase de prueba no debe verlo la siguiente.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.public.per-address=500", "vozpagos.public.per-hour=5000", "vozpagos.gateway.file=",
        "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=", "vozpagos.gateway=pey",
        "vozpagos.pey.poll-seconds=0", "vozpagos.ai.mode=reglas"})
@AutoConfigureMockMvc
class PeyApiTest {

    private static final String SECRET = "whsec_c2VjcmV0by1kZS1wcnVlYmEtMTIzNDU2Nzg5MA==";
    private static final FakePey PEY = new FakePey();

    @DynamicPropertySource
    static void pey(DynamicPropertyRegistry registry) {
        registry.add("vozpagos.pey.base-url", PEY::url);
        registry.add("PEY_API_KEY", () -> FakePey.KEY);
        registry.add("PEY_WEBHOOK_SECRET", () -> SECRET);
    }

    @AfterAll
    static void stop() {
        PEY.close();
    }

    @Autowired
    private MockMvc mvc;

    private String session() throws Exception {
        return JsonPath.read(mvc.perform(post("/api/sessions")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.sessionId");
    }

    private static MockHttpServletRequestBuilder webhook(String body, String id, boolean signed) {
        String ts = Long.toString(Instant.now().getEpochSecond());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return post("/api/webhooks/pey").contentType(MediaType.APPLICATION_JSON).content(bytes)
                .header("webhook-id", id).header("webhook-timestamp", ts)
                .header("webhook-signature", signed ? WebhookSignature.header(SECRET, id, ts, bytes)
                        : "v1,AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
    }

    @Test
    void statusSaysChargesAreRealAndThereIsNoSimulatedPayment() throws Exception {
        mvc.perform(get("/api/status")).andExpect(status().isOk())
                .andExpect(jsonPath("$.gateway").value("pey"))
                .andExpect(jsonPath("$.realCharges").value(true))
                .andExpect(jsonPath("$.demoPaymentsEnabled").value(false));
    }

    @Test
    void aSpokenChargeBecomesACodiCodeAndTheSignedWebhookPaysIt() throws Exception {
        PEY.nextQrId = "aa11bb22cc";
        String sid = session();
        mvc.perform(post("/api/sessions/" + sid + "/utterances").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"cobra 150 pesos por tacos\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/sessions/" + sid + "/utterances").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"sí\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.charge.id").value("aa11bb22cc"))
                .andExpect(jsonPath("$.charge.channel").value("QR"))
                .andExpect(jsonPath("$.charge.status").value("PENDING"));

        byte[] png = mvc.perform(get("/api/sessions/" + sid + "/charges/aa11bb22cc/qr.png"))
                .andExpect(status().isOk()).andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andReturn().getResponse().getContentAsByteArray();
        assertEquals((byte) 0x89, png[0]);
        assertEquals('P', png[1]);

        mvc.perform(post("/api/sessions/" + sid + "/charges/aa11bb22cc/simulate-payment"))
                .andExpect(status().isNotFound());

        String event = "{\"type\":\"codi.qr.payment_received\",\"codiQrId\":\"aa11bb22cc\","
                + "\"transactionId\":\"01TXAPI\",\"amount\":150,\"concept\":\"tacos\"}";
        // Sin firma válida no pasa nada.
        mvc.perform(webhook(event, "msg_1", false)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/sessions/" + sid + "/charges/aa11bb22cc"))
                .andExpect(jsonPath("$.status").value("PENDING"));

        mvc.perform(webhook(event, "msg_1", true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true));
        mvc.perform(get("/api/sessions/" + sid + "/charges/aa11bb22cc"))
                .andExpect(jsonPath("$.status").value("PAID"));
        // Reintento del mismo aviso: se acepta, pero ya no aplica nada.
        mvc.perform(webhook(event, "msg_1", true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(false));

        // La app reacciona: el aviso de pago recibido sale solo.
        mvc.perform(get("/api/sessions/" + sid + "/insight")).andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("PAYMENT_RECEIVED"));
    }

    @Test
    void aChargeByPhoneHasNoCodeAndShowsOnlyTheEndingOfTheNumber() throws Exception {
        PEY.nextPushId = "01PUSHAPI";
        String sid = session();
        mvc.perform(post("/api/sessions/" + sid + "/utterances").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"cóbrale 300 pesos al 55 1234 5678 por clases\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("AWAITING_CHARGE_CONFIRMATION"));
        mvc.perform(post("/api/sessions/" + sid + "/utterances").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"sí\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.charge.channel").value("PUSH"))
                .andExpect(jsonPath("$.charge.phoneTail").value("5678"))
                .andExpect(jsonPath("$.charge.payload").doesNotExist());
        mvc.perform(get("/api/sessions/" + sid + "/charges/01PUSHAPI/qr.png")).andExpect(status().isNotFound());
    }

    @Test
    void aTamperedOrUnknownEventNeverMarksAnythingPaid() throws Exception {
        mvc.perform(webhook("{\"type\":\"codi.qr.payment_received\",\"codiQrId\":\"no-existe\","
                        + "\"transactionId\":\"01TXX\",\"amount\":5}", "msg_2", true))
                .andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(false));
        mvc.perform(post("/api/webhooks/pey").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }
}
