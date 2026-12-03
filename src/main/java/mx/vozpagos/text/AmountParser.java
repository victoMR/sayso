package mx.vozpagos.text;

import java.util.List;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Extrae un monto en pesos de una frase y lo devuelve en CENTAVOS (entero).
 * Nunca usa punto flotante.
 */
public final class AmountParser {

    private static final Set<String> CURRENCY = Set.of("pesos", "peso", "varos", "varo", "mxn");
    private static final Set<String> CENTS = Set.of("centavos", "centavo");

    private AmountParser() {
    }

    /**
     * @param allowBareArticle si es true acepta "uno"/"un" solos como monto (útil cuando el bot
     *                         acaba de preguntar "¿cuánto?"); si es false los ignora porque casi
     *                         siempre son artículos ("haz UNA transferencia").
     */
    public static OptionalLong parseCentavos(String utterance, boolean allowBareArticle) {
        List<String> t = TextNormalizer.tokens(TextNormalizer.normalize(utterance));
        long best = -1;
        int bestRank = 0;
        int i = 0;
        while (i < t.size()) {
            if (!SpanishNumbers.isNumberToken(t.get(i))) {
                i++;
                continue;
            }
            int j = runEnd(t, i);
            List<String> run = t.subList(i, j);
            OptionalLong cents = runToCentavos(run);
            int next = j;
            boolean currency = false;
            if (next < t.size() && CURRENCY.contains(t.get(next))) {
                currency = true;
                next++;
            }
            // "... con cincuenta centavos"
            if (cents.isPresent() && cents.getAsLong() % 100 == 0
                    && next + 2 < t.size() && "con".equals(t.get(next))
                    && SpanishNumbers.isNumberToken(t.get(next + 1))) {
                int m = runEnd(t, next + 1);
                if (m < t.size() && CENTS.contains(t.get(m))) {
                    OptionalLong extra = SpanishNumbers.parse(t.subList(next + 1, m));
                    if (extra.isPresent() && extra.getAsLong() >= 0 && extra.getAsLong() <= 99) {
                        cents = OptionalLong.of(cents.getAsLong() + extra.getAsLong());
                        currency = true;
                        next = m + 1;
                    }
                }
            }
            if (cents.isPresent()) {
                boolean articleOnly = run.size() == 1 && SpanishNumbers.isArticle(run.get(0));
                int rank;
                if (currency) {
                    rank = 3;
                } else if (!articleOnly) {
                    rank = 2;
                } else {
                    rank = allowBareArticle ? 1 : 0;
                }
                if (rank > bestRank) {
                    bestRank = rank;
                    best = cents.getAsLong();
                }
            }
            i = Math.max(next, j);
        }
        return bestRank > 0 ? OptionalLong.of(best) : OptionalLong.empty();
    }

    private static int runEnd(List<String> t, int start) {
        int j = start + 1;
        while (j < t.size()) {
            String w = t.get(j);
            boolean number = SpanishNumbers.isNumberToken(w);
            boolean joiner = "y".equals(w) && j + 1 < t.size() && SpanishNumbers.isNumberToken(t.get(j + 1));
            if (!number && !joiner) {
                break;
            }
            j++;
        }
        return j;
    }

    private static OptionalLong runToCentavos(List<String> run) {
        try {
            if (run.size() == 1 && SpanishNumbers.isDecimal(run.get(0))) {
                String[] parts = run.get(0).split("\\.");
                long pesos = Long.parseLong(parts[0]);
                long cents = Long.parseLong(parts[1]);
                if (parts[1].length() == 1) {
                    cents *= 10;
                }
                return OptionalLong.of(Math.addExact(Math.multiplyExact(pesos, 100L), cents));
            }
            for (String token : run) {
                if (SpanishNumbers.isDecimal(token)) {
                    return OptionalLong.empty();
                }
            }
            OptionalLong pesos = SpanishNumbers.parse(run);
            if (pesos.isEmpty()) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(Math.multiplyExact(pesos.getAsLong(), 100L));
        } catch (ArithmeticException | NumberFormatException e) {
            return OptionalLong.empty();
        }
    }
}
