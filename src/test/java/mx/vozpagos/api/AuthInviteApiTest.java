package mx.vozpagos.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Demo pública con inicio de sesión: crear cuenta pide el código de la demo (el «código de invitación») y
 * quien entra con su cuenta ya no tiene que escribirlo.
 */
// Servidor propio para esta clase: lo que deja una clase de prueba no debe verlo la siguiente.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.gateway.file=", "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=",
        "vozpagos.ai.mode=reglas", "vozpagos.accounts.file=", "vozpagos.login.required=true",
        "VOZPAGOS_ACCESS_CODE=jurado-2026-demo"})
@AutoConfigureMockMvc
class AuthInviteApiTest {

    /** Contraseña de prueba: solo existe aquí. */
    private static final String PASSWORD = "mostrador-de-prueba-7";

    @Autowired
    private MockMvc mvc;

    private static String account(String email, String invite) {
        return "{\"name\":\"Jurado\",\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\""
                + (invite == null ? "" : ",\"invite\":\"" + invite + "\"") + "}";
    }

    @Test
    void crearCuentaPideElCodigoDeInvitacion() throws Exception {
        mvc.perform(get("/api/auth/me")).andExpect(jsonPath("$.inviteRequired").value(true));

        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(account("uno@ejemplo.mx", null)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("invite"));
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(account("uno@ejemplo.mx", "no-es-el-codigo")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("invite"));
        // Sin el código no quedó ninguna cuenta con la que entrar.
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"uno@ejemplo.mx\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void quienEntraConSuCuentaNoVuelveAEscribirElCodigo() throws Exception {
        Cookie session = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(account("dos@ejemplo.mx", "jurado-2026-demo")))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(LoginGate.COOKIE);

        mvc.perform(get("/api/status").cookie(session)).andExpect(jsonPath("$.accessRequired").value(false));
        mvc.perform(post("/api/sessions").cookie(session)).andExpect(status().isOk());

        // El código solo, sin cuenta, ya no abre la app.
        Cookie access = AccessGate.cookieFor("jurado-2026-demo");
        mvc.perform(post("/api/sessions").cookie(access)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.login").value(true));
    }
}
