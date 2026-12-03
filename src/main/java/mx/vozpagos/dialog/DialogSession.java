package mx.vozpagos.dialog;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import mx.vozpagos.payments.Contact;
import mx.vozpagos.payments.DaySales;
import mx.vozpagos.security.FraudShield;

/** Estado de una conversación. Lo modifica únicamente {@link DialogEngine}. */
public final class DialogSession {

    private final String id;
    private final String userId;

    DialogState state = DialogState.IDLE;
    Contact contact;
    String contactQuery;
    List<Contact> candidates = List.of();
    Long amountCentavos;
    String concept;
    String pendingOperationId;
    /** Pidió «lo mismo que la otra vez»: el monto se toma del historial al saber el contacto. */
    boolean repeatLastAmount;
    /** Aviso para anteponer a la siguiente respuesta («La última vez le enviaste 500 pesos.»). */
    String note;
    /** Presión detectada en la frase de este turno. */
    FraudShield.Pressure turnPressure = FraudShield.Pressure.NONE;
    /** Presión acumulada durante la operación en curso. */
    FraudShield.Pressure pressure = FraudShield.Pressure.NONE;
    /** La persona ya vio el aviso del escudo y decidió continuar. */
    boolean riskAcknowledged;
    /** Motivos del aviso del escudo mientras se espera su decisión. */
    List<String> riskReasons = List.of();
    /** Reporte de caja del último turno (ventas, pendientes o corte), o null. */
    SalesReport report;
    /** Cada cuánto se repite el cobro que se está armando, o null si es un cobro de una vez. */
    mx.vozpagos.payments.RecurringCharges.Frequency frequency;
    /** Celular (10 dígitos) al que se enviará el cobro que se está armando, o null si sale con código. */
    String phone;
    /** Celular dicho en este turno, ya retirado de la frase, o null. */
    String turnPhone;
    /** El cobro que se está armando sale como link de pago para compartir. */
    boolean link;
    /** En este turno la persona pidió un link. */
    boolean turnLink;
    /** Cuenta dividida: entre cuántas personas (el monto del cobro es la parte de cada una), o null. */
    Integer splitPeople;
    /** Cuenta de fiado que salda el cobro que se está armando, o null. */
    String tabId;
    /** Productos y cantidades del carrito dictado que se está cobrando, o null. */
    java.util.Map<String, Integer> cartLines;
    /** Cuenta dividida: propina incluida, en por ciento (cero si no hay). */
    int splitTip;
    /** Cuenta dividida: quien cobra es parte de la cuenta y ya pagó; su parte no se cobra. */
    boolean splitMine;
    /** En este turno la persona dijo o cambió cada cuánto. */
    boolean frequencyChanged;
    /** Cobros recurrentes listados en el último turno, o null. */
    List<mx.vozpagos.payments.RecurringCharges.Recurring> recurringList;
    /** Avisos ya dichos en esta sesión, para no repetirlos. */
    final java.util.Set<String> deliveredInsights = new java.util.HashSet<>();
    /** Aviso entregado en la última respuesta, o null. */
    Insights.Insight insight;
    /** Orden que se ejecuta si la persona acepta la propuesta del último aviso, o null. */
    String offer;
    Instant offerAt;
    /** Quién entendió el último turno: «claude» o «reglas». */
    String understoodBy;
    /** Últimos turnos, para que el intérprete entienda referencias («a él», «mejor 300»). */
    final Deque<String> history = new ArrayDeque<>();
    private volatile Instant lastActivity;

    public DialogSession(String id, String userId, Instant now) {
        this.id = id;
        this.userId = userId;
        this.lastActivity = now;
    }

    public String id() {
        return id;
    }

    public String userId() {
        return userId;
    }

    public synchronized DialogState state() {
        return state;
    }

    public synchronized String pendingOperationId() {
        return pendingOperationId;
    }

    public synchronized String understoodBy() {
        return understoodBy;
    }

    /** Reporte de caja para mostrar en pantalla. {@code kind}: SALES, PENDING_CHARGES o CLOSE_DAY. */
    public record SalesReport(String kind, DaySales sales, java.time.Instant at) {
    }

    public synchronized List<mx.vozpagos.payments.RecurringCharges.Recurring> recurringList() {
        return recurringList;
    }

    public synchronized Insights.Insight insight() {
        return insight;
    }

    public synchronized SalesReport report() {
        return report;
    }

    /** Aviso del escudo anti-fraude que espera respuesta, o null. */
    public record RiskWarning(String recipient, long amountCentavos, List<String> reasons) {
    }

    public synchronized RiskWarning riskWarning() {
        if (state != DialogState.AWAITING_RISK_CONFIRMATION || contact == null || amountCentavos == null) {
            return null;
        }
        return new RiskWarning(contact.displayName(), amountCentavos, riskReasons);
    }

    synchronized void remember(String line) {
        history.addLast(line);
        while (history.size() > 6) {
            history.removeFirst();
        }
    }

    public Instant lastActivity() {
        return lastActivity;
    }

    public void touch(Instant now) {
        this.lastActivity = now;
    }

    void reset() {
        state = DialogState.IDLE;
        contact = null;
        contactQuery = null;
        candidates = List.of();
        amountCentavos = null;
        concept = null;
        frequency = null;
        phone = null;
        link = false;
        splitPeople = null;
        splitTip = 0;
        splitMine = false;
        tabId = null;
        cartLines = null;
        pendingOperationId = null;
        repeatLastAmount = false;
        note = null;
        pressure = FraudShield.Pressure.NONE;
        riskAcknowledged = false;
        riskReasons = List.of();
    }
}
