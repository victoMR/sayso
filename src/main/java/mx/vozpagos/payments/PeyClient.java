package mx.vozpagos.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import mx.vozpagos.payments.PaymentException.Code;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cliente HTTP de la API de Pey para cobrar con CoDi (documentación: https://docs.pey.mx).
 *
 * <p>Solo sabe hablar con la API: no guarda nada ni decide nada. La llave va en el encabezado
 * Authorization y nunca se escribe en el log ni en un mensaje de error.
 *
 * <p><b>Reintentos.</b> Las lecturas (GET) se repiten hasta {@value #READ_ATTEMPTS} veces, con espera
 * creciente, cuando la falla es pasajera: 429, 5xx o la conexión se cayó sin respuesta. Los POST que crean
 * un cobro, una notificación o un link se intentan <b>una sola vez</b>: si la respuesta se perdió en el
 * camino, repetirlo a ciegas podría crear dos cobros. Tampoco se reintenta después de agotar el tiempo de
 * espera, para que una consulta nunca tarde mucho más que antes.
 */
public class PeyClient {

    private static final Logger log = LoggerFactory.getLogger(PeyClient.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_PAGES = 5;
    /** Intentos en total para una lectura, contando el primero. */
    static final int READ_ATTEMPTS = 3;
    private static final Duration DEFAULT_BACKOFF = Duration.ofMillis(300);

    private final HttpClient http;
    private final String baseUrl;
    private final String apiKey;
    private final String bankAccountId;
    /** La cuenta registrada desde la app; solo se usa si no hay una fija en la configuración. */
    private volatile Supplier<String> receiving = () -> "";
    private final Duration timeout;
    /** Espera antes del primer reintento; cada reintento siguiente espera el triple. */
    private final Duration retryBackoff;

    /** Una falla pasajera: se puede reintentar si la solicitud era una lectura. */
    private static final class Transient extends RuntimeException {
        private final transient PaymentException failure;

        Transient(PaymentException failure) {
            super(null, null, false, false);
            this.failure = failure;
        }
    }

    /** Código QR creado. {@code imageBase64} es el PNG que genera Pey, o null. */
    public record Qr(String id, String qrString, String imageBase64) {
    }

    /** Notificación de cobro enviada a un celular. */
    public record Push(String transactionId, String codiId) {
    }

    /** Link de pago creado. */
    public record Link(String id, String url) {
    }

    /** Un pago recibido, como lo informa la consulta de transacciones. */
    public record Payment(String transactionId, long amountCentavos, boolean paid) {
    }

    /**
     * Una cuenta bancaria registrada para recibir CoDi. {@code status}: PENDING, PROCESSING, ACTIVE o ERROR.
     * No trae la CLABE: la app no la necesita después de registrarla.
     */
    public record BankAccount(String id, String status, String errorMessage) {
    }

    /**
     * @param bankAccountId cuenta de Pey que recibe los pagos, o vacío para usar la de la llave
     */
    public PeyClient(String baseUrl, String apiKey, String bankAccountId, Duration timeout) {
        this(baseUrl, apiKey, bankAccountId, timeout, DEFAULT_BACKOFF);
    }

    /**
     * @param retryBackoff espera antes del primer reintento de una lectura (las pruebas usan una muy corta)
     */
    PeyClient(String baseUrl, String apiKey, String bankAccountId, Duration timeout, Duration retryBackoff) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("Falta la llave de la API de Pey (variable PEY_API_KEY).");
        }
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.apiKey = apiKey.strip();
        this.bankAccountId = bankAccountId == null ? "" : bankAccountId.strip();
        this.timeout = timeout;
        this.retryBackoff = retryBackoff;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    /**
     * De dónde sale la cuenta que recibe cada cobro cuando no hay una fija en la configuración: la que el
     * negocio registró desde la app. Cadena vacía = la que esté ligada a la llave en el portal de Pey.
     */
    public void receiveIn(Supplier<String> receiving) {
        this.receiving = receiving;
    }

    /**
     * POST /bank-account: registra una CLABE para recibir CoDi. Queda en trámite; Pey la da de alta ante
     * Banxico y eso tarda hasta 5 días hábiles.
     *
     * @param entity PERSON o BUSINESS
     */
    public BankAccount registerBankAccount(String alias, String holder, String clabe, String entity) {
        ObjectNode body = JSON.createObjectNode();
        body.put("alias", alias);
        body.put("name", holder);
        body.put("clabe", clabe);
        body.put("entity", entity);
        JsonNode r = send("POST", "/bank-account", body, "registrar la cuenta bancaria");
        String id = r.path("id").asText("");
        if (id.isBlank()) {
            throw unavailable("registrar la cuenta bancaria", "respuesta sin id");
        }
        return new BankAccount(id, r.path("codiStatus").asText("PENDING"), "");
    }

    /** GET /bank-account/{id}: en qué va el alta de una cuenta registrada con esta llave. */
    public BankAccount bankAccount(String id) {
        JsonNode r = send("GET", "/bank-account/" + enc(id), null, "consultar la cuenta bancaria");
        return new BankAccount(r.path("id").asText(id), r.path("codiStatus").asText(""),
                r.path("errorMessage").asText(""));
    }

    /** POST /codi/qr. {@code expirationSeconds}: 0 (no vence) o al menos 360. */
    public Qr createQr(long amountCentavos, String concept, long expirationSeconds, String numRef) {
        ObjectNode body = chargeBody(amountCentavos, concept, expirationSeconds, numRef);
        body.put("generateImage", true);
        JsonNode r = send("POST", "/codi/qr", body, "generar el cobro");
        String id = r.path("id").asText("");
        String qr = r.path("qrString").asText("");
        if (id.isBlank() || qr.isBlank()) {
            throw unavailable("generar el cobro", "respuesta sin id o sin qrString");
        }
        return new Qr(id, qr, r.hasNonNull("qrImage") ? r.get("qrImage").asText() : null);
    }

    /** POST /codi/pn: la solicitud de cobro llega como notificación al celular (10 dígitos). */
    public Push createPush(long amountCentavos, String phone, String concept, long expirationSeconds,
                           String numRef) {
        ObjectNode body = chargeBody(amountCentavos, concept, expirationSeconds, numRef);
        body.put("phoneNumber", phone);
        JsonNode r = send("POST", "/codi/pn", body, "enviar el cobro al celular");
        String id = r.path("transactionId").asText("");
        if (id.isBlank()) {
            throw unavailable("enviar el cobro al celular", "respuesta sin transactionId");
        }
        return new Push(id, r.path("codiId").asText(""));
    }

    /**
     * POST /payment-link/create. Las direcciones de regreso deben ser HTTPS.
     *
     * @param reference referencia propia para reconocer el link en el aviso de pago
     */
    public Link createLink(long amountCentavos, String successUrl, String backUrl, String reference) {
        ObjectNode body = JSON.createObjectNode();
        body.put("amount", BigDecimal.valueOf(amountCentavos, 2));
        body.put("successUrl", successUrl);
        body.put("backUrl", backUrl);
        body.put("clientReferenceId", reference);
        JsonNode r = send("POST", "/payment-link/create", body, "generar el link de cobro");
        String id = r.path("id").asText("");
        String url = r.path("url").asText("");
        if (id.isBlank() || !url.startsWith("https://")) {
            throw unavailable("generar el link de cobro", "respuesta sin id o sin url");
        }
        return new Link(id, url);
    }

    /** GET /transaction/codi/qr/{id}: los pagos que ha recibido un código. */
    public List<Payment> qrPayments(String qrId) {
        List<Payment> all = new ArrayList<>();
        String next = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            String path = "/transaction/codi/qr/" + enc(qrId) + (next == null ? "" : "?nextToken=" + enc(next));
            JsonNode r = send("GET", path, null, "consultar el cobro");
            for (JsonNode item : r.path("items")) {
                all.add(paymentOf(item));
            }
            if (!r.hasNonNull("nextToken")) {
                break;
            }
            next = r.get("nextToken").asText();
        }
        return all;
    }

    /** GET /transaction/{id}: estado de una transacción (por ejemplo, la de una notificación de cobro). */
    public Payment transaction(String transactionId) {
        return paymentOf(send("GET", "/transaction/" + enc(transactionId), null, "consultar el cobro"));
    }

    /** Pesos (número de la API) a centavos enteros. */
    public static long centavos(JsonNode amount) {
        if (amount == null || !amount.isNumber()) {
            return 0L;
        }
        return amount.decimalValue().movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValue();
    }

    private static Payment paymentOf(JsonNode n) {
        return new Payment(n.path("id").asText(""), centavos(n.get("amount")),
                "PAID".equals(n.path("status").asText()));
    }

    private ObjectNode chargeBody(long amountCentavos, String concept, long expirationSeconds, String numRef) {
        ObjectNode body = JSON.createObjectNode();
        body.put("amount", BigDecimal.valueOf(amountCentavos, 2));
        if (concept != null && !concept.isBlank()) {
            body.put("concept", concept);
        }
        body.put("expiration", expirationSeconds);
        body.put("numRef", numRef);
        String account = bankAccountId.isEmpty() ? receiving.get() : bankAccountId;
        if (account != null && !account.isEmpty()) {
            body.put("bankAccountId", account);
        }
        return body;
    }

    /**
     * Envía la solicitud. Una lectura se reintenta ante fallas pasajeras; cualquier otra cosa, un solo intento.
     */
    private JsonNode send(String method, String path, ObjectNode body, String what) {
        // Solo GET: repetir un POST que crea un cobro podría duplicarlo.
        int attempts = "GET".equals(method) ? READ_ATTEMPTS : 1;
        // Pasado el tiempo de espera de una solicitud ya no se empieza otro intento.
        long deadline = System.nanoTime() + timeout.toNanos();
        Duration wait = retryBackoff;
        for (int attempt = 1; ; attempt++) {
            try {
                return sendOnce(method, path, body, what);
            } catch (Transient e) {
                if (attempt >= attempts || System.nanoTime() + wait.toNanos() >= deadline) {
                    throw e.failure;
                }
                log.info("Reintento {} de {} al {} con Pey en {} ms.", attempt, attempts - 1, what, wait.toMillis());
                try {
                    Thread.sleep(wait.toMillis());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e.failure;
                }
                wait = wait.multipliedBy(3);
            }
        }
    }

    private JsonNode sendOnce(String method, String path, ObjectNode body, String what) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + apiKey);
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        }
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // Sin respuesta: la conexión se cayó o no se pudo abrir.
            throw new Transient(unavailable(what, e.getClass().getSimpleName()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable(what, "interrumpido");
        }
        int status = response.statusCode();
        JsonNode json;
        try {
            json = JSON.readTree(response.body() == null || response.body().isBlank() ? "{}" : response.body());
        } catch (IOException e) {
            throw unavailable(what, "HTTP " + status + " con cuerpo que no es JSON");
        }
        if (status / 100 == 2) {
            return json;
        }
        JsonNode error = json.path("error");
        String type = error.path("type").asText("");
        // El detalle del proveedor va al log (sin la llave); a la persona se le dice qué hacer.
        log.warn("Pey respondió {} al {}: tipo={} mensaje={} requestId={}", status, what, type,
                error.path("message").asText(""), error.path("requestId").asText(""));
        if (status == 404 && path.startsWith("/bank-account")) {
            throw new PaymentException(Code.INVALID_REQUEST, "No pude " + what
                    + ": el proveedor de cobros no conoce esa cuenta.");
        }
        if (status == 404) {
            throw new PaymentException(Code.UNKNOWN_CHARGE, "El proveedor de cobros no conoce ese cobro.");
        }
        if (status == 401 || status == 403) {
            throw new PaymentException(Code.GATEWAY_UNAVAILABLE, "No pude " + what
                    + ": la llave de la API de Pey no es válida o no tiene permiso.");
        }
        if (status == 429) {
            throw new Transient(new PaymentException(Code.GATEWAY_UNAVAILABLE, "No pude " + what
                    + ": se alcanzó el límite de solicitudes. Espera un momento e inténtalo de nuevo."));
        }
        if ("INVALID_CLABE".equals(type)) {
            throw new PaymentException(Code.INVALID_REQUEST, "No pude " + what
                    + ": esa CLABE no es válida o su banco no recibe CoDi.");
        }
        if ("INVALID_STATE".equals(type) || "PEY_CONSISTENCY_ERROR".equals(type)) {
            throw new PaymentException(Code.GATEWAY_UNAVAILABLE, "No pude " + what
                    + ": la cuenta donde recibes todavía no está activa para CoDi. Revísala en Ajustes.");
        }
        if (status / 100 == 4) {
            throw new PaymentException(Code.INVALID_REQUEST, "No pude " + what
                    + ": el proveedor de cobros rechazó los datos.");
        }
        PaymentException down = new PaymentException(Code.GATEWAY_UNAVAILABLE, "No pude " + what
                + ": el servicio de cobros no está disponible. Inténtalo de nuevo en un momento.");
        if (status >= 500) {
            throw new Transient(down);
        }
        throw down;
    }

    private static PaymentException unavailable(String what, String detail) {
        log.warn("No se pudo {} con Pey: {}", what, detail);
        return new PaymentException(Code.GATEWAY_UNAVAILABLE, "No pude " + what
                + ": no hubo respuesta del servicio de cobros. Inténtalo de nuevo en un momento.");
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
