package mx.vozpagos.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
 * Catálogo, carrito, cuenta dividida y tienda pública. Corre con código de acceso para comprobar que la
 * tienda pública es lo único que queda abierto, y que no deja ver nada del negocio.
 */
// Servidor propio para esta clase: lo que deja una clase de prueba no debe verlo la siguiente.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.gateway.file=",
        "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=", "vozpagos.ai.mode=reglas",
        "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.public.per-address=500", "vozpagos.public.per-hour=5000", "VOZPAGOS_ACCESS_CODE=codigo-de-prueba-123"})
@AutoConfigureMockMvc
class ShopApiTest {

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
        return mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @Test
    void theShopSellsFromItsCatalogAndThePublicStoreOnlyCreatesCharges() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        // Sin código de acceso, el catálogo del negocio no se ve.
        mvc.perform(get("/api/sessions/" + sid + "/shop")).andExpect(status().isUnauthorized());

        String shop = body(in(post("/api/sessions/" + sid + "/products"))
                .content("{\"name\":\"Tamal\",\"priceCentavos\":2200}"));
        String tamal = JsonPath.read(shop, "$.products[?(@.name=='Tamal')].id").toString()
                .replaceAll("[\\[\\]\"]", "");
        String storeUrl = JsonPath.read(shop, "$.storeUrl");
        String token = storeUrl.substring(storeUrl.indexOf("t=") + 2);
        assertTrue(storeUrl.contains("/tienda.html?t="), storeUrl);

        // Carrito del negocio: 3 tamales = $66.00, aunque la página mande otra cosa.
        mvc.perform(in(post("/api/sessions/" + sid + "/cart"))
                        .content("{\"items\":[{\"id\":\"" + tamal + "\",\"quantity\":3,\"priceCentavos\":1}]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.amountCentavos").value(6600))
                .andExpect(jsonPath("$.concept").value("3 Tamal"));

        byte[] png = mvc.perform(in(get("/api/sessions/" + sid + "/shop/qr.png")).param("product", tamal))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertEquals('P', png[1]);

        // La tienda pública: sin cookie. Ve productos y precios, nada más.
        mvc.perform(get("/api/store/" + token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.demo").value(true))
                .andExpect(jsonPath("$.products[?(@.name=='Tamal')].priceDisplay").value("$22.00"));
        mvc.perform(get("/api/store/clave-inventada")).andExpect(status().isNotFound());

        // Pedido del cliente: 2 tamales + 10 % de propina = $48.40.
        String order = body(post("/api/store/" + token + "/orders").contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":[{\"id\":\"" + tamal + "\",\"quantity\":2}],\"tipPercent\":10}"));
        assertEquals("$48.40", JsonPath.read(order, "$.amountDisplay"));
        String orderId = JsonPath.read(order, "$.id");
        mvc.perform(get("/api/store/" + token + "/orders/" + orderId + "/qr.png")).andExpect(status().isOk());

        // Monto libre con nota: «el cliente paga X por un servicio».
        mvc.perform(post("/api/store/" + token + "/orders").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customCentavos\":25000,\"note\":\"Corte de cabello\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.amountDisplay").value("$250.00"))
                .andExpect(jsonPath("$.concept").value("Corte de cabello"));
        mvc.perform(post("/api/store/" + token + "/orders").contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":[]}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/store/" + token + "/orders").contentType(MediaType.APPLICATION_JSON)
                .content("{\"customCentavos\":99999999999}")).andExpect(status().isBadRequest());

        // Con la clave de la tienda no se puede consultar un cobro que no nació en ella.
        String other = JsonPath.read(body(in(post("/api/sessions/" + sid + "/charges"))
                .content("{\"amountCentavos\":5000,\"concept\":\"privado\"}")), "$.id");
        mvc.perform(get("/api/store/" + token + "/orders/" + other)).andExpect(status().isNotFound());

        // El cliente paga (simulado) y el negocio se entera solo.
        mvc.perform(post("/api/store/" + token + "/orders/" + orderId + "/simulate-payment"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
        mvc.perform(in(get("/api/sessions/" + sid + "/insight"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("PAYMENT_RECEIVED"));
    }

    @Test
    void aBillIsSharedByLinkAndEveryoneSeesWhoHasPaid() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        String bill = body(in(post("/api/sessions/" + sid + "/bills")).content("{\"billCentavos\":40000,"
                + "\"tipPercent\":10,\"people\":4,\"includesMe\":true,\"concept\":\"cena\","
                + "\"shares\":[13000,5000,13000],\"names\":[\"Luis\",\"Ana\",\"\"]}"));
        assertEquals("$440.00", JsonPath.read(bill, "$.totalDisplay"));
        assertEquals("$40.00", JsonPath.read(bill, "$.tipDisplay"));
        assertEquals("$130.00", JsonPath.read(bill, "$.mineDisplay"));
        assertEquals("Ana", JsonPath.read(bill, "$.parts[1].name"));
        assertEquals("Persona 3", JsonPath.read(bill, "$.parts[2].name"));
        String token = JsonPath.read(bill, "$.token");
        assertTrue(((String) JsonPath.read(bill, "$.url")).endsWith("/cuenta.html?c=" + token));

        // La página pública: sin cookie. Ve la cuenta y quién falta.
        mvc.perform(get("/api/bill/" + token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.paidCount").value(0))
                .andExpect(jsonPath("$.parts[1].amountDisplay").value("$50.00"));
        mvc.perform(get("/api/bill/clave-inventada")).andExpect(status().isNotFound());
        mvc.perform(get("/api/bill/" + token + "/parts/1")).andExpect(status().isNotFound());

        // Ana abre su parte: el monto es el que fijó quien armó la cuenta, y pedirlo dos veces no duplica.
        mvc.perform(post("/api/bill/" + token + "/parts/1/pay").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"qr\",\"amountCentavos\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.amountDisplay").value("$50.00"))
                .andExpect(jsonPath("$.name").value("Ana")).andExpect(jsonPath("$.code").value(true));
        String first = body(get("/api/bill/" + token + "/parts/1"));
        mvc.perform(post("/api/bill/" + token + "/parts/1/pay")).andExpect(status().isOk());
        assertEquals(first, body(get("/api/bill/" + token + "/parts/1")));
        mvc.perform(get("/api/bill/" + token + "/parts/1/qr.png")).andExpect(status().isOk());
        mvc.perform(post("/api/bill/" + token + "/parts/9/pay")).andExpect(status().isNotFound());

        // Paga (simulado): todos lo ven, y a quien cobra le llega el aviso con su nombre.
        mvc.perform(post("/api/bill/" + token + "/parts/1/simulate-payment"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
        mvc.perform(get("/api/bill/" + token)).andExpect(jsonPath("$.paidCount").value(1))
                .andExpect(jsonPath("$.parts[1].paid").value(true))
                .andExpect(jsonPath("$.parts[0].paid").value(false));
        mvc.perform(in(get("/api/sessions/" + sid + "/insight"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value("Te pagaron 50 pesos por cena · Ana."));

        // Quien cobra también puede sacar el código de una parte en su propia pantalla.
        mvc.perform(in(post("/api/sessions/" + sid + "/bills/" + token + "/parts/0/charge")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.amountCentavos").value(13000));
        mvc.perform(get("/api/sessions/" + sid + "/bills/" + token)).andExpect(status().isUnauthorized());
        mvc.perform(in(get("/api/sessions/" + sid + "/bills/" + token + "/qr.png"))).andExpect(status().isOk());

        mvc.perform(in(post("/api/sessions/" + sid + "/bills")).content("{\"billCentavos\":40000,\"people\":3,"
                + "\"includesMe\":true,\"shares\":[30000,30000]}")).andExpect(status().isUnprocessableEntity());
    }
}
