package mx.vozpagos.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** Arranca la aplicación completa (modo demo) y recorre lo básico de la API. */
// Servidor propio para esta clase: lo que deja una clase de prueba no debe verlo la siguiente.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.public.per-address=500", "vozpagos.public.per-hour=5000", "vozpagos.gateway.file=",
        "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file="})
@AutoConfigureMockMvc
class ApiSmokeTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void statusReportsDemoMode() throws Exception {
        mvc.perform(get("/api/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voiceMode").value("fake"))
                .andExpect(jsonPath("$.gateway").value("mock"));
    }

    @Test
    void sessionStartsWithBalanceAndAnswersUtterances() throws Exception {
        String body = mvc.perform(post("/api/sessions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("IDLE"))
                .andExpect(jsonPath("$.balanceCentavos").value(1_250_000))
                .andReturn().getResponse().getContentAsString();
        String sessionId = com.jayway.jsonpath.JsonPath.read(body, "$.sessionId");

        mvc.perform(post("/api/sessions/" + sessionId + "/utterances")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"quiero cobrar 80 pesos\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("AWAITING_CHARGE_CONFIRMATION"));
    }

    @Test
    void unknownSessionIsNotFound() throws Exception {
        mvc.perform(post("/api/sessions/no-existe/utterances")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"saldo\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void enrollmentRequiresConsent() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/enrollment")
                        .file("audio", new byte[] {1, 2, 3})
                        .param("consent", "false"))
                .andExpect(status().isBadRequest());
    }
}
