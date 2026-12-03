package mx.vozpagos.payments;

import java.time.Instant;

/** Comprobante de una transferencia ejecutada. */
public record TransferReceipt(String transferId, String fromAccountId, String toContactId, String toDisplayName,
                              long amountCentavos, long balanceAfterCentavos, Instant executedAt) {
}
