package mx.vozpagos.api;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import mx.vozpagos.accounts.Accounts;
import mx.vozpagos.accounts.Accounts.Account;
import mx.vozpagos.config.Settings;
import mx.vozpagos.payments.PaymentException;
import mx.vozpagos.payments.ReceivingAccounts;
import mx.vozpagos.payments.ReceivingAccounts.Entry;
import mx.vozpagos.security.AuditEvent;
import mx.vozpagos.security.AuditLog;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * «Dónde recibes»: registrar la cuenta bancaria del negocio y ver en qué va su alta para CoDi.
 *
 * <p>Decidir a dónde llega el dinero es lo más delicado de la app, así que no basta con tener la sesión
 * abierta: solo puede hacerlo la cuenta que abrió el negocio (la primera que se creó) y tiene que volver a
 * escribir su contraseña. La CLABE entra aquí, se manda a Pey y no se guarda ni se registra en ningún lado.
 */
@RestController
@RequestMapping("/api/receiving-account")
public class ReceivingAccountController {

    private static final int MAX_FAILURES = 5;
    private static final Duration LOCK = Duration.ofMinutes(5);

    /** Lo que manda el formulario. No es un record a propósito: así nadie lo imprime completo por accidente. */
    public static final class RegisterRequest {
        public String holder;
        public String clabe;
        public String entity;
        public String password;
    }

    /** Elegir cuál de las cuentas activas recibe. */
    public static final class ChoiceRequest {
        public String id;
        public String password;
    }

    private final ReceivingAccounts receiving;
    private final Accounts accounts;
    private final LoginGate login;
    private final AuditLog audit;
    private final Settings settings;
    private final Clock clock;
    /** Contraseñas equivocadas por cuenta: cuántas y desde cuándo. */
    private final Map<String, long[]> failures = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, long[]> eldest) {
            return size() > 1_000;
        }
    });

    public ReceivingAccountController(ReceivingAccounts receiving, Accounts accounts, LoginGate login,
                                      AuditLog audit, Settings settings, Clock clock) {
        this.receiving = receiving;
        this.accounts = accounts;
        this.login = login;
        this.audit = audit;
        this.settings = settings;
        this.clock = clock;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> view(HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(body(receiving.refreshed(), login.who(request)));
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> register(@RequestBody RegisterRequest form,
                                                        HttpServletRequest request) {
        if (!receiving.available()) {
            return error(HttpStatus.CONFLICT, null, "Los cobros son de demostración: no hace falta una cuenta.");
        }
        Optional<Account> who = login.who(request);
        if (!owner(who)) {
            return error(HttpStatus.FORBIDDEN, null, "Solo la cuenta que abrió el negocio puede decir dónde se recibe.");
        }
        try {
            // Primero lo que se puede corregir en el formulario; la contraseña se revisa al final.
            ReceivingAccounts.cleanHolder(form.holder);
            ReceivingAccounts.cleanClabe(form.clabe);
            ReceivingAccounts.cleanEntity(form.entity);
            ResponseEntity<Map<String, Object>> denied = wrongPassword(who, form.password);
            if (denied != null) {
                return denied;
            }
            Entry entry = receiving.register(form.holder, form.clabe, form.entity);
            audit.record(new AuditEvent(clock.instant(), settings.demoAccountId(), "RECEIVING_ACCOUNT_REGISTERED",
                    entry.id(), "OK", "banco=" + (entry.bank().isEmpty() ? "?" : entry.bank())
                    + " termina=" + entry.ending() + " estado=" + entry.status()));
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(body(receiving.latest(), who));
        } catch (ReceivingAccounts.Invalid e) {
            return error(e.field() == null ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.UNPROCESSABLE_ENTITY,
                    e.field(), e.getMessage());
        } catch (PaymentException e) {
            boolean rejected = e.code() == PaymentException.Code.INVALID_REQUEST;
            audit.record(new AuditEvent(clock.instant(), settings.demoAccountId(), "RECEIVING_ACCOUNT_REGISTERED",
                    null, "REJECTED", rejected ? "rechazada por el proveedor" : "proveedor sin respuesta"));
            return error(rejected ? HttpStatus.UNPROCESSABLE_ENTITY : HttpStatus.BAD_GATEWAY,
                    rejected ? "clabe" : null, e.getMessage());
        }
    }

    /** El negocio elige cuál de sus cuentas activas recibe los cobros a partir de ahora. */
    @PostMapping("/choice")
    public ResponseEntity<Map<String, Object>> choose(@RequestBody ChoiceRequest form, HttpServletRequest request) {
        if (!receiving.available()) {
            return error(HttpStatus.CONFLICT, null, "Los cobros son de demostración: no hace falta una cuenta.");
        }
        Optional<Account> who = login.who(request);
        if (!owner(who)) {
            return error(HttpStatus.FORBIDDEN, null, "Solo la cuenta que abrió el negocio puede decir dónde se recibe.");
        }
        ResponseEntity<Map<String, Object>> denied = wrongPassword(who, form.password);
        if (denied != null) {
            return denied;
        }
        try {
            Entry entry = receiving.choose(form.id == null ? "" : form.id);
            audit.record(new AuditEvent(clock.instant(), settings.demoAccountId(), "RECEIVING_ACCOUNT_CHOSEN",
                    entry.id(), "OK", "banco=" + (entry.bank().isEmpty() ? "?" : entry.bank())
                    + " termina=" + entry.ending()));
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body(receiving.latest(), who));
        } catch (ReceivingAccounts.Invalid e) {
            return error(HttpStatus.UNPROCESSABLE_ENTITY, e.field(), e.getMessage());
        }
    }

    // ------------------------------------------------------------------ apoyo

    /** Null si la contraseña es la de quien tiene la sesión (o no hay inicio de sesión); si no, la respuesta. */
    private ResponseEntity<Map<String, Object>> wrongPassword(Optional<Account> who, String password) {
        if (who.isEmpty()) {
            return null;
        }
        String key = who.get().email();
        if (paused(key)) {
            return error(HttpStatus.TOO_MANY_REQUESTS, null, "Demasiados intentos. Espera unos minutos.");
        }
        if (password == null || password.isEmpty()) {
            return error(HttpStatus.UNPROCESSABLE_ENTITY, "password", "Escribe tu contraseña para confirmar.");
        }
        if (accounts.authenticate(key, password).isEmpty()) {
            failed(key);
            return error(HttpStatus.UNPROCESSABLE_ENTITY, "password", "Esa no es tu contraseña.");
        }
        failures.remove(key);
        return null;
    }

    /** Con inicio de sesión, solo la primera cuenta; sin él (uso local), quien tenga la app abierta. */
    private boolean owner(Optional<Account> who) {
        if (!login.required()) {
            return true;
        }
        Optional<Account> first = accounts.first();
        return who.isPresent() && first.isPresent() && first.get().email().equals(who.get().email());
    }

    private Map<String, Object> body(Optional<Entry> latest, Optional<Account> who) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("available", receiving.available());
        body.put("canEdit", receiving.available() && owner(who));
        body.put("passwordRequired", who.isPresent());
        body.put("state", receiving.available() ? receiving.state() : "none");
        Optional<Entry> now = receiving.receiving();
        String receivingId = now.map(Entry::id).orElse("");
        latest.ifPresent(e -> body.put("account", describe(e, receivingId)));
        // La que recibe puede no ser la última: mientras una nueva termina su alta, o porque así se eligió.
        now.ifPresent(r -> body.put("receiving", describe(r, receivingId)));
        // Una cuenta que se activó después de decidir dónde recibir: la app pregunta, no cambia sola.
        receiving.ready().ifPresent(r -> body.put("ready", describe(r, receivingId)));
        body.put("accounts", receiving.all().stream().map(e -> describe(e, receivingId)).toList());
        return body;
    }

    private static Map<String, Object> describe(Entry e, String receivingId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", e.id());
        m.put("receiving", e.id().equals(receivingId));
        m.put("holder", e.holder());
        m.put("entity", e.entity());
        m.put("bank", e.bank());
        m.put("ending", e.ending());
        m.put("status", e.status());
        if (!e.error().isEmpty()) {
            m.put("error", e.error());
        }
        m.put("registeredAt", e.registeredAt().toString());
        return m;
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
