package mx.vozpagos.payments;

import java.time.Instant;

/**
 * Solicitud de cobro (modo terminal). {@code payload} es el texto que se codifica en el código QR: con la
 * pasarela de Pey es la cadena real de CoDi; con la de demostración es un texto que NO es CoDi.
 *
 * <p>Un cobro enviado como notificación al celular no tiene código: su {@code payload} es
 * {@code push:} seguido de los últimos cuatro dígitos del celular (el número completo no se guarda).
 * Un cobro con link de pago lleva {@code link:} seguido de la dirección para compartir.
 */
public record Charge(String id, String accountId, long amountCentavos, String concept, ChargeStatus status,
                     String payload, Instant createdAt, Instant expiresAt) {

    public static final String PUSH_PREFIX = "push:";

    /** Payload de un cobro por notificación: solo conserva la terminación del celular. */
    public static String pushPayload(String phone) {
        return PUSH_PREFIX + phone.substring(Math.max(0, phone.length() - 4));
    }

    /** ¿Se envió como notificación al celular (sin código que mostrar)? */
    public boolean push() {
        return payload != null && payload.startsWith(PUSH_PREFIX);
    }

    /** Últimos dígitos del celular al que se envió, o null si es un cobro con código. */
    public String phoneTail() {
        return push() ? payload.substring(PUSH_PREFIX.length()) : null;
    }

    public static final String LINK_PREFIX = "link:";

    /** ¿Es un link de pago para compartir (sin código que mostrar)? */
    public boolean link() {
        return payload != null && payload.startsWith(LINK_PREFIX);
    }

    /** Dirección del link de pago, o null si no es un link o es de demostración. */
    public String linkUrl() {
        return link() && payload.length() > LINK_PREFIX.length() ? payload.substring(LINK_PREFIX.length()) : null;
    }

    public Charge withStatus(ChargeStatus newStatus) {
        return new Charge(id, accountId, amountCentavos, concept, newStatus, payload, createdAt, expiresAt);
    }
}
