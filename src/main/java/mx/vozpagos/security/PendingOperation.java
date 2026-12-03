package mx.vozpagos.security;

import java.time.Instant;
import mx.vozpagos.payments.Contact;

/**
 * Transferencia leída al usuario que espera la confirmación por voz.
 * La confirmación queda ligada a ESTA operación: id, monto, destinatario y código de reto.
 * El estado solo lo cambia {@link ConfirmationService}.
 */
public final class PendingOperation {

    public enum Status {
        PENDING,
        COMPLETED,
        CANCELLED,
        EXPIRED,
        FAILED
    }

    private final String id;
    private final String userId;
    private final Contact recipient;
    private final long amountCentavos;
    private final String challenge;
    private final Instant createdAt;
    private final Instant expiresAt;
    private int attempts;
    private Status status = Status.PENDING;

    PendingOperation(String id, String userId, Contact recipient, long amountCentavos, String challenge,
                     Instant createdAt, Instant expiresAt) {
        this.id = id;
        this.userId = userId;
        this.recipient = recipient;
        this.amountCentavos = amountCentavos;
        this.challenge = challenge;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public String id() {
        return id;
    }

    public String userId() {
        return userId;
    }

    public Contact recipient() {
        return recipient;
    }

    public long amountCentavos() {
        return amountCentavos;
    }

    /** Dígitos del reto, por ejemplo "4719". */
    public String challenge() {
        return challenge;
    }

    /** Frase que el usuario debe decir: "confirmo, código 4 7 1 9". */
    public String challengePhrase() {
        return "confirmo, código " + String.join(" ", challenge.split(""));
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    public synchronized int attempts() {
        return attempts;
    }

    public synchronized Status status() {
        return status;
    }

    synchronized void incrementAttempts() {
        attempts++;
    }

    synchronized void setStatus(Status status) {
        this.status = status;
    }
}
