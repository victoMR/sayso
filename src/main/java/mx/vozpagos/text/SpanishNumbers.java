package mx.vozpagos.text;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.regex.Pattern;

/** Convierte números escritos con palabras en español ("doscientos cincuenta") a enteros. */
public final class SpanishNumbers {

    private static final Pattern INTEGER = Pattern.compile("\\d{1,12}");
    private static final Pattern DECIMAL = Pattern.compile("\\d{1,12}\\.\\d{1,2}");
    private static final Map<String, Long> WORDS = new HashMap<>();
    private static final Map<String, Integer> DIGIT_WORDS = new HashMap<>();
    private static final Set<String> ARTICLES = Set.of("un", "una", "uno");

    static {
        String[] units = {"cero", "uno", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve",
                "diez", "once", "doce", "trece", "catorce", "quince", "dieciseis", "diecisiete", "dieciocho",
                "diecinueve", "veinte", "veintiuno", "veintidos", "veintitres", "veinticuatro", "veinticinco",
                "veintiseis", "veintisiete", "veintiocho", "veintinueve"};
        for (int i = 0; i < units.length; i++) {
            WORDS.put(units[i], (long) i);
        }
        WORDS.put("un", 1L);
        WORDS.put("una", 1L);
        WORDS.put("veintiun", 21L);
        WORDS.put("veintiuna", 21L);
        String[] tens = {"treinta", "cuarenta", "cincuenta", "sesenta", "setenta", "ochenta", "noventa"};
        for (int i = 0; i < tens.length; i++) {
            WORDS.put(tens[i], (i + 3) * 10L);
        }
        WORDS.put("cien", 100L);
        WORDS.put("ciento", 100L);
        String[] hundreds = {"doscient", "trescient", "cuatrocient", "quinient", "seiscient", "setecient",
                "ochocient", "novecient"};
        for (int i = 0; i < hundreds.length; i++) {
            WORDS.put(hundreds[i] + "os", (i + 2) * 100L);
            WORDS.put(hundreds[i] + "as", (i + 2) * 100L);
        }
        String[] digits = {"cero", "uno", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve"};
        for (int i = 0; i < digits.length; i++) {
            DIGIT_WORDS.put(digits[i], i);
        }
        DIGIT_WORDS.put("un", 1);
        DIGIT_WORDS.put("una", 1);
    }

    private SpanishNumbers() {
    }

    public static boolean isInteger(String token) {
        return INTEGER.matcher(token).matches();
    }

    public static boolean isDecimal(String token) {
        return DECIMAL.matcher(token).matches();
    }

    public static boolean isMultiplier(String token) {
        return "mil".equals(token) || "millon".equals(token) || "millones".equals(token);
    }

    /** ¿La palabra (normalizada) forma parte de una cantidad? */
    public static boolean isNumberToken(String token) {
        return isInteger(token) || isDecimal(token) || WORDS.containsKey(token) || isMultiplier(token);
    }

    /** "un", "una" y "uno" también son artículos; solos no deben tomarse como monto. */
    public static boolean isArticle(String token) {
        return ARTICLES.contains(token);
    }

    /** Dígito 0-9 dicho con palabra ("siete" -> 7), o -1 si no lo es. */
    public static int digitWord(String token) {
        Integer d = DIGIT_WORDS.get(token);
        return d == null ? -1 : d;
    }

    /**
     * Convierte una secuencia de palabras/dígitos normalizados a un entero no negativo.
     * Acepta mezclas habituales del reconocimiento de voz como "2 mil 500".
     */
    public static OptionalLong parse(List<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return OptionalLong.empty();
        }
        long total = 0;
        long current = 0;
        boolean any = false;
        try {
            for (String token : tokens) {
                if ("y".equals(token)) {
                    continue;
                }
                if (isInteger(token)) {
                    current = Math.addExact(current, Long.parseLong(token));
                } else if (WORDS.containsKey(token)) {
                    current = Math.addExact(current, WORDS.get(token));
                } else if ("mil".equals(token)) {
                    long group = Math.multiplyExact(current == 0 ? 1 : current, 1_000L);
                    total = Math.addExact(total, group);
                    current = 0;
                } else if ("millon".equals(token) || "millones".equals(token)) {
                    long group = Math.multiplyExact(current == 0 ? 1 : current, 1_000_000L);
                    total = Math.addExact(total, group);
                    current = 0;
                } else {
                    return OptionalLong.empty();
                }
                any = true;
            }
            return any ? OptionalLong.of(Math.addExact(total, current)) : OptionalLong.empty();
        } catch (ArithmeticException | NumberFormatException e) {
            return OptionalLong.empty();
        }
    }
}
