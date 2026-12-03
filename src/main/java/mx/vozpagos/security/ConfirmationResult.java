package mx.vozpagos.security;

import mx.vozpagos.payments.TransferReceipt;

/** Resultado de un intento de confirmación por voz. */
public record ConfirmationResult(Outcome outcome, int attemptsLeft, TransferReceipt receipt, String detail) {

    public enum Outcome {
        /** Voz y código correctos; la transferencia se ejecutó. */
        APPROVED,
        /** El código dicho no coincide. La operación sigue pendiente si quedan intentos. */
        CHALLENGE_MISMATCH,
        /** La voz no coincide con la del titular. */
        VOICE_MISMATCH,
        /** Audio inservible (formato, duración, silencio). */
        INVALID_AUDIO,
        /** El monto exige un segundo factor que no se presentó o no es válido. */
        SECOND_FACTOR_REQUIRED,
        /** Se agotaron los intentos; la operación quedó cancelada. */
        TOO_MANY_ATTEMPTS,
        /** La operación venció; quedó cancelada. */
        EXPIRED,
        /** El usuario no tiene voz registrada; la operación quedó cancelada. */
        NOT_ENROLLED,
        /** Demasiados fallos de voz seguidos; confirmaciones bloqueadas temporalmente. */
        LOCKED,
        /** Voz correcta pero la pasarela rechazó el pago; la operación quedó cancelada. */
        PAYMENT_FAILED,
        /** La operación no existe o es de otro usuario. */
        NOT_FOUND,
        /** La operación ya terminó (completada, cancelada o vencida). */
        NOT_PENDING
    }

    static ConfirmationResult of(Outcome outcome, int attemptsLeft) {
        return new ConfirmationResult(outcome, attemptsLeft, null, null);
    }

    /** ¿La operación sigue viva y se puede reintentar? */
    public boolean retryable() {
        return attemptsLeft > 0 && (outcome == Outcome.CHALLENGE_MISMATCH || outcome == Outcome.VOICE_MISMATCH
                || outcome == Outcome.INVALID_AUDIO || outcome == Outcome.SECOND_FACTOR_REQUIRED);
    }
}
