package mx.vozpagos.text;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Normaliza texto en español: minúsculas, sin acentos, sin puntuación (conserva el punto decimal). */
public final class TextNormalizer {

    private static final Pattern THOUSANDS = Pattern.compile("(\\d),(?=\\d{3}(\\D|$))");
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern NOT_ALLOWED = Pattern.compile("[^a-z0-9.\\s]");
    private static final Pattern LOOSE_DOT = Pattern.compile("(?<!\\d)\\.|\\.(?!\\d)");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private TextNormalizer() {
    }

    public static String normalize(String input) {
        if (input == null) {
            return "";
        }
        String t = input.toLowerCase(Locale.ROOT);
        t = THOUSANDS.matcher(t).replaceAll("$1");
        t = MARKS.matcher(Normalizer.normalize(t, Normalizer.Form.NFD)).replaceAll("");
        t = NOT_ALLOWED.matcher(t).replaceAll(" ");
        t = LOOSE_DOT.matcher(t).replaceAll(" ");
        return SPACES.matcher(t.trim()).replaceAll(" ");
    }

    /** Divide un texto YA normalizado en palabras. */
    public static List<String> tokens(String normalized) {
        if (normalized == null || normalized.isBlank()) {
            return List.of();
        }
        return List.of(normalized.trim().split(" "));
    }
}
