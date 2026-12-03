package mx.vozpagos.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Verificación de firmas Standard Webhooks (https://www.standardwebhooks.com), el esquema con el que Pey
 * firma sus avisos.
 *
 * <p>Se firma {@code id.timestamp.cuerpo} con HMAC-SHA256; la llave es el secreto en base64 (con o sin el
 * prefijo {@code whsec_}). El encabezado de firma puede traer varias, separadas por espacios, cada una como
 * {@code v1,<base64>}. El cuerpo se verifica tal como llegó, byte por byte.
 */
public final class WebhookSignature {

    /** Un aviso con más de cinco minutos de diferencia se rechaza, para que no se pueda repetir uno viejo. */
    public static final Duration TOLERANCE = Duration.ofMinutes(5);
    private static final String PREFIX = "whsec_";

    private WebhookSignature() {
    }

    public static boolean valid(String secret, String id, String timestamp, String signatures, byte[] body,
                                Instant now) {
        if (secret == null || secret.isBlank() || id == null || id.isBlank() || timestamp == null
                || signatures == null || body == null) {
            return false;
        }
        long seconds;
        try {
            seconds = Long.parseLong(timestamp.strip());
        } catch (NumberFormatException e) {
            return false;
        }
        if (Duration.between(Instant.ofEpochSecond(seconds), now).abs().compareTo(TOLERANCE) > 0) {
            return false;
        }
        byte[] expected;
        try {
            expected = sign(secret, id, timestamp.strip(), body);
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            return false;
        }
        boolean match = false;
        for (String candidate : signatures.strip().split("\\s+")) {
            int comma = candidate.indexOf(',');
            if (comma < 0 || !candidate.substring(0, comma).equals("v1")) {
                continue;
            }
            try {
                // Sin atajos: se comparan todas en tiempo constante.
                match |= MessageDigest.isEqual(expected, Base64.getDecoder().decode(candidate.substring(comma + 1)));
            } catch (IllegalArgumentException e) {
                // firma mal formada: no coincide
            }
        }
        return match;
    }

    /** Firma en bruto. Pública para poder firmar avisos de prueba. */
    public static byte[] sign(String secret, String id, String timestamp, byte[] body)
            throws GeneralSecurityException {
        String raw = secret.strip();
        byte[] key = Base64.getDecoder().decode(raw.startsWith(PREFIX) ? raw.substring(PREFIX.length()) : raw);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        mac.update((id + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8));
        return mac.doFinal(body);
    }

    /** Valor del encabezado {@code webhook-signature} para un aviso de prueba. */
    public static String header(String secret, String id, String timestamp, byte[] body) {
        try {
            return "v1," + Base64.getEncoder().encodeToString(sign(secret, id, timestamp, body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
