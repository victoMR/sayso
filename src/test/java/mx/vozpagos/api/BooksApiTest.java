package mx.vozpagos.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Libreta de fiado, cooperachas, comprobantes para quien paga y pedido dictado. Corre con código de acceso:
 * la libreta nunca se ve desde fuera y la página de una cooperacha solo deja aportar.
 */
// Servidor propio para esta clase: lo que deja una clase de prueba no debe verlo la siguiente.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.gateway.file=",
        "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=", "vozpagos.ai.mode=reglas",
        "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.public.per-address=500", "vozpagos.public.per-hour=5000",
        "VOZPAGOS_ACCESS_CODE=codigo-de-prueba-123"})
@AutoConfigureMockMvc
class BooksApiTest {

    @Autowired
    private MockMvc mvc;

    private jakarta.servlet.http.Cookie cookie;

    private MockHttpServletRequestBuilder in(MockHttpServletRequestBuilder request) throws Exception {
        if (cookie == null) {
            cookie = mvc.perform(post("/api/access").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"codigo-de-prueba-123\"}")).andExpect(status().isOk())
                    .andReturn().getResponse().getCookies()[0];
        }
        return request.cookie(cookie).contentType(MediaType.APPLICATION_JSON);
    }

    private String body(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String content) {
        return request.contentType(MediaType.APPLICATION_JSON).content(content);
    }

    @Test
    void theTabBookStaysInsideTheBusinessAndAPaidChargeClosesTheTab() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        mvc.perform(get("/api/sessions/" + sid + "/tabs")).andExpect(status().isUnauthorized());

        String book = body(in(post("/api/sessions/" + sid + "/tabs"))
                .content("{\"name\":\"Doña Mari\",\"amountCentavos\":5000}"));
        assertEquals("$50.00", JsonPath.read(book, "$.totalDisplay"));
        String tab = JsonPath.read(book, "$.tabs[0].id");

        // Lo dicho en voz cae en la misma libreta.
        body(in(post("/api/sessions/" + sid + "/utterances")).content("{\"text\":\"apúntale 30 pesos a doña Mari\"}"));
        mvc.perform(in(get("/api/sessions/" + sid + "/tabs"))).andExpect(jsonPath("$.totalDisplay").value("$80.00"))
                .andExpect(jsonPath("$.tabs[0].charging").value(false));
        mvc.perform(in(post("/api/sessions/" + sid + "/tabs")).content("{\"name\":\"\",\"amountCentavos\":100}"))
                .andExpect(status().is4xxClientError());

        // Cobrar: un código por todo lo que debe; pedirlo dos veces no duplica el cobro.
        String charge = body(in(post("/api/sessions/" + sid + "/tabs/" + tab + "/charge")));
        assertEquals(8000, (int) JsonPath.read(charge, "$.amountCentavos"));
        assertEquals("fiado · Doña Mari", JsonPath.read(charge, "$.concept"));
        String chargeId = JsonPath.read(charge, "$.id");
        assertEquals(chargeId, JsonPath.read(body(in(post("/api/sessions/" + sid + "/tabs/" + tab + "/charge"))),
                "$.id"));
        mvc.perform(in(get("/api/sessions/" + sid + "/tabs"))).andExpect(jsonPath("$.tabs[0].charging").value(true));

        mvc.perform(in(post("/api/sessions/" + sid + "/charges/" + chargeId + "/simulate-payment")))
                .andExpect(status().isOk());
        mvc.perform(in(get("/api/sessions/" + sid + "/tabs"))).andExpect(jsonPath("$.tabs.length()").value(0))
                .andExpect(jsonPath("$.totalDisplay").value("$0.00"));

        // Pagó en efectivo: se cierra a mano.
        String again = body(in(post("/api/sessions/" + sid + "/tabs"))
                .content("{\"name\":\"Luis\",\"amountCentavos\":2000}"));
        String luis = JsonPath.read(again, "$.tabs[0].id");
        mvc.perform(in(delete("/api/sessions/" + sid + "/tabs/" + luis))).andExpect(status().isOk())
                .andExpect(jsonPath("$.tabs.length()").value(0));
    }

    @Test
    void aPoolCollectsWhatEachOneWantsAndShowsItsProgress() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        String pool = body(in(post("/api/sessions/" + sid + "/pools"))
                .content("{\"title\":\"Regalo de Ana\",\"goalCentavos\":150000}"));
        String token = JsonPath.read(pool, "$.token");
        assertTrue(((String) JsonPath.read(pool, "$.url")).endsWith("/coopera.html?k=" + token));
        assertEquals("$1,500.00", JsonPath.read(pool, "$.goalDisplay"));
        mvc.perform(get("/api/sessions/" + sid + "/pools")).andExpect(status().isUnauthorized());
        mvc.perform(in(get("/api/sessions/" + sid + "/pools/" + token + "/qr.png"))).andExpect(status().isOk());

        // La página pública: sin cookie.
        mvc.perform(get("/api/pool/" + token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Regalo de Ana"))
                .andExpect(jsonPath("$.raisedCentavos").value(0)).andExpect(jsonPath("$.demo").value(true));
        mvc.perform(get("/api/pool/clave-inventada")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/pool/" + token + "/gifts"), "{\"amountCentavos\":0}"))
                .andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/pool/" + token + "/gifts"), "{\"amountCentavos\":99999999999}"))
                .andExpect(status().isBadRequest());

        String gift = body(json(post("/api/pool/" + token + "/gifts"),
                "{\"amountCentavos\":20000,\"name\":\"Luis <b>\"}"));
        int number = JsonPath.read(gift, "$.number");
        assertEquals("$200.00", JsonPath.read(gift, "$.payment.amountDisplay"));
        assertEquals("PENDING", JsonPath.read(gift, "$.payment.status"));
        String base = "/api/pool/" + token + "/gifts/" + number;
        mvc.perform(get(base + "/qr.png")).andExpect(status().isOk());
        mvc.perform(get(base + "/receipt")).andExpect(status().isConflict());
        mvc.perform(get("/api/pool/" + token + "/gifts/7")).andExpect(status().isNotFound());

        // Una aportación sin pagar no cuenta.
        mvc.perform(get("/api/pool/" + token)).andExpect(jsonPath("$.raisedCentavos").value(0));

        mvc.perform(post(base + "/simulate-payment")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID"));
        String after = body(get("/api/pool/" + token));
        assertEquals(20000, (int) JsonPath.read(after, "$.raisedCentavos"));
        assertEquals(13, (int) JsonPath.read(after, "$.percent"));
        assertEquals(1, (int) JsonPath.read(after, "$.count"));
        String giver = JsonPath.read(after, "$.gifts[0].name");
        assertTrue(giver.startsWith("Luis") && !giver.contains("<"), giver);

        // Quien aportó se lleva su comprobante.
        String receipt = JsonPath.read(body(get(base + "/receipt")), "$.text");
        assertTrue(receipt.contains("$200.00 MXN") && receipt.contains("DEMOSTRACIÓN"), receipt);

        // A quien abrió la cooperacha le llega el aviso, y puede cerrarla.
        mvc.perform(in(get("/api/sessions/" + sid + "/insight"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("PAYMENT_RECEIVED"));
        // La lista que regresa ya no trae esta cooperacha. No se cuenta el total: otras clases de prueba
        // comparten el mismo servidor y pueden haber dejado abiertas las suyas.
        mvc.perform(in(delete("/api/sessions/" + sid + "/pools/" + token))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.token == '" + token + "')]").isEmpty());
        mvc.perform(get("/api/pool/" + token)).andExpect(status().isNotFound());
    }

    @Test
    void theStoreUnderstandsADictatedOrderAndWhoPaysGetsAReceipt() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        String shop = body(in(post("/api/sessions/" + sid + "/products"))
                .content("{\"name\":\"Tamal\",\"priceCentavos\":2200}"));
        String storeUrl = JsonPath.read(shop, "$.storeUrl");
        String token = storeUrl.substring(storeUrl.indexOf("t=") + 2);
        String tamal = JsonPath.read(shop, "$.products[?(@.name=='Tamal')].id").toString()
                .replaceAll("[\\[\\]\"]", "");

        // Dictar no cobra nada: solo dice qué se entendió.
        mvc.perform(json(post("/api/store/" + token + "/say"), "{\"text\":\"quiero tres tamales, por favor\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(tamal))
                .andExpect(jsonPath("$[0].quantity").value(3));
        mvc.perform(json(post("/api/store/" + token + "/say"), "{\"text\":\"una pizza\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(json(post("/api/store/clave-inventada/say"), "{\"text\":\"un tamal\"}"))
                .andExpect(status().isNotFound());

        String order = body(json(post("/api/store/" + token + "/orders"),
                "{\"items\":[{\"id\":\"" + tamal + "\",\"quantity\":3}]}"));
        String orderId = JsonPath.read(order, "$.id");
        String base = "/api/store/" + token + "/orders/" + orderId;
        mvc.perform(get(base + "/receipt")).andExpect(status().isConflict());
        mvc.perform(post(base + "/simulate-payment")).andExpect(status().isOk());
        String receipt = JsonPath.read(body(get(base + "/receipt")), "$.text");
        assertTrue(receipt.contains("$66.00 MXN por 3 Tamal") && receipt.contains("no es una factura"), receipt);

        // Lo mismo en una cuenta dividida.
        String bill = body(in(post("/api/sessions/" + sid + "/bills")).content("{\"billCentavos\":30000,"
                + "\"people\":3,\"includesMe\":true,\"concept\":\"cena\",\"names\":[\"Luis\",\"Ana\"]}"));
        String billToken = JsonPath.read(bill, "$.token");
        mvc.perform(post("/api/bill/" + billToken + "/parts/0/pay")).andExpect(status().isOk());
        mvc.perform(get("/api/bill/" + billToken + "/parts/0/receipt")).andExpect(status().isConflict());
        mvc.perform(post("/api/bill/" + billToken + "/parts/0/simulate-payment")).andExpect(status().isOk());
        mvc.perform(get("/api/bill/" + billToken + "/parts/0/receipt")).andExpect(status().isOk())
                .andExpect(jsonPath("$.amountDisplay").value("$100.00"));
    }
}
