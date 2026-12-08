package mx.vozpagos.api;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import mx.vozpagos.accounts.Accounts;
import mx.vozpagos.accounts.Accounts.Account;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Entrar, crear cuenta y salir. Las validaciones se hacen aquí aunque la página también las haga: la página
 * solo ahorra el viaje.
 *
 * <p>Los errores de un dato llevan {@code field}, para marcar ese campo en pantalla. Entrar con datos
 * equivocados responde siempre lo mismo, exista o no la cuenta.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final int MAX_FAILURES = 5;
    private static final Duration LOCK = Duration.ofMinutes(5);

    // Aquí solo se pone tope al largo: el nombre y el correo los revisa Accounts (y rechaza, con su mensaje, lo
    // que no sirve) y la contraseña no se toca. El tope corta antes de gastar tiempo en revisar o en el hash.
    public record RegisterRequest(String name, String email, String password, String invite) {
        public RegisterRequest {
            name = Text.capped(name, 200);
            email = Text.capped(email, 200);
            password = Text.capped(password, 200);
            invite = Text.capped(invite, 200);
        }
    }

    public record LoginRequest(String email, String password) {
        public LoginRequest {
            email = Text.capped(email, 200);
            password = Text.capped(password, 200);
        }
    }

    private final Accounts accounts;
    private final LoginGate login;
    private final AccessGate access;
    private final Clock clock;
    /** Intentos fallidos por dirección y correo: cuántos y desde cuándo. */
    private final Map<String, long[]> failures = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, long[]> eldest) {
            return size() > 5_000;
        }
    });

    public AuthController(Accounts accounts, LoginGate login, AccessGate access, Clock clock) {
        this.accounts = accounts;
        this.login = login;
        this.access = access;
        this.clock = clock;
    }

    /** Lo que la página necesita saber antes de enseñar nada: si hay que entrar y quién está dentro. */
    @GetMapping("/me")
    public ResponseEntity<Map<String, Object>> me(HttpServletRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("required", login.required());
        body.put("inviteRequired", access.enabled());
        var who = login.who(request);
        body.put("signedIn", who.isPresent());
        who.ifPresent(a -> {
            body.put("name", a.name());
            body.put("email", a.email());
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping("/register")
    public ResponseEntity<Map<String, Object>> register(@RequestBody RegisterRequest body,
                                                        HttpServletRequest request) {
        String key = request.getRemoteAddr() + "|registro";
        if (paused(key)) {
            return error(HttpStatus.TOO_MANY_REQUESTS, null, "Demasiados intentos. Espera unos minutos.");
        }
        try {
            // Se revisa todo antes del código de invitación: primero se corrige lo que es de uno.
            Accounts.cleanName(body.name());
            String email = Accounts.cleanEmail(body.email());
            Accounts.checkPassword(body.password(), email);
            if (access.enabled() && !access.matches(body.invite())) {
                failed(key);
                return error(HttpStatus.UNPROCESSABLE_ENTITY, "invite",
                        body.invite() == null || body.invite().isBlank()
                                ? "Escribe el código de invitación de la demostración."
                                : "Ese no es el código de invitación.");
            }
            Account account = accounts.register(body.name(), body.email(), body.password());
            failures.remove(key);
            return signedIn(account, request);
        } catch (Accounts.Invalid e) {
            return error(e.duplicate() ? HttpStatus.CONFLICT : HttpStatus.UNPROCESSABLE_ENTITY, e.field(),
                    e.getMessage());
        }
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody LoginRequest body, HttpServletRequest request) {
        String email = body.email() == null ? "" : body.email().strip().toLowerCase(Locale.ROOT);
        if (email.isEmpty()) {
            return error(HttpStatus.UNPROCESSABLE_ENTITY, "email", "Escribe tu correo.");
        }
        if (body.password() == null || body.password().isEmpty()) {
            return error(HttpStatus.UNPROCESSABLE_ENTITY, "password", "Escribe tu contraseña.");
        }
        String key = request.getRemoteAddr() + "|" + email;
        if (paused(key)) {
            return error(HttpStatus.TOO_MANY_REQUESTS, null, "Demasiados intentos. Espera unos minutos.");
        }
        var account = accounts.authenticate(email, body.password());
        if (account.isEmpty()) {
            failed(key);
            return error(HttpStatus.UNAUTHORIZED, null, "El correo o la contraseña no coinciden.");
        }
        failures.remove(key);
        return signedIn(account.get(), request);
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> logout(HttpServletRequest request) {
        accounts.closeSession(LoginGate.token(request));
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie("", 0, request))
                .body(Map.of("ok", true));
    }

    // ------------------------------------------------------------------ apoyo

    private ResponseEntity<Map<String, Object>> signedIn(Account account, HttpServletRequest request) {
        String token = accounts.openSession(account);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", account.name());
        body.put("email", account.email());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie(token, Accounts.SESSION_TTL.getSeconds(), request))
                .body(body);
    }

    /** La cookie de sesión: el navegador no se la deja leer a ningún script ni la manda desde otro sitio. */
    private static String cookie(String value, long maxAge, HttpServletRequest request) {
        return ResponseCookie.from(LoginGate.COOKIE, value).path("/").maxAge(maxAge).httpOnly(true)
                .sameSite("Lax").secure(request.isSecure()).build().toString();
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String field, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        if (field != null) {
            body.put("field", field);
        }
        return ResponseEntity.status(status).body(body);
    }

    private boolean paused(String key) {
        long[] f = failures.get(key);
        return f != null && f[0] >= MAX_FAILURES && clock.instant().getEpochSecond() - f[1] < LOCK.getSeconds();
    }

    private void failed(String key) {
        long now = clock.instant().getEpochSecond();
        long[] f = failures.get(key);
        failures.put(key, new long[] {f == null || now - f[1] >= LOCK.getSeconds() ? 1 : f[0] + 1, now});
    }
}
