package mx.vozpagos.dialog;

public enum Intent {
    BALANCE,
    TRANSFER,
    CHARGE,
    CONFIRM,
    CANCEL,
    HELP,
    /** Caja: cuánto se ha vendido hoy. */
    SALES,
    /** Caja: qué cobros siguen sin pagar. */
    PENDING_CHARGES,
    /** Caja: corte del día. */
    CLOSE_DAY,
    /** Cobros recurrentes: cuáles tiene programados. */
    RECURRING_LIST,
    /** Cobros recurrentes: quitar uno. */
    RECURRING_CANCEL,
    /** Cobros recurrentes: generar ahora el cobro de uno que ya toca. */
    RECURRING_RUN,
    /** Corrige un dato de la operación en curso («mejor que sean 300», «no, a Juan García»). Solo lo da la IA. */
    CORRECT,
    UNKNOWN
}
