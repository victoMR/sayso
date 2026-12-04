package mx.vozpagos.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Código de acceso para la demo pública. Publicada en internet, cualquiera podría crearse una cuenta y
 * generar cobros reales o mandar solicitudes de cobro a celulares ajenos. Con
 * {@code VOZPAGOS_ACCESS_CODE} definido, la API solo responde a quien escribió el código.
 *
 * <p>Quedan abiertos: los archivos de la interfaz, {@code /api/status}, la revisión de salud
 * {@code /api/health} (que no dice nada de la configuración), {@code /api/auth/**} (entrar y crear cuenta;
 * crear cuenta pide este mismo código) y el webhook de Pey (que se protege con su propia firma). Quien ya
 * entró con su cuenta pasa sin escribirlo. Sin código configurado, la puerta no existe.
 */
@Component
public class AccessGate extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AccessGate.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String COOKIE = "vp_acceso";
    private static final int MAX_FAILURES = 5;
    private static final Duration LOCK = Duration.ofMinutes(5);
    private static final int MAX_BODY = 512;

    private final byte[] code;
    private final String token;
    private final Clock clock;
    private final LoginGate login;
    /** Intentos fallidos por dirección: cuántos y desde cuándo. */
    private final Map<String, long[]> failures = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, long[]> eldest) {
            return size() > 5_000;
        }
    });

    public AccessGate(@Value("${VOZPAGOS_ACCESS_CODE:}") String code,
                      @Value("${vozpagos.access.required:false}") boolean required, Clock clock,
                      LoginGate login) {
        String clean = code == null ? "" : code.strip();
        if (required && clean.isEmpty()) {
            throw new IllegalStateException("La demo pública exige un código de acceso: define "
                    + "VOZPAGOS_ACCESS_CODE antes de arrancar.");
        }
        this.code = clean.getBytes(StandardCharsets.UTF_8);
        this.token = clean.isEmpty() ? null : tokenFor(clean);
        this.clock = clock;
        this.login = login;
        if (token != null && clean.length() < 8) {
            log.warn("VOZPAGOS_ACCESS_CODE tiene menos de 8 caracteres: es fácil de adivinar.");
        }
    }

    /** ¿Hay código configurado? */
    public boolean enabled() {
        return token != null;
    }

    /** ¿Es ese el código? Con él se crea una cuenta en la demo pública (ahí es el «código de invitación»). */
    public boolean matches(String given) {
        return token != null && given != null
                && MessageDigest.isEqual(code, given.strip().getBytes(StandardCharsets.UTF_8));
    }

    /** ¿A esta solicitud le falta el código? Quien ya entró con su cuenta no lo necesita. */
    public boolean locked(HttpServletRequest request) {
        if (token == null || login.who(request).isPresent()) {
            return false;
        }
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if (COOKIE.equals(c.getName()) && same(token, c.getValue())) {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return token == null || !path.startsWith("/api/") || path.equals("/api/status")
                || path.equals("/api/health") || path.startsWith("/api/auth/")
                || path.equals("/api/webhooks/pey") || path.startsWith("/api/store/") || path.startsWith("/api/bill/") || path.startsWith("/api/pool/")
                || path.startsWith("/api/seller/") || path.startsWith("/api/tab/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getRequestURI().equals("/api/access")) {
            enter(request, response);
            return;
        }
        if (locked(request)) {
            answer(response, HttpServletResponse.SC_UNAUTHORIZED, "Hace falta el código de acceso.");
            return;
        }
        chain.doFilter(request, response);
    }

    private void enter(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"POST".equals(request.getMethod())) {
            answer(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "La solicitud no es válida.");
            return;
        }
        String who = request.getRemoteAddr();
        long now = clock.instant().getEpochSecond();
        long[] f = failures.get(who);
        if (f != null && f[0] >= MAX_FAILURES && now - f[1] < LOCK.getSeconds()) {
            answer(response, 429, "Demasiados intentos. Espera unos minutos.");
            return;
        }
        String given = "";
        try {
            JsonNode body = JSON.readTree(request.getInputStream().readNBytes(MAX_BODY));
            given = body == null ? "" : body.path("code").asText("").strip();
        } catch (IOException e) {
            // cuerpo ilegible: cuenta como código equivocado
        }
        if (!MessageDigest.isEqual(code, given.getBytes(StandardCharsets.UTF_8))) {
            failures.put(who, new long[] {f == null || now - f[1] >= LOCK.getSeconds() ? 1 : f[0] + 1, now});
            answer(response, HttpServletResponse.SC_UNAUTHORIZED, "Ese no es el código de acceso.");
            return;
        }
        failures.remove(who);
        // La cookie no lleva el código, sino un derivado; el navegador no se la deja leer a ningún script.
        response.addHeader("Set-Cookie", COOKIE + "=" + token + "; Path=/; Max-Age=43200; HttpOnly; SameSite=Strict"
                + (request.isSecure() ? "; Secure" : ""));
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"ok\":true}");
    }

    private static void answer(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(JSON.writeValueAsString(Map.of("error", message)));
    }

    private static boolean same(String a, String b) {
        return b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }

    private static String tokenFor(String code) {
        try {
            byte[] key = MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8));
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal("voz-pagos-acceso".getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Para pruebas: el valor de la cookie que abre la puerta con ese código. */
    static Cookie cookieFor(String code) {
        return new Cookie(COOKIE, tokenFor(code));
    }
}
