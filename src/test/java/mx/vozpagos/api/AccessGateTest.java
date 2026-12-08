package mx.vozpagos.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** Demo pública: sin el código de acceso, la API no responde. */
// Servidor propio para esta clase: lo que deja una clase de prueba no debe verlo la siguiente.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.public.per-address=500", "vozpagos.public.per-hour=5000", "vozpagos.gateway.file=",
        "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=", "vozpagos.ai.mode=reglas",
        "VOZPAGOS_ACCESS_CODE=jurado-2026-demo"})
@AutoConfigureMockMvc
class AccessGateTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void withoutTheCodeOnlyStatusTheInterfaceAndTheWebhookAnswer() throws Exception {
        mvc.perform(get("/api/status")).andExpect(status().isOk())
                .andExpect(jsonPath("$.accessRequired").value(true));
        // La interfaz abre sin código: el archivo y la página sin «.html» (que se sirve con un forward).
        mvc.perform(get("/css/app.css")).andExpect(status().isOk());
        mvc.perform(get("/index")).andExpect(status().isOk());
        mvc.perform(post("/api/sessions")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/enrollment")).andExpect(status().isUnauthorized());
        // El webhook no pasa por esta puerta: tiene la suya (aquí, 404 porque la pasarela es la de demostración).
        mvc.perform(post("/api/webhooks/pey").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void theRightCodeOpensTheApiWithACookieThatIsNotTheCode() throws Exception {
        var cookieValue = mvc.perform(post("/api/access").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"jurado-2026-demo\"}"))
                .andExpect(status().isOk())
                .andExpect(cookie().httpOnly("vp_acceso", true))
                .andReturn().getResponse().getCookie("vp_acceso");
        org.junit.jupiter.api.Assertions.assertFalse(cookieValue.getValue().contains("jurado"));

        mvc.perform(get("/api/status").cookie(cookieValue))
                .andExpect(jsonPath("$.accessRequired").value(false));
        mvc.perform(post("/api/sessions").cookie(cookieValue)).andExpect(status().isOk());
        mvc.perform(post("/api/sessions").cookie(new jakarta.servlet.http.Cookie("vp_acceso", "inventada")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void wrongCodesAreRejectedAndThenSlowedDown() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/api/access").with(r -> { r.setRemoteAddr("203.0.113.9"); return r; })
                            .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"adivino" + i + "\"}"))
                    .andExpect(status().isUnauthorized());
        }
        // Ni el código correcto pasa mientras dura la pausa.
        mvc.perform(post("/api/access").with(r -> { r.setRemoteAddr("203.0.113.9"); return r; })
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"jurado-2026-demo\"}"))
                .andExpect(status().isTooManyRequests());
    }
}
