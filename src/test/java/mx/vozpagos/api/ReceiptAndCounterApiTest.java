package mx.vozpagos.api;

import static org.hamcrest.Matchers.containsString;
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

/** Comprobante compartible y resumen del modo mostrador, con la pasarela de demostración. */
// Servidor propio para esta clase: lo que deja una clase de prueba no debe verlo la siguiente.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.public.per-address=500", "vozpagos.public.per-hour=5000", "vozpagos.gateway.file=",
        "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=", "vozpagos.ai.mode=reglas"})
@AutoConfigureMockMvc
class ReceiptAndCounterApiTest {

    @Autowired
    private MockMvc mvc;

    private String say(String sid, String text) throws Exception {
        return mvc.perform(post("/api/sessions/" + sid + "/utterances").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"" + text + "\"}")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void aReceiptExistsOnlyForAPaidChargeAndSaysItIsADemo() throws Exception {
        String sid = JsonPath.read(mvc.perform(post("/api/sessions")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.sessionId");
        mvc.perform(get("/api/sessions/" + sid + "/counter")).andExpect(status().isOk())
                .andExpect(jsonPath("$.salesCount").value(0)).andExpect(jsonPath("$.pendingCount").value(0));

        say(sid, "cobra 150 pesos por tacos");
        String id = JsonPath.read(say(sid, "sí"), "$.charge.id");

        mvc.perform(get("/api/sessions/" + sid + "/charges/" + id + "/receipt")).andExpect(status().isConflict());
        mvc.perform(get("/api/sessions/" + sid + "/counter"))
                .andExpect(jsonPath("$.salesCount").value(0)).andExpect(jsonPath("$.pendingCount").value(1));

        mvc.perform(post("/api/sessions/" + sid + "/charges/" + id + "/simulate-payment")).andExpect(status().isOk());

        mvc.perform(get("/api/sessions/" + sid + "/charges/" + id + "/receipt")).andExpect(status().isOk())
                .andExpect(jsonPath("$.demo").value(true))
                .andExpect(jsonPath("$.concept").value("tacos"))
                .andExpect(jsonPath("$.text").value(containsString("$150.00 MXN por tacos")))
                .andExpect(jsonPath("$.text").value(containsString("DEMOSTRACIÓN")))
                .andExpect(jsonPath("$.text").value(containsString("no es una factura")));
        mvc.perform(get("/api/sessions/" + sid + "/counter"))
                .andExpect(jsonPath("$.salesCount").value(1)).andExpect(jsonPath("$.pendingCount").value(0))
                .andExpect(jsonPath("$.totalDisplay").value("$150.00"));

        // El comprobante de un cobro ajeno o inexistente no se entrega.
        mvc.perform(get("/api/sessions/" + sid + "/charges/no-existe/receipt")).andExpect(status().isNotFound());
    }
}
