package mx.vozpagos.api;

import mx.vozpagos.payments.Charge;
import mx.vozpagos.security.PendingOperation;
import mx.vozpagos.text.Money;

/** Objetos JSON de entrada y salida de la API. */
public final class Dtos {

    private Dtos() {
    }

    public record UtteranceRequest(String text) {
        public UtteranceRequest {
            text = Text.clean(text, Text.LONG);
        }
    }

    public record ChargeRequest(Long amountCentavos, String concept) {
        public ChargeRequest {
            concept = Text.clean(concept, Text.SHORT);
        }
    }

    /**
     * @param demoPaymentsEnabled los cobros son de demostración (se pueden simular pagos)
     * @param realCharges         «Cobrar» genera cobros CoDi reales; «Enviar» sigue siendo demostración
     * @param accessRequired      a este navegador le falta escribir el código de acceso de la demo
     */
    public record StatusResponse(String voiceMode, String gateway, boolean enrolled, int minEnrollSamples,
                                 boolean demoPaymentsEnabled, String interpreter, boolean realCharges,
                                 boolean accessRequired, String receiving) {
    }

    public record EnrollmentResponse(boolean enrolled, String say) {
    }

    public record PendingDto(String operationId, String challengePhrase, long amountCentavos,
                             String amountDisplay, String recipient, String expiresAt, int attemptsLeft) {

        static PendingDto from(PendingOperation op, int attemptsLeft) {
            return new PendingDto(op.id(), op.challengePhrase(), op.amountCentavos(),
                    Money.display(op.amountCentavos()), op.recipient().displayName(), op.expiresAt().toString(),
                    attemptsLeft);
        }
    }

    /**
     * @param channel   QR (hay un código que mostrar) o PUSH (se envió al celular de quien paga)
     * @param phoneTail últimos dígitos del celular en un cobro PUSH, o null
     * @param payload   texto del código; null si el cobro no tiene código (PUSH o LINK)
     * @param url       dirección del link de pago en un cobro LINK (null en demostración)
     * @param split     cuenta dividida: cuántas personas pagan este código y cuántas ya pagaron; o null
     */
    public record ChargeDto(String id, long amountCentavos, String amountDisplay, String concept, String status,
                            String payload, String expiresAt, String channel, String phoneTail, String url,
                            SplitDto split) {

        static ChargeDto from(Charge c, mx.vozpagos.payments.PaymentGateway.Split split) {
            boolean code = !c.push() && !c.link();
            return new ChargeDto(c.id(), c.amountCentavos(), Money.display(c.amountCentavos()), c.concept(),
                    c.status().name(), code ? c.payload() : null, c.expiresAt().toString(),
                    c.push() ? "PUSH" : c.link() ? "LINK" : "QR", c.phoneTail(), c.linkUrl(),
                    split == null ? null : new SplitDto(split.people(), split.paid(),
                            Money.display(c.amountCentavos() * split.people())));
        }
    }

    /**
     * Comprobante de un cobro pagado, listo para compartir como texto.
     *
     * @param demo true si el pago fue simulado: el texto lo dice
     */
    public record ReceiptDto(String folio, String amountDisplay, String concept, String issuedAt, boolean demo,
                             String text) {
    }

    /** Resumen del día para el modo mostrador. */
    public record CounterDto(int salesCount, String totalDisplay, int pendingCount, String pendingDisplay) {
    }

    /** @param totalDisplay lo que suma la cuenta completa */
    public record SplitDto(int people, int paid, String totalDisplay) {
    }

    /** Reporte de caja: ventas de hoy, cobros sin pagar o corte del día. */
    public record SalesReportDto(String kind, int salesCount, String totalDisplay,
                                 java.util.List<ConceptDto> byConcept, int pendingCount, String pendingDisplay,
                                 java.util.List<PendingChargeDto> pending, int expiredCount) {
    }

    public record ConceptDto(String concept, int count, String totalDisplay) {
    }

    public record PendingChargeDto(String amountDisplay, String concept, long minutesAgo) {
    }

    /** Aviso del escudo anti-fraude que espera la decisión de la persona. */
    public record RiskDto(String recipient, String amountDisplay, java.util.List<String> reasons) {
    }

    /**
     * Respuesta de un turno de conversación.
     *
     * @param outcome      resultado del intento de confirmación por voz (solo en /confirmations), o null
     * @param report       reporte de caja de este turno, o null
     * @param risk         aviso del escudo anti-fraude pendiente de respuesta, o null
     * @param understoodBy quién entendió la frase: «claude» o «reglas» (null fuera de /utterances)
     */
    public record ReplyDto(String sessionId, String say, String state, PendingDto pending, ChargeDto charge,
                           String outcome, Long balanceCentavos, String balanceDisplay, String understoodBy, RiskDto risk, SalesReportDto report,
                           InsightDto insight, java.util.List<RecurringDto> recurring) {
    }

    /** Un cobro recurrente, para la lista en pantalla. {@code when}: «toca hoy», «toca el 10 de diciembre»… */
    public record RecurringDto(String amountDisplay, String concept, String frequency, String when) {
    }

    /**
     * Aviso que la app dice primero.
     *
     * @param action frase que la interfaz envía si la persona acepta la propuesta, o null
     */
    public record InsightDto(String kind, String text, String action) {
        public static InsightDto from(mx.vozpagos.dialog.Insights.Insight i) {
            return i == null ? null : new InsightDto(i.kind().name(), i.text(), i.offer());
        }
    }
}
