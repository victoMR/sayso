package mx.vozpagos.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import mx.vozpagos.dialog.IntentInterpreter;
import mx.vozpagos.dialog.Interpretation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Intérprete con un modelo servido por Groq (API compatible con chat completions, salida JSON con
 * esquema estricto). Mismas instrucciones, mismo esquema y mismos límites que
 * {@link ClaudeIntentInterpreter}: solo propone; no ve saldos ni códigos y no ejecuta nada.
 *
 * <p>Cualquier falla devuelve vacío y el motor sigue con el siguiente intérprete o con las reglas.
 */
public final class GroqIntentInterpreter implements IntentInterpreter {

    private static final Logger log = LoggerFactory.getLogger(GroqIntentInterpreter.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final URI ENDPOINT = URI.create("https://api.groq.com/openai/v1/chat/completions");

    private final HttpClient http;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    /** Sin credenciales válidas no tiene caso reintentar en cada frase: se apaga hasta reiniciar. */
    private volatile boolean disabled;

    public GroqIntentInterpreter(String apiKey, String model, Duration timeout) {
        this.apiKey = apiKey;
        this.model = model;
        this.timeout = timeout;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @Override
    public String name() {
        return "groq";
    }

    @Override
    public Optional<Interpretation> interpret(Context context) {
        if (disabled) {
            return Optional.empty();
        }
        long started = System.nanoTime();
        try {
            HttpRequest request = HttpRequest.newBuilder(ENDPOINT)
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody(model, context), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 400) {
                // A veces el modelo genera un JSON que no pasa el esquema; un reintento suele bastar.
                log.info("Groq devolvió HTTP 400 ({}); reintento una vez.", errorCode(response.body()));
                response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            }
            long ms = (System.nanoTime() - started) / 1_000_000;
            int status = response.statusCode();
            if (status == 401 || status == 403) {
                disabled = true;
                log.warn("Groq rechazó las credenciales (HTTP {}). Ya no lo intento; "
                        + "configura GROQ_API_KEY y reinicia.", status);
                return Optional.empty();
            }
            if (status != 200) {
                log.warn("Groq respondió con error HTTP {}; paso al siguiente intérprete. {} ms", status, ms);
                return Optional.empty();
            }
            Optional<Interpretation> result = parseResponse(response.body());
            log.info("Groq interpretó en {} ms: {}", ms, result.map(Object::toString).orElse("(inválido)"));
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            log.warn("No pude llamar a Groq ({}); paso al siguiente intérprete.", e.getClass().getSimpleName());
        }
        return Optional.empty();
    }

    static String requestBody(String model, Context context) throws IOException {
        Map<String, Object> jsonSchema = new LinkedHashMap<>();
        jsonSchema.put("name", "intencion");
        jsonSchema.put("strict", true);
        jsonSchema.put("schema", ClaudeIntentInterpreter.SCHEMA);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", List.of(
                Map.of("role", "system", "content", ClaudeIntentInterpreter.SYSTEM),
                Map.of("role", "user", "content", ClaudeIntentInterpreter.userMessage(context))));
        body.put("response_format", Map.of("type", "json_schema", "json_schema", jsonSchema));
        body.put("reasoning_effort", "low");
        body.put("max_completion_tokens", 1024);
        return JSON.writeValueAsString(body);
    }

    private static String errorCode(String body) {
        try {
            return JSON.readTree(body).path("error").path("code").asText("sin código");
        } catch (IOException e) {
            return "sin código";
        }
    }

    /** Extrae el JSON de la respuesta; vacío si se cortó o no cumple el esquema. */
    static Optional<Interpretation> parseResponse(String responseBody) {
        try {
            JsonNode choice = JSON.readTree(responseBody).path("choices").path(0);
            if (!"stop".equals(choice.path("finish_reason").asText())) {
                return Optional.empty();
            }
            return ClaudeIntentInterpreter.parse(choice.path("message").path("content").asText(""));
        } catch (IOException e) {
            return Optional.empty();
        }
    }
}
