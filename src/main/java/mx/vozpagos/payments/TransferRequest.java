package mx.vozpagos.payments;

/** Solicitud de transferencia. La llave de idempotencia identifica de forma única la operación. */
public record TransferRequest(String fromAccountId, String toContactId, long amountCentavos, String idempotencyKey) {
}
