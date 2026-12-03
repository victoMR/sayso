package mx.vozpagos.ai;

import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.dialog.DialogEngine;
import mx.vozpagos.dialog.DialogReply;
import mx.vozpagos.dialog.DialogSession;
import mx.vozpagos.dialog.DialogState;
import mx.vozpagos.dialog.Intent;
import mx.vozpagos.dialog.IntentInterpreter;
import mx.vozpagos.dialog.Interpretation;
import org.junit.jupiter.api.Test;

/** Lo que se le manda a Groq, cómo se lee su respuesta y el orden de la cadena (sin llamar a la red). */
class GroqIntentInterpreterTest {

    private static final IntentInterpreter.Context CTX = new IntentInterpreter.Context("mándale 200 a Juan",
            DialogState.IDLE, null, List.of(), List.of(), List.of());

    @Test
    void requestAsksForStrictJsonSchemaAndCarriesNoKey() throws Exception {
        JsonNode body = new ObjectMapper().readTree(GroqIntentInterpreter.requestBody("openai/gpt-oss-120b", CTX));
        assertEquals("openai/gpt-oss-120b", body.path("model").asText());
        JsonNode format = body.path("response_format");
        assertEquals("json_schema", format.path("type").asText());
        assertTrue(format.path("json_schema").path("strict").asBoolean());
        JsonNode schema = format.path("json_schema").path("schema");
        assertFalse(schema.path("additionalProperties").asBoolean(true));
        assertEquals(schema.path("properties").size(), schema.path("required").size());
        assertEquals("system", body.path("messages").path(0).path("role").asText());
        assertTrue(body.path("messages").path(1).path("content").asText().endsWith("<frase>mándale 200 a Juan</frase>"));
    }

    @Test
    void readsACompletedAnswer() {
        Interpretation i = GroqIntentInterpreter.parseResponse("""
                {"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":
                "{\\"intent\\":\\"TRANSFER\\",\\"contact\\":\\"Juan\\",\\"amount_centavos\\":20000,\\"same_amount_as_last_time\\":false,\\"concept\\":\\"\\"}"}}]}
                """).orElseThrow();
        assertEquals(Intent.TRANSFER, i.intent());
        assertEquals("Juan", i.contact());
        assertEquals(20_000L, i.amountCentavos());
    }

    @Test
    void ignoresTruncatedOrMalformedAnswers() {
        assertTrue(GroqIntentInterpreter.parseResponse(
                "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"{\"}}]}").isEmpty());
        assertTrue(GroqIntentInterpreter.parseResponse("{\"error\":{\"message\":\"x\"}}").isEmpty());
        assertTrue(GroqIntentInterpreter.parseResponse("<html>").isEmpty());
    }

    private static IntentInterpreter fixed(String name, Interpretation answer) {
        return new IntentInterpreter() {
            @Override
            public Optional<Interpretation> interpret(Context context) {
                return Optional.ofNullable(answer);
            }

            @Override
            public String name() {
                return name;
            }
        };
    }

    @Test
    void chainUsesTheFirstInterpreterThatAnswers() {
        Fixture f = new Fixture();
        Interpretation transfer = new Interpretation(Intent.TRANSFER, "Juan Pérez", 20_000L, false, null);

        DialogEngine groqFirst = new DialogEngine(f.gateway, f.confirmations, f.settings,
                List.of(fixed("groq", transfer), fixed("claude", transfer)));
        DialogSession s1 = new DialogSession("s1", USER, f.clock.instant());
        DialogReply r1 = groqFirst.handle(s1, "pásale doscientos al Juan Pérez porfa");
        assertEquals(20_000L, r1.pending().amountCentavos());
        assertEquals("groq", s1.understoodBy());
        assertEquals("groq, claude, reglas", groqFirst.interpreterName());
        groqFirst.handle(s1, "cancelar");

        DialogEngine groqDown = new DialogEngine(f.gateway, f.confirmations, f.settings,
                List.of(fixed("groq", null), fixed("claude", transfer)));
        DialogSession s2 = new DialogSession("s2", USER, f.clock.instant());
        groqDown.handle(s2, "pásale doscientos al Juan Pérez porfa");
        assertEquals("claude", s2.understoodBy());
        groqDown.handle(s2, "cancelar");

        DialogEngine allDown = new DialogEngine(f.gateway, f.confirmations, f.settings,
                List.of(fixed("groq", null), fixed("claude", null)));
        DialogSession s3 = new DialogSession("s3", USER, f.clock.instant());
        DialogReply r3 = allDown.handle(s3, "Transfiere 200 pesos a Juan Pérez");
        assertEquals(20_000L, r3.pending().amountCentavos());
        assertEquals("reglas", s3.understoodBy());
    }
}
