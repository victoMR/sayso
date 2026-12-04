package mx.vozpagos.api;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Inicio de sesión: sin cuenta la app no responde, las validaciones dicen qué campo, y salir cierra. */
// Servidor propio para esta clase: lo que deja una clase de prueba no debe verlo la siguiente.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.gateway.file=", "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=",
        "vozpagos.ai.mode=reglas", "vozpagos.accounts.file=", "vozpagos.login.required=true"})
@AutoConfigureMockMvc
class AuthApiTest {

    /** Contraseña de prueba: solo existe aquí. */
    private static final String PASSWORD = "mostrador-de-prueba-7";

    @Autowired
    private MockMvc mvc;

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String content) {
        return request.contentType(MediaType.APPLICATION_JSON).content(content);
    }

    private static String account(String name, String email, String password) {
        return "{\"name\":\"" + name + "\",\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    private static String credentials(String email, String password) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    private Cookie register(String email) throws Exception {
        return mvc.perform(json(post("/api/auth/register"), account("Ana López", email, PASSWORD)))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(LoginGate.COOKIE);
    }

    @Test
    void sinSesionLaAppNoRespondePeroLoPublicoSi() throws Exception {
        mvc.perform(post("/api/sessions")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.login").value(true))
                .andExpect(jsonPath("$.error").value("Inicia sesión para continuar."));
        mvc.perform(get("/api/sessions/x/tabs")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/sessions").cookie(new Cookie(LoginGate.COOKIE, "inventada")))
                .andExpect(status().isUnauthorized());

        mvc.perform(get("/api/status")).andExpect(status().isOk());
        mvc.perform(get("/api/health")).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me")).andExpect(status().isOk())
                .andExpect(jsonPath("$.required").value(true))
                .andExpect(jsonPath("$.signedIn").value(false))
                .andExpect(jsonPath("$.inviteRequired").value(false))
                .andExpect(jsonPath("$.email").doesNotExist());
        // La tienda que abre quien paga no pide cuenta: responde que esa tienda no existe, no 401.
        mvc.perform(get("/api/store/no-existe")).andExpect(status().isNotFound());
    }

    @Test
    void crearCuentaAbreLaAppYLaCookieNoSePuedeLeerDesdeLaPagina() throws Exception {
        MockHttpServletResponse response = mvc.perform(json(post("/api/auth/register"),
                        account("  Ana   López ", "Ana@Ejemplo.mx", PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Ana López"))
                .andExpect(jsonPath("$.email").value("ana@ejemplo.mx"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andReturn().getResponse();
        Cookie session = response.getCookie(LoginGate.COOKIE);
        assertThat(session).isNotNull();
        assertThat(response.getHeader("Set-Cookie")).contains("HttpOnly").contains("SameSite=Lax");

        mvc.perform(post("/api/sessions").cookie(session)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.signedIn").value(true))
                .andExpect(jsonPath("$.name").value("Ana López"));
    }

    @Test
    void lasValidacionesDicenQueCampoCorregir() throws Exception {
        mvc.perform(json(post("/api/auth/register"), account("", "beto@ejemplo.mx", PASSWORD)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("name"));
        mvc.perform(json(post("/api/auth/register"), account("Beto", "beto-arroba-ejemplo", PASSWORD)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("email"));
        mvc.perform(json(post("/api/auth/register"), account("Beto", "beto@ejemplo.mx", "corta1")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("password"))
                .andExpect(jsonPath("$.error").value("La contraseña debe tener al menos 8 caracteres."));
        mvc.perform(json(post("/api/auth/register"), account("Beto", "beto@ejemplo.mx", "sinnumeros")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("password"));
        mvc.perform(json(post("/api/auth/register"), "{}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("name"));
        mvc.perform(json(post("/api/auth/register"), "esto no es json")).andExpect(status().isBadRequest());

        mvc.perform(json(post("/api/auth/login"), credentials("", PASSWORD)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("email"));
        mvc.perform(json(post("/api/auth/login"), credentials("beto@ejemplo.mx", "")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.field").value("password"));
    }

    @Test
    void unCorreoRepetidoNoCreaOtraCuenta() throws Exception {
        register("carla@ejemplo.mx");
        mvc.perform(json(post("/api/auth/register"), account("Otra Carla", "CARLA@ejemplo.mx", PASSWORD)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.field").value("email"));
    }

    @Test
    void entrarConDatosEquivocadosRespondeLoMismoExistaONoLaCuenta() throws Exception {
        register("dani@ejemplo.mx");
        String wrong = mvc.perform(json(post("/api/auth/login"), credentials("dani@ejemplo.mx", "otra-clave-9")))
                .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();
        String unknown = mvc.perform(json(post("/api/auth/login"), credentials("nadie@ejemplo.mx", PASSWORD)))
                .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();
        assertThat(wrong).isEqualTo(unknown);
    }

    @Test
    void entrarYSalir() throws Exception {
        register("eva@ejemplo.mx");
        Cookie session = mvc.perform(json(post("/api/auth/login"), credentials(" EVA@ejemplo.mx ", PASSWORD)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Ana López"))
                .andReturn().getResponse().getCookie(LoginGate.COOKIE);
        mvc.perform(post("/api/sessions").cookie(session)).andExpect(status().isOk());

        MockHttpServletResponse out = mvc.perform(post("/api/auth/logout").cookie(session))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(out.getHeader("Set-Cookie")).contains("Max-Age=0");

        // La ficha vieja ya no sirve aunque alguien la haya copiado.
        mvc.perform(post("/api/sessions").cookie(session)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(session)).andExpect(jsonPath("$.signedIn").value(false));
    }

    @Test
    void cincoIntentosFallidosPausanEseCorreo() throws Exception {
        register("fer@ejemplo.mx");
        for (int i = 0; i < 5; i++) {
            mvc.perform(json(post("/api/auth/login"), credentials("fer@ejemplo.mx", "equivocada-" + i)))
                    .andExpect(status().isUnauthorized());
        }
        // Ni con la contraseña buena: hay que esperar.
        mvc.perform(json(post("/api/auth/login"), credentials("fer@ejemplo.mx", PASSWORD)))
                .andExpect(status().isTooManyRequests());
        // Otro correo desde la misma dirección no queda pausado.
        register("gil@ejemplo.mx");
        mvc.perform(json(post("/api/auth/login"), credentials("gil@ejemplo.mx", PASSWORD)))
                .andExpect(status().isOk());
    }
}
