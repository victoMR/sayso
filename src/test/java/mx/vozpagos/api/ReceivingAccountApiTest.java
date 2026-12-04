package mx.vozpagos.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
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

/** «Dónde recibes» con cobros reales e inicio de sesión: quién puede registrar la cuenta y qué pasa después. */
// Servidor propio para esta clase: lo que deja una clase de prueba no debe verlo la siguiente.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.public.per-address=500", "vozpagos.public.per-hour=5000", "vozpagos.gateway.file=",
        "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=", "vozpagos.gateway=pey",
        "vozpagos.pey.poll-seconds=0", "vozpagos.ai.mode=reglas", "vozpagos.accounts.file=",
        "vozpagos.receiving.file=", "vozpagos.login.required=true"})
@AutoConfigureMockMvc
class ReceivingAccountApiTest {

    private static final String SECRET = "whsec_c2VjcmV0by1kZS1wcnVlYmEtMTIzNDU2Nzg5MA==";
    private static final String PASSWORD = "mostrador-de-prueba-7";
    /** CLABE inventada con prefijo de BBVA y su dígito verificador. */
    private static final String CLABE = FakePey.clabe("01218000000000003");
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

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String content) {
        return request.contentType(MediaType.APPLICATION_JSON).content(content);
    }

    private Cookie register(String name, String email) throws Exception {
        return mvc.perform(json(post("/api/auth/register"), "{\"name\":\"" + name + "\",\"email\":\"" + email
                        + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(LoginGate.COOKIE);
    }

    private static String form(String holder, String clabe, String password) {
        return "{\"holder\":\"" + holder + "\",\"clabe\":\"" + clabe + "\",\"entity\":\"PERSON\",\"password\":\""
                + password + "\"}";
    }

    private static MockHttpServletRequestBuilder webhook(String body, String id) {
        String ts = Long.toString(Instant.now().getEpochSecond());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return post("/api/webhooks/pey").contentType(MediaType.APPLICATION_JSON).content(bytes)
                .header("webhook-id", id).header("webhook-timestamp", ts)
                .header("webhook-signature", WebhookSignature.header(SECRET, id, ts, bytes));
    }

    @Test
    void onlyTheFirstAccountDecidesWhereTheMoneyGoesAndItTakesItsPassword() throws Exception {
        mvc.perform(get("/api/receiving-account")).andExpect(status().isUnauthorized());
        mvc.perform(json(post("/api/receiving-account"), form("Ana López", CLABE, PASSWORD)))
                .andExpect(status().isUnauthorized());

        Cookie owner = register("Ana López", "ana@ejemplo.mx");
        Cookie other = register("Beto Ruiz", "beto@ejemplo.mx");

        mvc.perform(get("/api/status")).andExpect(jsonPath("$.receiving").value("none"));
        mvc.perform(get("/api/receiving-account").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.canEdit").value(true))
                .andExpect(jsonPath("$.passwordRequired").value(true))
                .andExpect(jsonPath("$.state").value("none"))
                .andExpect(jsonPath("$.account").doesNotExist());

        // Otra cuenta ve el estado, pero no puede cambiar a dónde llega el dinero.
        mvc.perform(get("/api/receiving-account").cookie(other)).andExpect(jsonPath("$.canEdit").value(false));
        mvc.perform(json(post("/api/receiving-account").cookie(other), form("Beto Ruiz", CLABE, PASSWORD)))
                .andExpect(status().isForbidden());

        // Lo que se corrige en el formulario se dice por campo y no llega a Pey.
        mvc.perform(json(post("/api/receiving-account").cookie(owner), form("Ana López", "0121800000", PASSWORD)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("clabe"));
        mvc.perform(json(post("/api/receiving-account").cookie(owner), form("", CLABE, PASSWORD)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("holder"));
        mvc.perform(json(post("/api/receiving-account").cookie(owner), form("Ana López", CLABE, "")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("password"));
        mvc.perform(json(post("/api/receiving-account").cookie(owner), form("Ana López", CLABE, "no-es-la-mia-1")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("password"));
        assertEquals(0, PEY.count("/bank-account"));

        // Pey la rechaza: se dice en el campo de la CLABE.
        PEY.rejectClabe = true;
        mvc.perform(json(post("/api/receiving-account").cookie(owner), form("Ana López", CLABE, PASSWORD)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("clabe"));
        PEY.rejectClabe = false;

        PEY.nextBankId = "01BANKAPI";
        String answer = mvc.perform(json(post("/api/receiving-account").cookie(owner),
                        form("Ana López", CLABE, PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("pending"))
                .andExpect(jsonPath("$.account.status").value("PENDING"))
                .andExpect(jsonPath("$.account.bank").value("BBVA"))
                .andExpect(jsonPath("$.account.ending").value(CLABE.substring(14)))
                .andExpect(jsonPath("$.account.holder").value("Ana López"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(answer.contains(CLABE), "la respuesta no devuelve la CLABE");
        assertEquals(CLABE, PEY.last().body().path("clabe").asText());
        mvc.perform(get("/api/status")).andExpect(jsonPath("$.receiving").value("pending"));

        // En trámite, el cobro todavía no lleva la cuenta nueva.
        String sid = JsonPath.read(mvc.perform(post("/api/sessions").cookie(owner)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.sessionId");
        PEY.nextQrId = "c0b40a0001";
        mvc.perform(json(post("/api/sessions/" + sid + "/charges").cookie(owner),
                "{\"amountCentavos\":15000,\"concept\":\"prueba\"}")).andExpect(status().isOk());
        assertNull(PEY.last().body().get("bankAccountId"));

        // El aviso firmado de Pey la activa; uno de otra cuenta no cambia nada.
        mvc.perform(webhook("{\"type\":\"bank.account.updated\",\"bankAccountId\":\"01AJENA\","
                        + "\"codiStatus\":\"ACTIVE\",\"clabe\":\"" + CLABE + "\"}", "msg_b1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(false));
        mvc.perform(get("/api/status")).andExpect(jsonPath("$.receiving").value("pending"));
        mvc.perform(webhook("{\"type\":\"bank.account.updated\",\"bankAccountId\":\"01BANKAPI\","
                        + "\"codiStatus\":\"ACTIVE\",\"clabe\":\"" + CLABE + "\"}", "msg_b2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(true));
        mvc.perform(get("/api/receiving-account").cookie(other))
                .andExpect(jsonPath("$.state").value("active"))
                .andExpect(jsonPath("$.account.status").value("ACTIVE"));

        // Ya activa, cada cobro nuevo cae en esa cuenta.
        PEY.nextQrId = "c0b40a0002";
        mvc.perform(json(post("/api/sessions/" + sid + "/charges").cookie(owner),
                "{\"amountCentavos\":15000,\"concept\":\"prueba\"}")).andExpect(status().isOk());
        assertEquals("01BANKAPI", PEY.last().body().path("bankAccountId").asText());

        // Otra cuenta se registra y se activa: como nadie eligió, la más nueva es la que recibe.
        PEY.nextBankId = "01BANKDOS";
        mvc.perform(json(post("/api/receiving-account").cookie(owner),
                        form("Ana López", FakePey.clabe("07218000000000005"), PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("active"))
                .andExpect(jsonPath("$.account.status").value("PENDING"))
                .andExpect(jsonPath("$.receiving.id").value("01BANKAPI"))
                .andExpect(jsonPath("$.accounts.length()").value(2))
                .andExpect(jsonPath("$.accounts[0].id").value("01BANKDOS"));
        mvc.perform(webhook("{\"type\":\"bank.account.updated\",\"bankAccountId\":\"01BANKDOS\","
                + "\"codiStatus\":\"ACTIVE\"}", "msg_b3")).andExpect(jsonPath("$.applied").value(true));
        mvc.perform(get("/api/receiving-account").cookie(owner))
                .andExpect(jsonPath("$.receiving.id").value("01BANKDOS"))
                .andExpect(jsonPath("$.accounts[0].receiving").value(true))
                .andExpect(jsonPath("$.accounts[1].receiving").value(false));

        // Elegir dónde se recibe: solo quien abrió el negocio, con su contraseña, y solo una cuenta activa suya.
        String choice = "{\"id\":\"01BANKAPI\",\"password\":\"%s\"}";
        mvc.perform(json(post("/api/receiving-account/choice"), String.format(choice, PASSWORD)))
                .andExpect(status().isUnauthorized());
        mvc.perform(json(post("/api/receiving-account/choice").cookie(other), String.format(choice, PASSWORD)))
                .andExpect(status().isForbidden());
        mvc.perform(json(post("/api/receiving-account/choice").cookie(owner), String.format(choice, "no-es-la-mia-1")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("password"));
        mvc.perform(json(post("/api/receiving-account/choice").cookie(owner),
                        "{\"id\":\"01AJENA\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("account"));
        mvc.perform(get("/api/receiving-account").cookie(owner))
                .andExpect(jsonPath("$.receiving.id").value("01BANKDOS"));

        mvc.perform(json(post("/api/receiving-account/choice").cookie(owner), String.format(choice, PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receiving.id").value("01BANKAPI"))
                .andExpect(jsonPath("$.ready").doesNotExist());
        PEY.nextQrId = "c0b40a0003";
        mvc.perform(json(post("/api/sessions/" + sid + "/charges").cookie(owner),
                "{\"amountCentavos\":15000,\"concept\":\"prueba\"}")).andExpect(status().isOk());
        assertEquals("01BANKAPI", PEY.last().body().path("bankAccountId").asText());
    }
}
