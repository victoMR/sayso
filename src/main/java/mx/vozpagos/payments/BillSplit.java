package mx.vozpagos.payments;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import mx.vozpagos.payments.PaymentException.Code;

/**
 * Las cuentas de una cuenta dividida: propina, quién cobra a quién y cuánto le toca a cada persona.
 *
 * <p>Caso típico: alguien pagó los 400 del restaurante y ahora les cobra su parte a los demás. Las partes
 * pueden ser distintas («Ana solo tomó un café»). Cada monto distinto sale con su propio código CoDi, que
 * pagan todas las personas a las que les toca ese monto.
 */
public final class BillSplit {

    public static final int MAX_PEOPLE = InMemoryPaymentGateway.MAX_SPLIT;
    public static final int MAX_TIP_PERCENT = 30;

    /** @param people cuántas personas pagan ese monto */
    public record Group(long amountCentavos, int people) {
    }

    /**
     * @param totalCentavos       la cuenta ya con propina
     * @param tipCentavos         cuánto de eso es propina
     * @param mineCentavos        lo que absorbe quien cobra (su parte), cero si no es parte de la cuenta
     * @param groups              un grupo por monto distinto, del mayor al menor
     */
    public record Plan(long totalCentavos, long tipCentavos, long mineCentavos, List<Group> groups) {
        public int payers() {
            return groups.stream().mapToInt(Group::people).sum();
        }
    }

    private BillSplit() {
    }

    public static long withTip(long billCentavos, int tipPercent) {
        return billCentavos + Math.round(billCentavos * tipPercent / 100.0);
    }

    /** Partes iguales, redondeadas hacia arriba al centavo, para quienes le pagan a quien cobra. */
    public static List<Long> equalShares(long billCentavos, int tipPercent, int people, boolean includesMe) {
        check(billCentavos, tipPercent, people, includesMe);
        long share = (withTip(billCentavos, tipPercent) + people - 1) / people;
        List<Long> shares = new ArrayList<>();
        for (int i = 0; i < people - (includesMe ? 1 : 0); i++) {
            shares.add(share);
        }
        return shares;
    }

    /**
     * @param people     cuántos fueron, contando a quien cobra si {@code includesMe}
     * @param includesMe quien cobra es parte de la cuenta y ya pagó: su parte no se cobra
     * @param shares     lo que paga cada una de las demás personas, o null para partes iguales
     */
    public static Plan plan(long billCentavos, int tipPercent, int people, boolean includesMe, List<Long> shares) {
        check(billCentavos, tipPercent, people, includesMe);
        long total = withTip(billCentavos, tipPercent);
        List<Long> parts = shares == null || shares.isEmpty()
                ? equalShares(billCentavos, tipPercent, people, includesMe) : shares;
        int payers = people - (includesMe ? 1 : 0);
        if (parts.size() != payers) {
            throw new PaymentException(Code.INVALID_REQUEST, "Hace falta una parte por cada persona que paga.");
        }
        long sum = 0;
        for (Long part : parts) {
            if (part == null || part <= 0) {
                throw new PaymentException(Code.INVALID_REQUEST, "Cada parte debe ser mayor a cero. Si alguien "
                        + "no paga, quítalo de la cuenta.");
            }
            sum += part;
        }
        // Se tolera un centavo por persona: es lo que puede sobrar al redondear partes iguales hacia arriba.
        if (sum > total + people) {
            throw new PaymentException(Code.INVALID_REQUEST, "Las partes suman más que la cuenta.");
        }
        if (!includesMe && sum < total) {
            throw new PaymentException(Code.INVALID_REQUEST, "Las partes no alcanzan a cubrir la cuenta.");
        }
        Map<Long, Integer> byAmount = new TreeMap<>(Comparator.reverseOrder());
        parts.forEach(p -> byAmount.merge(p, 1, Integer::sum));
        List<Group> groups = new ArrayList<>();
        new LinkedHashMap<>(byAmount).forEach((amount, n) -> groups.add(new Group(amount, n)));
        return new Plan(total, total - billCentavos, Math.max(0, total - sum), List.copyOf(groups));
    }

    private static void check(long billCentavos, int tipPercent, int people, boolean includesMe) {
        if (billCentavos <= 0) {
            throw new PaymentException(Code.INVALID_REQUEST, "Dime de cuánto es la cuenta.");
        }
        if (tipPercent < 0 || tipPercent > MAX_TIP_PERCENT) {
            throw new PaymentException(Code.INVALID_REQUEST,
                    "La propina va de 0 a " + MAX_TIP_PERCENT + " por ciento.");
        }
        if (people < 2 || people > MAX_PEOPLE) {
            throw new PaymentException(Code.INVALID_REQUEST,
                    "Puedo dividir la cuenta entre 2 y hasta " + MAX_PEOPLE + " personas.");
        }
    }
}
