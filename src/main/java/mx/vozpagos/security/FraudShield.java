package mx.vozpagos.security;

import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import mx.vozpagos.payments.Contact;
import mx.vozpagos.payments.TransferReceipt;

/**
 * Escudo anti-fraude: detecta señales de ingeniería social antes de pedir la voz.
 *
 * <p>La huella de voz no frena este fraude, porque quien envía sí es el titular: alguien lo convenció
 * por teléfono o mensaje. Por eso, cuando un envío se ve inusual, el asistente hace una pausa y pregunta.
 *
 * <p>Es código determinista. Un modelo de lenguaje puede aportar una señal («la frase muestra presión»),
 * pero ni decide la pausa ni puede quitarla.
 */
public class FraudShield {

    /** Qué tanta presión se nota en lo que dijo la persona. */
    public enum Pressure {
        NONE,
        /** Prisa: «rápido», «es urgente». */
        URGENCY,
        /** Alguien más se lo pide: «me hablaron del banco», «me están pidiendo». */
        THIRD_PARTY
    }

    public enum Signal {
        NEW_CONTACT_HIGH_AMOUNT(2, "es la primera vez que le envías y es un monto alto"),
        UNUSUAL_AMOUNT(2, "es mucho más de lo que le sueles enviar"),
        URGENCY(2, "mencionaste que es urgente"),
        THIRD_PARTY(3, "parece que alguien más te lo está pidiendo"),
        NIGHT(1, "es de madrugada");

        private final int points;
        private final String reason;

        Signal(int points, String reason) {
            this.points = points;
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }

    /**
     * Umbrales del escudo.
     *
     * @param minAmountCentavos  por debajo de esto nunca se hace pausa
     * @param highAmountCentavos «monto alto» para un contacto al que nunca se le ha enviado
     * @param unusualFactor      cuántas veces el mayor envío anterior al mismo contacto cuenta como inusual
     * @param pauseAtPoints      puntos de señales a partir de los cuales se hace la pausa
     */
    public record Policy(long minAmountCentavos, long highAmountCentavos, int unusualFactor, int pauseAtPoints) {
        public static Policy defaults() {
            return new Policy(50_000L, 100_000L, 3, 3);
        }
    }

    /** Resultado: las señales encontradas y si hay que hacer la pausa. */
    public record Assessment(List<Signal> signals, boolean pause) {
        public List<String> reasons() {
            return signals.stream().map(Signal::reason).toList();
        }
    }

    /** Escudo apagado: nunca hace pausa. */
    public static final FraudShield DISABLED = new FraudShield(null, null, Policy.defaults()) {
        @Override
        public Assessment assess(String userId, Contact contact, long amountCentavos, Pressure pressure,
                                 List<TransferReceipt> history) {
            return new Assessment(List.of(), false);
        }

        @Override
        public void record(String userId, String outcome, String detail) {
            // nada
        }
    };

    private static final ZoneId MEXICO = ZoneId.of("America/Mexico_City");
    private static final int NIGHT_START_HOUR = 0;
    private static final int NIGHT_END_HOUR = 5;

    // Sobre texto normalizado (minúsculas, sin acentos).
    private static final Pattern URGENCY = Pattern.compile(
            "\\b(urgente|urgencia|urge|rapido|apurate|ya mismo|ahorita mismo|de inmediato|inmediatamente"
                    + "|emergencia|antes de que)\\b");
    private static final Pattern THIRD_PARTY = Pattern.compile(
            "\\bme (lo )?(estan |esta )?(pidiendo|pidieron|pidio|piden|pide|dijeron|dijo|dicen|hablaron|hablo"
                    + "|llamaron|llamo|marcaron|marco|escribieron|escribio|exigen|exige|amenaz\\w*)\\b"
                    + "|\\b(del|el|un) (banco|sat|ejecutivo|asesor|licenciado)\\b|\\bpremio\\b|\\bsorteo\\b"
                    + "|\\bsecuestr\\w*|\\bextorsi\\w*|\\bcuenta segura\\b|\\bbloquear\\w* (mi|la|tu) cuenta\\b");

    private final Clock clock;
    private final AuditLog audit;
    private final Policy policy;

    public FraudShield(Clock clock, AuditLog audit, Policy policy) {
        this.clock = clock;
        this.audit = audit;
        this.policy = policy;
    }

    /** Presión que se nota en una frase ya normalizada. */
    public static Pressure pressureIn(String normalized) {
        if (normalized == null || normalized.isBlank()) {
            return Pressure.NONE;
        }
        if (THIRD_PARTY.matcher(normalized).find()) {
            return Pressure.THIRD_PARTY;
        }
        return URGENCY.matcher(normalized).find() ? Pressure.URGENCY : Pressure.NONE;
    }

    public static Pressure stronger(Pressure a, Pressure b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }

    /**
     * Evalúa un envío ya validado (contacto existente, dentro de límites).
     *
     * @param history envíos anteriores de la cuenta, cualquier orden
     */
    public Assessment assess(String userId, Contact contact, long amountCentavos, Pressure pressure,
                             List<TransferReceipt> history) {
        List<Signal> signals = new ArrayList<>();
        long maxToContact = history.stream().filter(t -> t.toContactId().equals(contact.id()))
                .mapToLong(TransferReceipt::amountCentavos).max().orElse(0L);
        if (maxToContact == 0 && amountCentavos >= policy.highAmountCentavos()) {
            signals.add(Signal.NEW_CONTACT_HIGH_AMOUNT);
        } else if (maxToContact > 0 && amountCentavos >= policy.highAmountCentavos()
                && amountCentavos >= maxToContact * policy.unusualFactor()) {
            signals.add(Signal.UNUSUAL_AMOUNT);
        }
        if (pressure == Pressure.THIRD_PARTY) {
            signals.add(Signal.THIRD_PARTY);
        } else if (pressure == Pressure.URGENCY) {
            signals.add(Signal.URGENCY);
        }
        int hour = clock.instant().atZone(MEXICO).getHour();
        if (hour >= NIGHT_START_HOUR && hour < NIGHT_END_HOUR) {
            signals.add(Signal.NIGHT);
        }
        int points = signals.stream().mapToInt(s -> s.points).sum();
        boolean pause = amountCentavos >= policy.minAmountCentavos() && points >= policy.pauseAtPoints();
        return new Assessment(List.copyOf(signals), pause);
    }

    /** Deja constancia en la bitácora: PAUSED, CONTINUED o STOPPED. Sin texto de la conversación. */
    public void record(String userId, String outcome, String detail) {
        audit.record(new AuditEvent(clock.instant(), userId, "FRAUD_SHIELD", null, outcome, detail));
    }
}
