package mx.vozpagos.payments;

import java.util.List;

/**
 * Frontera con el sistema de pagos (banco / CoDi). Todos los montos van en centavos enteros.
 * Las implementaciones lanzan {@link PaymentException} con un mensaje apto para el usuario.
 */
public interface PaymentGateway {

    /** Saldo disponible de la cuenta, en centavos. */
    long balanceCentavos(String accountId);

    /** Contactos de la cuenta cuyo nombre o alias coincide con la búsqueda (puede haber 0, 1 o varios). */
    List<Contact> findContacts(String accountId, String query);

    /**
     * Ejecuta una transferencia. Debe ser idempotente: repetir la misma solicitud con la misma
     * llave devuelve el mismo comprobante sin mover dinero dos veces.
     */
    TransferReceipt transfer(TransferRequest request);

    /** Crea una solicitud de cobro (modo terminal / punto de venta). No mueve dinero. */
    Charge createCharge(String accountId, long amountCentavos, String concept);

    /**
     * Crea un cobro que llega como notificación al celular de quien paga (10 dígitos), sin código que
     * mostrar. No mueve dinero.
     */
    default Charge createPushCharge(String accountId, long amountCentavos, String concept, String phone) {
        throw new PaymentException(PaymentException.Code.NOT_IMPLEMENTED,
                "Esta pasarela no puede cobrar por celular.");
    }

    /** Crea un cobro como link de pago para compartir (por mensaje, por ejemplo). No mueve dinero. */
    default Charge createLinkCharge(String accountId, long amountCentavos, String concept) {
        throw new PaymentException(PaymentException.Code.NOT_IMPLEMENTED,
                "Esta pasarela no puede generar links de cobro.");
    }

    /**
     * Cuenta dividida: el mismo código lo pagan varias personas, cada una su parte.
     *
     * @param people cuántas personas pagan
     * @param paid   cuántas ya pagaron
     */
    /** true si {@link #createLinkCharge} entrega una página de pago que se puede abrir. */
    default boolean payLinks() {
        return false;
    }

    record Split(int people, int paid) {
    }

    /** Marca un cobro con código como cuenta dividida entre {@code people} personas. */
    default void registerSplit(String chargeId, int people) {
        throw new PaymentException(PaymentException.Code.NOT_IMPLEMENTED,
                "Esta pasarela no puede dividir la cuenta.");
    }

    /** Avance de una cuenta dividida, o null si el cobro no lo es. */
    default Split split(String chargeId) {
        return null;
    }

    /** Estado actual de un cobro. */
    Charge chargeStatus(String chargeId);

    /**
     * Cuánto puede enviar todavía hoy la cuenta, para rechazar antes de pedir la voz.
     * Si el banco no lo informa, se devuelve {@link Long#MAX_VALUE} y el límite se valida al transferir.
     */
    default long remainingDailyCentavos(String accountId) {
        return Long.MAX_VALUE;
    }

    /** Todos los contactos de la cuenta (para que el asistente sepa a quién puede referirse la persona). */
    default List<Contact> contacts(String accountId) {
        return List.of();
    }

    /** Todos los cobros creados por la cuenta, con su estado al momento (para el corte de caja). */
    default List<Charge> charges(String accountId) {
        return List.of();
    }

    /** Últimas transferencias enviadas, de la más reciente a la más antigua. */
    default List<TransferReceipt> recentTransfers(String accountId, int limit) {
        return List.of();
    }
}
