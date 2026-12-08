package mx.vozpagos.api;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import mx.vozpagos.payments.PaymentException;
import mx.vozpagos.voice.InvalidAudioException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/** Convierte excepciones en respuestas JSON {"error": "..."} sin filtrar detalles internos. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, String>> api(ApiException e) {
        return error(e.status(), e.getMessage());
    }

    @ExceptionHandler(PaymentException.class)
    public ResponseEntity<Map<String, String>> payment(PaymentException e) {
        HttpStatus status = switch (e.code()) {
            case UNKNOWN_ACCOUNT, UNKNOWN_CONTACT, UNKNOWN_CHARGE -> HttpStatus.NOT_FOUND;
            case NOT_IMPLEMENTED -> HttpStatus.NOT_IMPLEMENTED;
            case IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT;
            case GATEWAY_UNAVAILABLE -> HttpStatus.BAD_GATEWAY;
            default -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        return error(status, e.getMessage());
    }

    @ExceptionHandler(InvalidAudioException.class)
    public ResponseEntity<Map<String, String>> audio(InvalidAudioException e) {
        return error(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, String>> tooLarge(MaxUploadSizeExceededException e) {
        return error(HttpStatus.PAYLOAD_TOO_LARGE, "El audio es demasiado grande.");
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MissingServletRequestParameterException.class,
            MissingServletRequestPartException.class, MultipartException.class, IllegalArgumentException.class})
    public ResponseEntity<Map<String, String>> badRequest(Exception e) {
        return error(HttpStatus.BAD_REQUEST, "La solicitud no es válida.");
    }

    /**
     * Una dirección que no existe: quien la abre en el navegador ve la página 404 con el diseño de la app; la
     * API y cualquier otro cliente reciben el JSON de siempre.
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<?> notFound(NoResourceFoundException e, HttpServletRequest request) {
        String accept = request.getHeader("Accept");
        boolean browser = accept != null && accept.contains("text/html") && !request.getRequestURI().startsWith("/api/");
        String page = browser ? notFoundPage() : null;
        if (page != null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
                    .cacheControl(CacheControl.noStore()).body(page);
        }
        // El tipo va fijo: un cliente que pide solo text/html a la API recibiría, si no, una respuesta vacía.
        return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", "La solicitud no es válida."));
    }

    private static volatile String notFoundHtml;

    private static String notFoundPage() {
        if (notFoundHtml == null) {
            try (var in = new ClassPathResource("static/error/404.html").getInputStream()) {
                notFoundHtml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException | RuntimeException ex) {
                log.warn("No se pudo leer la página 404: {}", ex.getMessage());
                return null;
            }
        }
        return notFoundHtml;
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> unexpected(Exception e) {
        // Errores propios de Spring MVC (404 de recursos, 405, 415...) conservan su código.
        if (e instanceof ErrorResponse springError) {
            return ResponseEntity.status(springError.getStatusCode())
                    .body(Map.of("error", "La solicitud no es válida."));
        }
        // Se registra el tipo y el mensaje, nunca el cuerpo de la solicitud (podría traer audio).
        log.error("Error inesperado: {}: {}", e.getClass().getSimpleName(), e.getMessage());
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "Ocurrió un error inesperado.");
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message == null ? "Error" : message));
    }
}
