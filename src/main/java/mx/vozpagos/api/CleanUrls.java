package mx.vozpagos.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Direcciones sin «.html»: {@code /entrar} abre {@code entrar.html}, y quien llega a {@code /entrar.html}
 * (un enlace viejo, un código QR ya impreso) pasa a {@code /entrar} con lo que traiga la dirección. El
 * fragmento (lo que va después del {@code #}, como la invitación) no viaja al servidor: el navegador lo
 * conserva solo en la redirección.
 *
 * <p>Solo cubre las páginas de la interfaz (una palabra, en la raíz, que exista como HTML empaquetado). No
 * toca {@code /api}, ni archivos con extensión, ni nada que no exista: esos siguen como estaban.
 */
@Component
@Order(0)
public class CleanUrls extends OncePerRequestFilter {

    private static final Pattern PAGE = Pattern.compile("/([a-z0-9-]{1,40})");
    private static final Pattern PAGE_HTML = Pattern.compile("/([a-z0-9-]{1,40})\\.html");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String method = request.getMethod();
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            chain.doFilter(request, response);
            return;
        }
        String path = request.getRequestURI();
        var withExtension = PAGE_HTML.matcher(path);
        if (withExtension.matches() && exists(withExtension.group(1))) {
            String name = withExtension.group(1);
            String query = request.getQueryString();
            String clean = "index".equals(name) ? "/" : "/" + name;
            response.setStatus(HttpServletResponse.SC_FOUND);
            response.setHeader("Location", clean + (query == null ? "" : "?" + query));
            return;
        }
        var bare = PAGE.matcher(path);
        if (bare.matches() && exists(bare.group(1))) {
            request.getRequestDispatcher("/" + bare.group(1) + ".html").forward(request, response);
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean exists(String name) {
        return new ClassPathResource("static/" + name + ".html").exists();
    }
}
