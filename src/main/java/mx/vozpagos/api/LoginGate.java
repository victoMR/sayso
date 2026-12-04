package mx.vozpagos.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import mx.vozpagos.accounts.Accounts;
import mx.vozpagos.accounts.Accounts.Account;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Inicio de sesión: la API de la app solo le responde a quien entró con su cuenta.
 *
 * <p>Quedan abiertos los archivos de la interfaz, {@code /api/status}, {@code /api/health}, lo que hace
 * falta para entrar ({@code /api/auth/**}), el webhook de Pey y las páginas que abre quien paga (tienda,
 * cuenta dividida, cooperacha, fiado, vendedor): ese cliente no tiene cuenta ni debe tenerla.
 *
 * <p>Va antes que {@link AccessGate}: una sesión iniciada también abre esa puerta, para que nadie tenga que
 * pasar dos.
 */
@Component
@Order(1)
public class LoginGate extends OncePerRequestFilter {

    static final String COOKIE = "sayso_sesion";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Accounts accounts;
    private final boolean required;

    public LoginGate(Accounts accounts, @Value("${vozpagos.login.required:true}") boolean required) {
        this.accounts = accounts;
        this.required = required;
    }

    /** ¿La app pide iniciar sesión? */
    public boolean required() {
        return required;
    }

    /** Quién hace la solicitud, si trae una sesión abierta. */
    public Optional<Account> who(HttpServletRequest request) {
        return accounts.session(token(request));
    }

    static String token(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if (COOKIE.equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (!required || !path.startsWith("/api/")) {
            return true;
        }
        // Una dirección rebuscada nunca cuenta como pública.
        if (path.contains("..") || path.contains(";") || path.contains("%") || path.contains("//")) {
            return false;
        }
        return path.equals("/api/status") || path.equals("/api/health") || path.equals("/api/access")
                || path.startsWith("/api/auth/") || path.equals("/api/webhooks/pey")
                || path.startsWith("/api/store/") || path.startsWith("/api/bill/") || path.startsWith("/api/pool/")
                || path.startsWith("/api/seller/") || path.startsWith("/api/tab/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (who(request).isEmpty()) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", "Inicia sesión para continuar.");
            body.put("login", true);
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(JSON.writeValueAsString(body));
            return;
        }
        chain.doFilter(request, response);
    }
}
