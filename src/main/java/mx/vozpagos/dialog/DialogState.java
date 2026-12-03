package mx.vozpagos.dialog;

public enum DialogState {
    /** Sin operación en curso. */
    IDLE,
    /** Transferencia: falta saber a quién. */
    AWAITING_CONTACT,
    /** Transferencia: hay varios contactos que coinciden y hay que elegir uno. */
    AWAITING_CONTACT_CHOICE,
    /** Transferencia: falta el monto. */
    AWAITING_AMOUNT,
    /** Transferencia en pausa por el escudo anti-fraude; espera que la persona decida si continúa. */
    AWAITING_RISK_CONFIRMATION,
    /** Transferencia leída al usuario; espera la frase de confirmación con su voz. */
    AWAITING_VOICE_CONFIRMATION,
    /** Cobro: falta el monto. */
    AWAITING_CHARGE_AMOUNT,
    /** Cobro leído al usuario; espera un "sí". */
    AWAITING_CHARGE_CONFIRMATION
}
