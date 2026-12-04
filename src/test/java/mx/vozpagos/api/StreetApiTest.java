package mx.vozpagos.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Lo del día a día en la calle: la pantalla del vendedor, el código por mesa, «tu pedido está listo», la
 * nota del pedido, abrir y cerrar la tienda, la cuenta de fiado por link y las ventas en efectivo.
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
class StreetApiTest {

    @Autowired
    private MockMvc mvc;
    private Cookie cookie;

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
    void theSellerSeesOnHisOwnScreenWhatWasPaidThroughHisCode() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        String elote = product(sid, "Elote", 3000);
        String store = "/api/store/" + storeToken(sid);

        String team = body(in(post("/api/sessions/" + sid + "/sellers")).content("{\"name\":\"Beto\"}"));
        String beto = JsonPath.read(team, "$[?(@.name=='Beto')].id").toString().replaceAll("[\\[\\]\"]", "");
        String deskUrl = JsonPath.read(team, "$[?(@.name=='Beto')].deskUrl").toString().replaceAll("[\\[\\]\"\\\\]", "");
        String key = deskUrl.substring(deskUrl.indexOf("s=") + 2);
        // La clave de su pantalla no es la que va en su código de la tienda.
        assertTrue(deskUrl.contains("/vendedor.html?s=") && !key.equals(beto) && key.length() == 24, deskUrl);
        String desk = "/api/seller/" + key;

        // Sin código de acceso, y sin ventas todavía.
        mvc.perform(get(desk)).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Beto"))
                .andExpect(jsonPath("$.todayCount").value(0)).andExpect(jsonPath("$.sales.length()").value(0));
        mvc.perform(get(desk + "/qr.png")).andExpect(status().isOk());
        mvc.perform(get("/api/seller/" + beto)).andExpect(status().isNotFound());
        mvc.perform(get("/api/seller/clave-inventada")).andExpect(status().isNotFound());

        // Un pedido por su código, con mesa y nota. Mientras no se pague, sale como «esperando».
        String order = body(json(post(store + "/orders"), "{\"items\":[{\"id\":\"" + elote + "\",\"quantity\":2}],"
                + "\"name\":\"Rosa\",\"seller\":\"" + beto + "\",\"place\":\"Mesa 4 <b>\",\"comment\":\"sin chile\"}"));
        String orderId = JsonPath.read(order, "$.id");
        assertEquals("Mesa 4 b", JsonPath.read(order, "$.place"));
        assertFalse((boolean) JsonPath.read(order, "$.ready"));
        mvc.perform(get(desk)).andExpect(jsonPath("$.todayCount").value(0))
                .andExpect(jsonPath("$.sales[0].status").value("PENDING"));
        // No puede marcar entregado lo que no se ha pagado.
        mvc.perform(post(desk + "/orders/" + orderId + "/delivered")).andExpect(jsonPath("$.sales[0].delivered").value(false));

        mvc.perform(post(store + "/orders/" + orderId + "/simulate-payment")).andExpect(status().isOk());
        mvc.perform(get(desk)).andExpect(jsonPath("$.todayCount").value(1))
                .andExpect(jsonPath("$.todayDisplay").value("$60.00"))
                .andExpect(jsonPath("$.sales[0].status").value("PAID")).andExpect(jsonPath("$.sales[0].name").value("Rosa"))
                .andExpect(jsonPath("$.sales[0].place").value("Mesa 4 b")).andExpect(jsonPath("$.sales[0].note").value("sin chile"))
                .andExpect(jsonPath("$.sales[0].concept").value("2 Elote"));

        // El negocio lo ve en su fila con mesa y nota, y avisa que está listo.
        String q = "$[?(@.id=='" + orderId + "')]";
        mvc.perform(in(get("/api/sessions/" + sid + "/orders"))).andExpect(jsonPath(q + ".place").value("Mesa 4 b"))
                .andExpect(jsonPath(q + ".note").value("sin chile")).andExpect(jsonPath(q + ".ready").value(false));
        mvc.perform(in(post("/api/sessions/" + sid + "/orders/" + orderId + "/ready")))
                .andExpect(jsonPath(q + ".ready").value(true));
        mvc.perform(get(store + "/orders/" + orderId)).andExpect(jsonPath("$.ready").value(true))
                .andExpect(jsonPath("$.delivered").value(false));
        mvc.perform(post("/api/sessions/" + sid + "/orders/" + orderId + "/ready")).andExpect(status().isUnauthorized());

        // La hoja de ventas trae mesa y nota.
        String sheet = mvc.perform(in(get("/api/sessions/" + sid + "/sales.csv"))).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertTrue(sheet.contains("Folio,Lugar,Nota"), sheet);
        assertTrue(sheet.contains(",Mesa 4 b,sin chile"), sheet);

        // Con su clave no entrega pedidos de otro vendedor.
        String other = body(in(post("/api/sessions/" + sid + "/sellers")).content("{\"name\":\"Caro\"}"));
        String caroUrl = JsonPath.read(other, "$[?(@.name=='Caro')].deskUrl").toString().replaceAll("[\\[\\]\"\\\\]", "");
        mvc.perform(post("/api/seller/" + caroUrl.substring(caroUrl.indexOf("s=") + 2) + "/orders/" + orderId + "/delivered"))
                .andExpect(status().isNotFound());
        // El suyo sí: sale de la fila del negocio.
        mvc.perform(post(desk + "/orders/" + orderId + "/delivered")).andExpect(jsonPath("$.sales[0].delivered").value(true));
        mvc.perform(in(get("/api/sessions/" + sid + "/orders"))).andExpect(jsonPath(q).isEmpty());

        // El código de mesa es la tienda con el nombre de la mesa.
        mvc.perform(in(get("/api/sessions/" + sid + "/shop/qr.png").param("place", "Mesa 4"))).andExpect(status().isOk());
    }

    @Test
    void aClosedStoreShowsTheMenuButTakesNoOrders() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        String agua = product(sid, "Agua fresca", 2000);
        String store = "/api/store/" + storeToken(sid);
        String items = "{\"items\":[{\"id\":\"" + agua + "\",\"quantity\":1}]}";
        try {
            mvc.perform(get(store)).andExpect(jsonPath("$.closed").value(false));
            mvc.perform(in(post("/api/sessions/" + sid + "/shop/open")).content("{\"open\":false}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.open").value(false));
            mvc.perform(get(store)).andExpect(jsonPath("$.closed").value(true))
                    .andExpect(jsonPath("$.products[?(@.name=='Agua fresca')]").exists());
            mvc.perform(json(post(store + "/orders"), items)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error").value("La tienda está cerrada en este momento. Vuelve más tarde."));
            mvc.perform(json(post("/api/sessions/" + sid + "/shop/open"), "{\"open\":true}")).andExpect(status().isUnauthorized());
        } finally {
            // Las otras pruebas comparten esta tienda: se deja abierta.
            mvc.perform(in(post("/api/sessions/" + sid + "/shop/open")).content("{\"open\":true}"))
                    .andExpect(jsonPath("$.open").value(true));
        }
        mvc.perform(json(post(store + "/orders"), items)).andExpect(status().isOk());
    }

    @Test
    void whoOwesPaysOrPaysPartOfTheirTabFromALink() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        String book = body(in(post("/api/sessions/" + sid + "/tabs")).content("{\"name\":\"Rosa Link\",\"amountCentavos\":8000}"));
        String tab = JsonPath.read(book, "$.tabs[?(@.name=='Rosa Link')].id").toString().replaceAll("[\\[\\]\"]", "");
        String base = "/api/sessions/" + sid + "/tabs/" + tab;

        mvc.perform(post(base + "/share")).andExpect(status().isUnauthorized());
        String link = body(in(post(base + "/share")));
        String url = JsonPath.read(link, "$.url");
        assertTrue(((String) JsonPath.read(link, "$.text")).startsWith("Rosa Link, tu cuenta va en $80.00."));
        String token = url.substring(url.indexOf("f=") + 2);
        assertTrue(url.contains("/debe.html?f=") && token.length() == 24, url);
        // El link es el mismo cada vez.
        assertEquals(url, JsonPath.read(body(in(post(base + "/share"))), "$.url"));
        String pub = "/api/tab/" + token;

        // Sin código de acceso: solo esa cuenta.
        mvc.perform(get(pub)).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Rosa Link"))
                .andExpect(jsonPath("$.balanceDisplay").value("$80.00")).andExpect(jsonPath("$.settled").value(false))
                .andExpect(jsonPath("$.payment").doesNotExist());
        mvc.perform(get("/api/tab/" + tab)).andExpect(status().isNotFound());

        // Nunca más de lo que debe.
        mvc.perform(json(post(pub + "/payments"), "{\"amountCentavos\":9000}")).andExpect(status().isBadRequest());
        String abono = body(json(post(pub + "/payments"), "{\"amountCentavos\":3000}"));
        String abonoId = JsonPath.read(abono, "$.id");
        assertEquals("$30.00", JsonPath.read(abono, "$.amountDisplay"));
        // Con un cobro esperando, no se generan más: se paga ese.
        assertEquals(abonoId, JsonPath.read(body(json(post(pub + "/payments"), "{}")), "$.id"));
        mvc.perform(get(pub)).andExpect(jsonPath("$.payment.id").value(abonoId));
        mvc.perform(get(pub + "/payments/" + abonoId + "/qr.png")).andExpect(status().isOk());
        mvc.perform(get(pub + "/payments/" + abonoId + "/receipt")).andExpect(status().isConflict());
        mvc.perform(get(pub + "/payments/cobro-de-otro")).andExpect(status().isNotFound());

        mvc.perform(post(pub + "/payments/" + abonoId + "/simulate-payment")).andExpect(jsonPath("$.status").value("PAID"));
        mvc.perform(get(pub)).andExpect(jsonPath("$.balanceDisplay").value("$50.00"))
                .andExpect(jsonPath("$.payment").doesNotExist());
        mvc.perform(get(pub + "/payments/" + abonoId + "/receipt")).andExpect(status().isOk());

        // El resto, completo: la cuenta se cierra y el link lo dice.
        String rest = JsonPath.read(body(json(post(pub + "/payments"), "{}")), "$.id");
        mvc.perform(post(pub + "/payments/" + rest + "/simulate-payment")).andExpect(jsonPath("$.amountDisplay").value("$50.00"));
        mvc.perform(get(pub)).andExpect(jsonPath("$.settled").value(true)).andExpect(jsonPath("$.name").value("Rosa Link"));
        mvc.perform(json(post(pub + "/payments"), "{}")).andExpect(status().isNotFound());
        mvc.perform(get(pub + "/payments/" + rest)).andExpect(jsonPath("$.status").value("PAID"));
        mvc.perform(in(get("/api/sessions/" + sid + "/tabs"))).andExpect(jsonPath("$.tabs[?(@.name=='Rosa Link')]").isEmpty());
    }

    @Test
    void cashSalesGoToTheSheetAndCanBeUndone() throws Exception {
        String sid = JsonPath.read(body(in(post("/api/sessions"))), "$.sessionId");
        String pan = product(sid, "Concha", 1500);
        mvc.perform(in(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/sessions/" + sid + "/products/" + pan + "/stock")).content("{\"stock\":10}")).andExpect(status().isOk());
        String base = "/api/sessions/" + sid + "/cash";

        mvc.perform(json(post(base), "{\"amountCentavos\":8000}")).andExpect(status().isUnauthorized());
        mvc.perform(in(post(base)).content("{}")).andExpect(status().isBadRequest());
        mvc.perform(in(post(base)).content("{\"amountCentavos\":0}")).andExpect(status().is4xxClientError());
        String loose = body(in(post(base)).content("{\"amountCentavos\":8000,\"concept\":\"tacos =1+1\"}"));
        assertEquals("$80.00", JsonPath.read(loose, "$.amountDisplay"));

        // Productos: el total lo pone el catálogo y bajan de existencias al momento.
        String cart = body(in(post(base)).content("{\"amountCentavos\":1,\"items\":[{\"id\":\"" + pan + "\",\"quantity\":3}]}"));
        assertEquals("$45.00", JsonPath.read(cart, "$.amountDisplay"));
        assertEquals("3 Concha", JsonPath.read(cart, "$.concept"));
        String cartId = JsonPath.read(cart, "$.id");
        mvc.perform(in(get("/api/sessions/" + sid + "/shop")))
                .andExpect(jsonPath("$.products[?(@.name=='Concha')].stock").value(7));
        mvc.perform(in(post(base)).content("{\"items\":[{\"id\":\"" + pan + "\",\"quantity\":8}]}"))
                .andExpect(status().is4xxClientError());

        String sheet = mvc.perform(in(get("/api/sessions/" + sid + "/sales.csv"))).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertTrue(sheet.contains(",80.00,tacos =1+1,Efectivo,"), sheet);
        assertTrue(sheet.contains(",45.00,3 Concha,Efectivo,"), sheet);

        // Deshacer regresa las piezas y la saca de la hoja.
        mvc.perform(in(delete(base + "/" + cartId))).andExpect(status().isOk());
        mvc.perform(in(delete(base + "/" + cartId))).andExpect(status().isNotFound());
        mvc.perform(in(get("/api/sessions/" + sid + "/shop")))
                .andExpect(jsonPath("$.products[?(@.name=='Concha')].stock").value(10));
        sheet = mvc.perform(in(get("/api/sessions/" + sid + "/sales.csv"))).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertFalse(sheet.contains(",45.00,3 Concha,Efectivo,"), sheet);
    }
}
