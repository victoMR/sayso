package mx.vozpagos.payments;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Ventas de un día, calculadas a partir de los cobros de la cuenta. Las cifras salen siempre de aquí,
 * nunca de un modelo de lenguaje.
 *
 * @param day           el día (hora de México)
 * @param salesCount    cobros pagados ese día
 * @param salesCentavos total cobrado
 * @param byConcept     ventas agrupadas por concepto, de mayor a menor
 * @param pending       cobros de ese día que siguen sin pagar, del más antiguo al más reciente
 * @param expiredCount  cobros de ese día que vencieron sin pagarse
 */
public record DaySales(LocalDate day, int salesCount, long salesCentavos, List<ConceptTotal> byConcept,
                       List<Charge> pending, int expiredCount) {

    public static final ZoneId MEXICO = ZoneId.of("America/Mexico_City");
    public static final String NO_CONCEPT = "sin concepto";

    public record ConceptTotal(String concept, int count, long centavos) {
    }

    public long pendingCentavos() {
        return pending.stream().mapToLong(Charge::amountCentavos).sum();
    }

    /** Resume los cobros creados en {@code day}; ignora los de otros días. */
    public static DaySales of(List<Charge> charges, LocalDate day) {
        Map<String, long[]> totals = new LinkedHashMap<>();
        List<Charge> pending = new ArrayList<>();
        int sales = 0;
        int expired = 0;
        long total = 0;
        for (Charge c : charges) {
            if (!c.createdAt().atZone(MEXICO).toLocalDate().equals(day)) {
                continue;
            }
            switch (c.status()) {
                case PAID -> {
                    sales++;
                    total = Math.addExact(total, c.amountCentavos());
                    long[] t = totals.computeIfAbsent(conceptKey(c), k -> new long[2]);
                    t[0]++;
                    t[1] = Math.addExact(t[1], c.amountCentavos());
                }
                case PENDING -> pending.add(c);
                case EXPIRED -> expired++;
                default -> {
                    // cancelado: no cuenta
                }
            }
        }
        List<ConceptTotal> byConcept = new ArrayList<>();
        totals.forEach((concept, t) -> byConcept.add(new ConceptTotal(concept, (int) t[0], t[1])));
        byConcept.sort(Comparator.comparingLong(ConceptTotal::centavos).reversed());
        pending.sort(Comparator.comparing(Charge::createdAt));
        return new DaySales(day, sales, total, List.copyOf(byConcept), List.copyOf(pending), expired);
    }

    private static String conceptKey(Charge c) {
        String concept = c.concept() == null ? "" : c.concept().strip().toLowerCase(Locale.ROOT);
        return concept.isEmpty() ? NO_CONCEPT : concept;
    }
}
