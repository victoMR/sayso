package mx.vozpagos.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * El día a día del negocio: pedidos por entregar, existencias, vendedores, sellos, anticipos, abonos y la
 * hoja de ventas. Corre con código de acceso: lo del negocio no se ve desde la tienda pública.
 */
// Servidor propio para esta clase: lo que deja una clase de prueba no debe verlo la siguiente.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.gateway.file=",
        "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=", "vozpagos.ai.mode=reglas",
        "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=",
        "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.public.per-address=500", "vozpagos.public.per-hour=5000",
        "VOZPAGOS_ACCESS_CODE=codigo-de-prueba-123"})
@AutoConfigureMockMvc
class DeskApiTest {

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
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String content) {
        return request.contentType(MediaType.APPLICATION_JSON).content(content);
    }

    private String product(String sid, String name, int price) throws Exception {
        String shop = body(in(post("/api/sessions/" + sid + "/products"))
                .content("{\"name\":\"" + name + "\",\"priceCentavos\":" + price + "}"));
        return JsonPath.read(shop, "$.products[?(@.name=='" + name + "')].id").toString().replaceAll("[\\[\\]\"]", "");
    }

    private String storeToken(String sid) throws Exception {
        String url = JsonPath.read(body(in(get("/api/sessions/" + sid + "/shop"))), "$.storeUrl");
        return url.substring(url.indexOf("t=") + 2);
    }

    @Test
    void aStoreOrderGoesToTheQueueWithItsSellerAndLowersStock() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        String tamal = product(sid, "Tamal verde", 2200);
        String token = storeToken(sid);
        String store = "/api/store/" + token;

        // Existencias: quedan 3.
        mvc.perform(in(put("/api/sessions/" + sid + "/products/" + tamal + "/stock")).content("{\"stock\":3}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.products[?(@.name=='Tamal verde')].stock").value(3));
        mvc.perform(in(put("/api/sessions/" + sid + "/products/" + tamal + "/stock")).content("{\"stock\":-1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(json(put("/api/sessions/" + sid + "/products/" + tamal + "/stock"), "{\"stock\":50}"))
                .andExpect(status().isUnauthorized());

        // Un vendedor con su propio código.
        String team = body(in(post("/api/sessions/" + sid + "/sellers")).content("{\"name\":\"Luis\"}"));
        String luis = JsonPath.read(team, "$[0].id");
        assertTrue(((String) JsonPath.read(team, "$[0].url")).endsWith("/tienda.html?t=" + token + "&v=" + luis));
        mvc.perform(in(get("/api/sessions/" + sid + "/sellers/" + luis + "/qr.png"))).andExpect(status().isOk());
        mvc.perform(get("/api/sessions/" + sid + "/sellers")).andExpect(status().isUnauthorized());
        mvc.perform(get(store).param("v", luis)).andExpect(jsonPath("$.seller").value("Luis"))
                .andExpect(jsonPath("$.products[?(@.name=='Tamal verde')].stock").value(3));
        mvc.perform(get(store).param("v", "inventado")).andExpect(jsonPath("$.seller").doesNotExist());

        // No se vende más de lo que hay.
        mvc.perform(json(post(store + "/orders"), "{\"items\":[{\"id\":\"" + tamal + "\",\"quantity\":4}]}"))
                .andExpect(status().is4xxClientError()).andExpect(jsonPath("$.error").value("Solo quedan 3 de Tamal verde."));

        // Ana pide 2 por el código de Luis.
        String order = body(json(post(store + "/orders"), "{\"items\":[{\"id\":\"" + tamal
                + "\",\"quantity\":2}],\"name\":\"Ana\",\"seller\":\"" + luis + "\"}"));
        String orderId = JsonPath.read(order, "$.id");
        int number = JsonPath.read(order, "$.number");
        assertTrue(number >= 1);
        assertEquals("Ana", JsonPath.read(order, "$.name"));

        // Sin pagar: ni fila, ni venta del vendedor, ni existencias de menos.
        mvc.perform(in(get("/api/sessions/" + sid + "/orders")))
                .andExpect(jsonPath("$[?(@.id=='" + orderId + "')]").isEmpty());
        mvc.perform(in(get("/api/sessions/" + sid + "/sellers"))).andExpect(jsonPath("$[0].todayCount").value(0));
        mvc.perform(in(get("/api/sessions/" + sid + "/shop")))
                .andExpect(jsonPath("$.products[?(@.name=='Tamal verde')].stock").value(3));

        mvc.perform(post(store + "/orders/" + orderId + "/simulate-payment")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID")).andExpect(jsonPath("$.delivered").value(false));
        mvc.perform(in(get("/api/sessions/" + sid + "/orders")))
                .andExpect(jsonPath("$[?(@.id=='" + orderId + "')].number").value(number))
                .andExpect(jsonPath("$[?(@.id=='" + orderId + "')].name").value("Ana"))
                .andExpect(jsonPath("$[?(@.id=='" + orderId + "')].concept").value("2 Tamal verde"));
        mvc.perform(in(get("/api/sessions/" + sid + "/sellers"))).andExpect(jsonPath("$[0].todayCount").value(1))
                .andExpect(jsonPath("$[0].todayDisplay").value("$44.00"));
        mvc.perform(in(get("/api/sessions/" + sid + "/shop")))
                .andExpect(jsonPath("$.products[?(@.name=='Tamal verde')].stock").value(1));
        mvc.perform(get("/api/sessions/" + sid + "/orders")).andExpect(status().isUnauthorized());

        // La hoja de ventas: una venta por renglón, con vendedor y cliente.
        var csv = mvc.perform(in(get("/api/sessions/" + sid + "/sales.csv"))).andExpect(status().isOk()).andReturn()
                .getResponse();
        String sheet = csv.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(csv.getHeader("Content-Disposition").contains("ventas-sayso-"));
        assertTrue(sheet.contains("Fecha,Hora,Monto,Concepto"), sheet);
        assertTrue(sheet.contains(",44.00,2 Tamal verde,Código QR,Luis,Ana," + number + ","), sheet);
        mvc.perform(get("/api/sessions/" + sid + "/sales.csv")).andExpect(status().isUnauthorized());

        // Entregado: sale de la fila y quien pagó lo ve.
        mvc.perform(in(post("/api/sessions/" + sid + "/orders/" + orderId + "/delivered")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id=='" + orderId + "')]").isEmpty());
        mvc.perform(get(store + "/orders/" + orderId)).andExpect(jsonPath("$.delivered").value(true));
    }

    @Test
    void whatACustomerTypesIsNeverReadAsAFormula() {
        assertEquals("'=1+1", DeskController.cell("=1+1"));
        assertEquals("\"'+52 55, casa\"", DeskController.cell("+52 55, casa"));
        assertEquals("Torta", DeskController.cell(" Torta\n"));
    }

    @Test
    void stampsComeFromPaidOrdersAndTheRewardIsRedeemedOnce() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        String cafe = product(sid, "Latte", 4500);
        String store = "/api/store/" + storeToken(sid);

        mvc.perform(get(store)).andExpect(jsonPath("$.loyalty").doesNotExist());
        mvc.perform(post(store + "/cards")).andExpect(status().is4xxClientError());
        mvc.perform(in(post("/api/sessions/" + sid + "/loyalty")).content("{\"goal\":1,\"reward\":\"x\"}"))
                .andExpect(status().is4xxClientError());
        mvc.perform(in(post("/api/sessions/" + sid + "/loyalty")).content("{\"goal\":2,\"reward\":\"un latte gratis\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));
        mvc.perform(get(store)).andExpect(jsonPath("$.loyalty.goal").value(2))
                .andExpect(jsonPath("$.loyalty.reward").value("un latte gratis"));

        String card = JsonPath.read(body(post(store + "/cards")), "$.token");
        String items = "\"items\":[{\"id\":\"" + cafe + "\",\"quantity\":1}],\"card\":\"" + card + "\"";

        // Primer latte: el sello llega al pagar, no al pedir.
        String first = JsonPath.read(body(json(post(store + "/orders"), "{" + items + "}")), "$.id");
        mvc.perform(get(store + "/cards/" + card)).andExpect(jsonPath("$.stamps").value(0));
        mvc.perform(post(store + "/orders/" + first + "/simulate-payment")).andExpect(status().isOk());
        mvc.perform(get(store + "/cards/" + card)).andExpect(jsonPath("$.stamps").value(1))
                .andExpect(jsonPath("$.ready").value(false));
        mvc.perform(post(store + "/cards/" + card + "/redeem")).andExpect(status().is4xxClientError());

        // Un monto suelto, sin producto, no da sello.
        String loose = JsonPath.read(body(json(post(store + "/orders"),
                "{\"customCentavos\":100,\"card\":\"" + card + "\"}")), "$.id");
        mvc.perform(post(store + "/orders/" + loose + "/simulate-payment")).andExpect(status().isOk());
        mvc.perform(get(store + "/cards/" + card)).andExpect(jsonPath("$.stamps").value(1));

        String second = JsonPath.read(body(json(post(store + "/orders"), "{" + items + "}")), "$.id");
        mvc.perform(post(store + "/orders/" + second + "/simulate-payment")).andExpect(status().isOk());
        mvc.perform(get(store + "/cards/" + card)).andExpect(jsonPath("$.stamps").value(2))
                .andExpect(jsonPath("$.ready").value(true));

        String redeemed = body(post(store + "/cards/" + card + "/redeem"));
        assertEquals(0, (int) JsonPath.read(redeemed, "$.stamps"));
        assertEquals(1, (int) JsonPath.read(redeemed, "$.redeemed"));
        assertFalse(((String) JsonPath.read(redeemed, "$.redeemedAt")).isBlank());
        mvc.perform(post(store + "/cards/" + card + "/redeem")).andExpect(status().is4xxClientError());
        mvc.perform(get(store + "/cards/tarjeta-inventada")).andExpect(status().isNotFound());

        mvc.perform(in(get("/api/sessions/" + sid + "/loyalty"))).andExpect(jsonPath("$.cards").value(1))
                .andExpect(jsonPath("$.redeemed").value(1));
        mvc.perform(in(delete("/api/sessions/" + sid + "/loyalty"))).andExpect(jsonPath("$.active").value(false));
        mvc.perform(get(store)).andExpect(jsonPath("$.loyalty").doesNotExist());
    }

    @Test
    void aDepositLinkChargesAFixedAmountAndOnlyTheBusinessSeesWhoBooked() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        String deposit = body(in(post("/api/sessions/" + sid + "/pools"))
                .content("{\"title\":\"Corte de cabello\",\"fixedCentavos\":10000}"));
        String token = JsonPath.read(deposit, "$.token");
        assertTrue(((String) JsonPath.read(deposit, "$.url")).endsWith("/aparta.html?k=" + token));
        assertEquals("$100.00", JsonPath.read(deposit, "$.fixedDisplay"));

        mvc.perform(json(post("/api/pool/" + token + "/gifts"), "{\"amountCentavos\":1}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("Escribe tu nombre para apartar."));
        // El monto lo fija el negocio: lo que mande la página no cuenta.
        String gift = body(json(post("/api/pool/" + token + "/gifts"),
                "{\"amountCentavos\":1,\"name\":\"Ana\",\"note\":\"sábado 4 pm\"}"));
        assertEquals("$100.00", JsonPath.read(gift, "$.payment.amountDisplay"));
        mvc.perform(post("/api/pool/" + token + "/gifts/0/simulate-payment")).andExpect(status().isOk());

        // Público: cuántos apartaron, no quiénes.
        mvc.perform(get("/api/pool/" + token)).andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.gifts.length()").value(0)).andExpect(jsonPath("$.fixedCentavos").value(10000));
        String mine = body(in(get("/api/sessions/" + sid + "/pools")));
        assertEquals("Ana", JsonPath.read(mine, "$[0].gifts[0].name"));
        assertEquals("sábado 4 pm", JsonPath.read(mine, "$[0].gifts[0].note"));
    }

    @Test
    void aTabIsPaidInPartsWithACodeOrInCash() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        String book = body(in(post("/api/sessions/" + sid + "/tabs")).content("{\"name\":\"Luis\",\"amountCentavos\":8000}"));
        String tab = JsonPath.read(book, "$.tabs[0].id");
        String base = "/api/sessions/" + sid + "/tabs/" + tab;

        mvc.perform(in(post(base + "/charge")).content("{\"amountCentavos\":9000}")).andExpect(status().isBadRequest());
        String charge = body(in(post(base + "/charge")).content("{\"amountCentavos\":5000}"));
        assertEquals(5000, (int) JsonPath.read(charge, "$.amountCentavos"));
        assertEquals("abono · Luis", JsonPath.read(charge, "$.concept"));
        String chargeId = JsonPath.read(charge, "$.id");
        mvc.perform(in(post("/api/sessions/" + sid + "/charges/" + chargeId + "/simulate-payment")))
                .andExpect(status().isOk());
        mvc.perform(in(get("/api/sessions/" + sid + "/tabs"))).andExpect(jsonPath("$.totalDisplay").value("$30.00"));

        mvc.perform(in(post(base + "/payments")).content("{\"amountCentavos\":5000}")).andExpect(status().is4xxClientError());
        mvc.perform(in(post(base + "/payments")).content("{\"amountCentavos\":1000}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalDisplay").value("$20.00"));
        mvc.perform(in(post(base + "/payments")).content("{\"amountCentavos\":2000}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.tabs.length()").value(0));
    }
}
