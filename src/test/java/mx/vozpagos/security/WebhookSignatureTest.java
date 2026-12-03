package mx.vozpagos.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class WebhookSignatureTest {

    // Vector de ejemplo de la especificación Standard Webhooks.
    private static final String SECRET = "whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw";
    private static final String ID = "msg_p5jXN8AQM9LWM0D4loKWxJek";
    private static final String TS = "1614265330";
    private static final byte[] BODY = "{\"test\": 2432232314}".getBytes(StandardCharsets.UTF_8);
    private static final String SIGNATURE = "v1,g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE=";
    private static final Instant NOW = Instant.ofEpochSecond(1614265330L + 30);

    @Test
    void acceptsTheReferenceSignature() {
        assertTrue(WebhookSignature.valid(SECRET, ID, TS, SIGNATURE, BODY, NOW));
        // El secreto también vale sin prefijo, y la firma puede venir entre otras.
        assertTrue(WebhookSignature.valid(SECRET.substring(6), ID, TS, "v1,AAAA v2,zzz " + SIGNATURE, BODY, NOW));
    }

    @Test
    void rejectsAnythingThatWasChanged() {
        byte[] other = "{\"test\": 2432232315}".getBytes(StandardCharsets.UTF_8);
        assertFalse(WebhookSignature.valid(SECRET, ID, TS, SIGNATURE, other, NOW));
        assertFalse(WebhookSignature.valid(SECRET, "msg_otro", TS, SIGNATURE, BODY, NOW));
        assertFalse(WebhookSignature.valid("whsec_b3Ryb3NlY3JldG8=", ID, TS, SIGNATURE, BODY, NOW));
        assertFalse(WebhookSignature.valid(SECRET, ID, TS, "v1,no-es-base64!!", BODY, NOW));
        assertFalse(WebhookSignature.valid(SECRET, ID, TS, SIGNATURE.substring(3), BODY, NOW));
    }

    @Test
    void rejectsOldFutureOrMissingData() {
        assertFalse(WebhookSignature.valid(SECRET, ID, TS, SIGNATURE, BODY, NOW.plusSeconds(600)));
        assertFalse(WebhookSignature.valid(SECRET, ID, TS, SIGNATURE, BODY, NOW.minusSeconds(600)));
        assertFalse(WebhookSignature.valid(SECRET, ID, "ayer", SIGNATURE, BODY, NOW));
        assertFalse(WebhookSignature.valid("", ID, TS, SIGNATURE, BODY, NOW));
        assertFalse(WebhookSignature.valid(SECRET, null, TS, SIGNATURE, BODY, NOW));
        assertFalse(WebhookSignature.valid(SECRET, ID, TS, null, BODY, NOW));
    }
}
