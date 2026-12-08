package mx.vozpagos.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

/** Direcciones sin «.html»: la página abre sin la extensión y los enlaces viejos pasan a la limpia. */
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.gateway.file=", "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=",
        "vozpagos.ai.mode=reglas"})
@AutoConfigureMockMvc
class CleanUrlsTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void laPaginaSinExtensionAbreElHtml() throws Exception {
        mvc.perform(get("/entrar")).andExpect(forwardedUrl("/entrar.html"));
        mvc.perform(get("/privacidad")).andExpect(forwardedUrl("/privacidad.html"));
    }

    @Test
    void elEnlaceViejoConExtensionPasaALaDireccionLimpiaConserandoLaConsulta() throws Exception {
        mvc.perform(get("/entrar.html")).andExpect(status().isFound()).andExpect(header().string("Location", "/entrar"));
        mvc.perform(get("/tienda.html").queryParam("t", "abc").queryParam("v", "1"))
                .andExpect(status().isFound()).andExpect(header().string("Location", "/tienda?t=abc&v=1"));
        mvc.perform(get("/index.html")).andExpect(status().isFound()).andExpect(header().string("Location", "/"));
    }

    @Test
    void loQueNoEsUnaPaginaSigueComoEstaba() throws Exception {
        mvc.perform(get("/noexiste")).andExpect(status().isNotFound());
        mvc.perform(get("/noexiste.html")).andExpect(status().isNotFound());
        mvc.perform(get("/css/app.css")).andExpect(status().isOk());
        mvc.perform(get("/api/health")).andExpect(status().isOk());
        // Solo se limpian las lecturas: un POST a una página no se redirige.
        mvc.perform(post("/entrar.html")).andExpect(status().is4xxClientError());
    }
}
