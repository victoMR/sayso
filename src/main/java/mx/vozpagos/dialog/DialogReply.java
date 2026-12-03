package mx.vozpagos.dialog;

import mx.vozpagos.payments.Charge;
import mx.vozpagos.security.ConfirmationResult;
import mx.vozpagos.security.PendingOperation;

/**
 * Respuesta del motor de diálogo.
 *
 * @param say          lo que el bot dice (español de México)
 * @param state        estado de la conversación después de este turno
 * @param pending      operación que espera confirmación por voz, o null
 * @param charge       cobro recién creado, o null
 * @param confirmation resultado del intento de confirmación por voz, o null
 */
public record DialogReply(String say, DialogState state, PendingOperation pending, Charge charge,
                          ConfirmationResult confirmation) {
}
