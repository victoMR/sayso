package mx.vozpagos.dialog;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.vozpagos.config.Settings;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.ChargeStatus;
import mx.vozpagos.payments.DaySales;
import mx.vozpagos.payments.PaymentGateway;
import mx.vozpagos.payments.RecurringCharges;
import mx.vozpagos.payments.TransferReceipt;
import mx.vozpagos.text.Money;

/**
 * Avisos que se adelantan: cosas que la app dice primero, sin que se las pregunten.
 *
 * <p>Todo sale de datos de la cuenta con reglas fijas; ningún modelo de lenguaje participa ni ve estas
 * cifras. Un aviso puede proponer un envío, pero proponer no es enviar: si la persona acepta, el envío
 * sigue el camino de siempre (límites, escudo anti-fraude y confirmación con su voz).
 */
public class Insights {

    public enum Kind {
        /** Un cliente pagó un cobro. */
        PAYMENT_RECEIVED,
        /** Un cobro está por vencer sin pagarse. */
        CHARGE_EXPIRING,
        /** Toca un envío que la persona hace con regularidad. */
        HABIT_DUE,
        /** Toca generar un cobro recurrente. */
        RECURRING_DUE,
        /** Queda poco del límite diario de envíos. */
        DAILY_LIMIT_LOW
    }

    /**
     * @param key   identifica el aviso para no repetirlo en la misma sesión
     * @param text  lo que el asistente dice y muestra
     * @param offer frase que se ejecuta si la persona acepta («Envía 500 pesos a María Hernández»), o null
     */
    public record Insight(Kind kind, String key, String text, String offer) {
    }

    private static final Duration EXPIRING_WINDOW = Duration.ofSeconds(90);
    private static final int MIN_HABIT_TRANSFERS = 3;
    private static final int HISTORY = 200;

    private final PaymentGateway gateway;
    private final Clock clock;
    private final Settings settings;
    private final RecurringCharges recurring;

    public Insights(PaymentGateway gateway, Clock clock, Settings settings) {
        this(gateway, clock, settings, null);
    }

    /** @param recurring agenda de cobros recurrentes, o null si no se usa */
    public Insights(PaymentGateway gateway, Clock clock, Settings settings, RecurringCharges recurring) {
        this.recurring = recurring;
        this.gateway = gateway;
        this.clock = clock;
        this.settings = settings;
    }

    /** Todos los avisos vigentes para la cuenta, del más importante al menos importante. */
    public List<Insight> current(String userId) {
        Instant now = clock.instant();
        LocalDate today = now.atZone(DaySales.MEXICO).toLocalDate();
        List<Insight> out = new ArrayList<>();
        List<Charge> charges = gateway.charges(userId);
        for (Charge c : charges) {
            if (c.status() == ChargeStatus.PAID && c.createdAt().atZone(DaySales.MEXICO).toLocalDate().equals(today)) {
                out.add(new Insight(Kind.PAYMENT_RECEIVED, "paid:" + c.id(),
                        "Te pagaron " + Money.spoken(c.amountCentavos()) + conceptOf(c) + ".", null));
            }
        }
        for (Charge c : charges) {
            if (c.status() == ChargeStatus.PENDING
                    && Duration.between(now, c.expiresAt()).compareTo(EXPIRING_WINDOW) <= 0) {
                out.add(new Insight(Kind.CHARGE_EXPIRING, "expiring:" + c.id(), "Tu cobro de "
                        + Money.spoken(c.amountCentavos()) + conceptOf(c) + " está por vencer y no lo han pagado.",
                        null));
            }
        }
        out.addAll(habits(userId, now, today));
        if (recurring != null) {
            for (RecurringCharges.Recurring r : recurring.list(userId)) {
                if (!r.dueOn(today)) {
                    continue;
                }
                String what = Money.spoken(r.amountCentavos()) + (r.concept() == null ? "" : " por " + r.concept());
                out.add(new Insight(Kind.RECURRING_DUE, "recurring:" + r.id() + ":" + r.nextDue(),
                        (r.nextDue().equals(today) ? "Hoy toca cobrar " : "Ya tocaba cobrar ") + what + ", como "
                                + r.frequency().spoken() + ". ¿Genero el cobro?",
                        "Genera el cobro recurrente de "
                                + (r.concept() == null ? Money.spoken(r.amountCentavos()) : r.concept())));
            }
        }
        long remaining = gateway.remainingDailyCentavos(userId);
        if (remaining != Long.MAX_VALUE && remaining < settings.dailyLimitCentavos() / 5) {
            out.add(new Insight(Kind.DAILY_LIMIT_LOW, "limit:" + today, remaining == 0
                    ? "Hoy ya llegaste a tu límite de envíos."
                    : "Hoy ya casi llegas a tu límite de envíos: te quedan " + Money.spoken(remaining) + ".", null));
        }
        return out;
    }

    /** Envíos con costumbre: mismo contacto, mismo monto, cada cierto número de días, y ya toca. */
    private List<Insight> habits(String userId, Instant now, LocalDate today) {
        Map<String, List<TransferReceipt>> byContact = new LinkedHashMap<>();
        for (TransferReceipt t : gateway.recentTransfers(userId, HISTORY)) {
            byContact.computeIfAbsent(t.toContactId(), k -> new ArrayList<>()).add(t);
        }
        List<Insight> out = new ArrayList<>();
        long balance = gateway.balanceCentavos(userId);
        for (List<TransferReceipt> list : byContact.values()) {
            list.sort(Comparator.comparing(TransferReceipt::executedAt));
            if (list.size() < MIN_HABIT_TRANSFERS) {
                continue;
            }
            List<TransferReceipt> last = list.subList(list.size() - MIN_HABIT_TRANSFERS, list.size());
            long amount = last.get(0).amountCentavos();
            long gap = daysBetween(last.get(0), last.get(1));
            boolean regular = gap >= 5 && gap <= 35 && Math.abs(daysBetween(last.get(1), last.get(2)) - gap) <= 1
                    && last.stream().allMatch(t -> t.amountCentavos() == amount);
            if (!regular) {
                continue;
            }
            TransferReceipt latest = last.get(2);
            LocalDate due = latest.executedAt().atZone(DaySales.MEXICO).toLocalDate().plusDays(gap);
            // Se avisa el día que toca y hasta dos días después; antes sería ruido y después ya no es costumbre.
            if (today.isBefore(due) || today.isAfter(due.plusDays(2))) {
                continue;
            }
            String every = gap == 7 ? "Cada semana" : gap >= 14 && gap <= 16 ? "Cada quincena"
                    : gap >= 28 ? "Cada mes" : "Cada " + gap + " días";
            String base = every + " le envías " + Money.spoken(amount) + " a " + latest.toDisplayName();
            String when = today.equals(due) ? " y hoy toca" : " y ya tocaba";
            String key = "habit:" + latest.toContactId() + ":" + due;
            if (balance < amount) {
                out.add(new Insight(Kind.HABIT_DUE, key, base + when + ", pero te faltan "
                        + Money.spoken(amount - balance) + ".", null));
            } else {
                out.add(new Insight(Kind.HABIT_DUE, key, base + when + ". ¿Se los envío?",
                        "Envía " + Money.spoken(amount) + " a " + latest.toDisplayName()));
            }
        }
        return out;
    }

    private static long daysBetween(TransferReceipt a, TransferReceipt b) {
        return Duration.between(a.executedAt(), b.executedAt()).toDays();
    }

    private static String conceptOf(Charge c) {
        return c.concept() == null || c.concept().isBlank() ? "" : " por " + c.concept();
    }
}
