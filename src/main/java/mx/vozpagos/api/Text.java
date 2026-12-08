package mx.vozpagos.api;

import java.text.Normalizer;
import java.util.List;

/**
 * Limpieza del texto libre que llega a la API (nombres, conceptos, notas, lo que se dice o se teclea).
 *
 * <p>SaySo no usa base de datos (no hay SQL que inyectar) y la interfaz pinta todo con {@code textContent}, así
 * que esto es defensa en profundidad: lo que se guarda en los archivos, en los recibos y en lo que se manda a
 * Pey ya no lleva etiquetas, caracteres de control ni marcas que cambian el sentido de lectura del texto.
 *
 * <p>Se usa en el constructor de cada solicitud: una solicitud con texto demasiado largo ni siquiera se
 * construye (la API responde 400) y el resto del código recibe el texto ya limpio.
 */
final class Text {

    /** Tope de un nombre, un título o un concepto. */
    static final int SHORT = 120;
    /** Tope de una nota, un comentario o una frase dicha. */
    static final int LONG = 400;

    private Text() {
    }

    /**
     * El texto sin etiquetas ({@code <} y {@code >}), sin caracteres de control ni de dirección de lectura,
     * con los espacios juntos, o {@code null} si venía {@code null}.
     *
     * @throws IllegalArgumentException si, ya limpio, pasa de {@code max} (la API lo responde como 400)
     */
    static String clean(String value, int max) {
        if (value == null) {
            return null;
        }
        // Un tope antes de normalizar: no se trabaja sobre un texto de megas.
        if (value.length() > max * 4) {
            throw new IllegalArgumentException("Texto demasiado largo.");
        }
        String normal = Normalizer.normalize(value, Normalizer.Form.NFC);
        StringBuilder out = new StringBuilder(normal.length());
        boolean space = false;
        for (int i = 0; i < normal.length(); ) {
            int cp = normal.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                space = out.length() > 0;
                continue;
            }
            if (cp == '<' || cp == '>' || dropped(cp)) {
                continue;
            }
            if (space) {
                out.append(' ');
                space = false;
            }
            out.appendCodePoint(cp);
        }
        if (out.codePointCount(0, out.length()) > max) {
            throw new IllegalArgumentException("Texto demasiado largo.");
        }
        return out.toString();
    }

    static String clean(String value) {
        return clean(value, SHORT);
    }

    /** Lo mismo para cada texto de una lista. */
    static List<String> clean(List<String> values, int max) {
        if (values == null) {
            return null;
        }
        if (values.size() > 100) {
            throw new IllegalArgumentException("Demasiados elementos.");
        }
        return values.stream().map(v -> clean(v, max)).toList();
    }

    /** Un valor que no es texto libre (contraseña, correo, código): solo se pone tope a su largo. */
    static String capped(String value, int max) {
        if (value != null && value.length() > max) {
            throw new IllegalArgumentException("Texto demasiado largo.");
        }
        return value;
    }

    /** Caracteres de control, de formato (dirección de lectura, ancho cero) y sustitutos sueltos. */
    private static boolean dropped(int cp) {
        int type = Character.getType(cp);
        return type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                || type == Character.UNASSIGNED || type == Character.PRIVATE_USE;
    }
}
