package mx.vozpagos.payments;

/** Error de negocio de la pasarela de pagos. El mensaje está en español y se puede leer al usuario. */
public class PaymentException extends RuntimeException {

    public enum Code {
        INVALID_AMOUNT,
        INSUFFICIENT_FUNDS,
        LIMIT_EXCEEDED,
        UNKNOWN_ACCOUNT,
        UNKNOWN_CONTACT,
        UNKNOWN_CHARGE,
        IDEMPOTENCY_CONFLICT,
        INVALID_REQUEST,
        NOT_IMPLEMENTED,
        /** El proveedor de cobros no respondió o rechazó la solicitud. */
        GATEWAY_UNAVAILABLE
    }

    private final Code code;

    public PaymentException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
