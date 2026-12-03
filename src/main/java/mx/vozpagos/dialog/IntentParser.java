package mx.vozpagos.dialog;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import mx.vozpagos.text.SpanishNumbers;
import mx.vozpagos.text.TextNormalizer;

/**
 * Detección de intención y extracción de datos por reglas, sobre texto normalizado
 * (minúsculas y sin acentos; ver {@link TextNormalizer}).
 */
public final class IntentParser {

    private static final Pattern CANCEL = Pattern.compile(
            "^no$|^no gracias\\b|\\bcancel\\w*|\\bolvidalo\\b|\\bmejor no\\b|\\bya no\\b|\\banula\\w*|\\bdetente\\b");
    // Cobros recurrentes. «Cancela el cobro semanal de clases» va antes de CANCEL: no cancela la operación en curso.
    private static final String RECURRING_WORD = "(recurrentes?|programad[oa]s?|automatic[oa]s?|semanal(es)?"
            + "|mensual(es)?|quincenal(es)?|diari[oa]s?)";
    private static final Pattern RECURRING_CANCEL = Pattern.compile(
            "^(?=.*\\b(cancel\\w*|quita\\w*|elimina\\w*|borra\\w*|suspende\\w*|ya no|deja de)\\b)"
                    + "(?=.*\\b(cobros?|pagos?) " + RECURRING_WORD + "\\b)|\\b(ya no cobres|deja de cobrar)\\b");
    private static final Pattern RECURRING_RUN = Pattern.compile(
            "\\b(genera|cobra|haz|saca)\\w* (ya )?(el|mi|ese) (cobro|pago) " + RECURRING_WORD + "\\b");
    private static final Pattern RECURRING_LIST = Pattern.compile(
            "\\b(cobros?|pagos?) " + RECURRING_WORD + "\\b|\\bque (cobros? )?tengo programad");
    // Si la frase trae monto o un verbo de alta («programa un cobro recurrente de 200…»), es un cobro nuevo.
    private static final Pattern RECURRING_NEW = Pattern.compile(
            "\\d|\\bpesos?\\b|\\b(programa(r|me)?|crea(r|me)?|agenda(r|me)?|cobra(r|le|me)?|haz(me)?|pon(me)?)\\b");
    // Caja que habla. Van antes de CHARGE porque «cobros pendientes» o «cuánto he cobrado» también dicen «cobr…».
    private static final Pattern CLOSE_DAY = Pattern.compile(
            "\\bcierr[ae]\\w* (el dia|la caja|caja|ya)\\b|\\bcorte\\b|\\bcierre (del dia|de caja)\\b");
    private static final Pattern PENDING_CHARGES = Pattern.compile(
            "\\bquien(es)? (no )?me (ha|han|debe|deben|falta|faltan)\\b|\\b(cobros?|pagos?) (pendientes?|sin pagar)\\b"
                    + "|\\bno me (ha|han) pagado\\b|\\bme deben\\b|\\bfalta\\w* (por|de) pagar\\b");
    private static final Pattern SALES = Pattern.compile(
            "\\bvendi\\b|\\bventas?\\b|\\bcuanto (llevo|he cobrado|cobre|gane|he ganado|he vendido|se vendio)\\b");
    private static final Pattern CHARGE = Pattern.compile(
            "\\bcobr\\w*|\\brecib\\w*|\\bgenera\\w* (un )?(cobro|codigo|qr)\\b");
    private static final Pattern TRANSFER_VERB = Pattern.compile(
            "transf\\w*|envi\\w*|mand[ae]\\w*|pag[ao]\\w*|deposit\\w*|pasale|pasa");
    private static final Pattern TRANSFER = Pattern.compile("\\b(" + TRANSFER_VERB.pattern() + ")\\b");
    private static final Pattern BALANCE = Pattern.compile(
            "\\bsaldo\\b|\\bcuanto (dinero )?tengo\\b|\\bcuanto dinero\\b|\\bdisponible\\b");
    private static final Pattern HELP = Pattern.compile(
            "\\bayud\\w*|\\bque puedes hacer\\b|\\bque sabes hacer\\b|\\bopciones\\b|\\bcomo funciona\\b");
    private static final Pattern CONFIRM = Pattern.compile(
            "\\b(si|confirmo|confirmar|confirma|correcto|adelante|de acuerdo|claro|ok|okay|sale|va|exacto|asi es)\\b");
    private static final Pattern CONCEPT = Pattern.compile("\\b(?:por concepto de|concepto de|concepto|por) (.+)$");

    private static final Set<String> PREPOSITIONS = Set.of("a", "para", "al");
    private static final Set<String> LEADING_FILLERS = Set.of("a", "para", "al", "mi", "mis", "la", "el",
            "cuenta", "de", "es", "se", "llama", "con");
    private static final Set<String> NAME_STOP = Set.of("de", "por", "pesos", "peso", "con", "y", "la", "el",
            "cantidad", "monto", "porfa", "favor", "ahora", "hoy", "gracias", "que", "son");
    private static final int MAX_NAME_WORDS = 3;
    private static final int MAX_CONCEPT_CHARS = 40;

    private IntentParser() {
    }

    /** @param normalized texto ya normalizado */
    public static Intent parse(String normalized) {
        if (normalized == null || normalized.isBlank()) {
            return Intent.UNKNOWN;
        }
        if (RECURRING_CANCEL.matcher(normalized).find()) {
            return Intent.RECURRING_CANCEL;
        }
        if (CANCEL.matcher(normalized).find()) {
            return Intent.CANCEL;
        }
        if (RECURRING_RUN.matcher(normalized).find()) {
            return Intent.RECURRING_RUN;
        }
        if (RECURRING_LIST.matcher(normalized).find() && !RECURRING_NEW.matcher(normalized).find()) {
            return Intent.RECURRING_LIST;
        }
        if (CLOSE_DAY.matcher(normalized).find()) {
            return Intent.CLOSE_DAY;
        }
        if (PENDING_CHARGES.matcher(normalized).find()) {
            return Intent.PENDING_CHARGES;
        }
        if (SALES.matcher(normalized).find()) {
            return Intent.SALES;
        }
        if (CHARGE.matcher(normalized).find()) {
            return Intent.CHARGE;
        }
        if (TRANSFER.matcher(normalized).find()) {
            return Intent.TRANSFER;
        }
        if (BALANCE.matcher(normalized).find()) {
            return Intent.BALANCE;
        }
        if (HELP.matcher(normalized).find()) {
            return Intent.HELP;
        }
        if (CONFIRM.matcher(normalized).find()) {
            return Intent.CONFIRM;
        }
        return Intent.UNKNOWN;
    }

    /** ¿La respuesta empieza con una negación? ("no", "no, está mal") */
    public static boolean isDenial(String normalized) {
        return normalized != null && (normalized.equals("no") || normalized.startsWith("no "));
    }

    /**
     * Nombre del destinatario dentro de una orden completa: lo que sigue a "a" o "para".
     * "haz una transferencia a juan perez de 200 pesos" -> "juan perez". Devuelve null si no hay.
     */
    public static String contactInCommand(String normalized) {
        List<String> t = TextNormalizer.tokens(normalized);
        for (int i = 0; i + 1 < t.size(); i++) {
            if (!PREPOSITIONS.contains(t.get(i))) {
                continue;
            }
            String name = collectName(t, i + 1);
            if (name != null) {
                return name;
            }
        }
        return null;
    }

    /** Nombre del destinatario cuando el bot acaba de preguntar "¿a quién?": toda la respuesta. */
    public static String contactInAnswer(String normalized) {
        return collectName(TextNormalizer.tokens(normalized), 0);
    }

    private static String collectName(List<String> t, int from) {
        int j = from;
        while (j < t.size() && LEADING_FILLERS.contains(t.get(j))) {
            j++;
        }
        List<String> name = new ArrayList<>();
        while (j < t.size() && name.size() < MAX_NAME_WORDS) {
            String w = t.get(j);
            if (NAME_STOP.contains(w) || SpanishNumbers.isNumberToken(w)
                    || TRANSFER_VERB.matcher(w).matches()) {
                break;
            }
            name.add(w);
            j++;
        }
        return name.isEmpty() ? null : String.join(" ", name);
    }

    /** Concepto opcional de un cobro: "cobra 150 pesos por tacos" -> "tacos". Devuelve null si no hay. */
    public static String conceptInCommand(String normalized) {
        Matcher m = CONCEPT.matcher(normalized == null ? "" : normalized);
        if (!m.find()) {
            return null;
        }
        String concept = m.group(1).replaceAll("\\b(por favor|porfa|gracias)\\b", " ").trim()
                .replaceAll("\\s+", " ");
        if (concept.isEmpty()) {
            return null;
        }
        String first = concept.split(" ")[0];
        if (SpanishNumbers.isNumberToken(first) || first.equals("favor") || first.equals("la")
                && concept.startsWith("la cantidad")) {
            return null;
        }
        return concept.length() > MAX_CONCEPT_CHARS ? concept.substring(0, MAX_CONCEPT_CHARS).trim() : concept;
    }
}
