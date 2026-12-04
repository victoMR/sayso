package mx.vozpagos.payments;

import java.util.Map;

/**
 * La CLABE: los 18 dígitos de una cuenta bancaria mexicana. Los tres primeros dicen el banco y el último
 * es un dígito verificador, así que un número mal copiado se detecta antes de mandarlo a ningún lado.
 *
 * <p>Es un dato sensible. Esta clase solo lo revisa y lo resume ({@link #ending}); nadie debe escribirlo
 * completo en un log, en la bitácora ni en un archivo de la app.
 */
public final class Clabe {

    private static final int[] WEIGHTS = {3, 7, 1};

    /** Bancos más comunes, por los tres primeros dígitos. Si no está, se muestra solo la terminación. */
    private static final Map<String, String> BANKS = Map.ofEntries(
            Map.entry("002", "Banamex"), Map.entry("012", "BBVA"), Map.entry("014", "Santander"),
            Map.entry("021", "HSBC"), Map.entry("030", "BanBajío"), Map.entry("036", "Inbursa"),
            Map.entry("044", "Scotiabank"), Map.entry("058", "Banregio"), Map.entry("072", "Banorte"),
            Map.entry("127", "Banco Azteca"), Map.entry("137", "BanCoppel"), Map.entry("638", "Nu"),
            Map.entry("646", "STP"), Map.entry("722", "Mercado Pago"));

    private Clabe() {
    }

    /** Solo los dígitos: quita espacios y guiones que la gente pone al copiarla. */
    public static String digits(String raw) {
        return raw == null ? "" : raw.replaceAll("[\\s-]", "");
    }

    /** Verdadero si son 18 dígitos y el último es el verificador que corresponde. */
    public static boolean valid(String clabe) {
        return clabe != null && clabe.matches("[0-9]{18}")
                && clabe.charAt(17) - '0' == checkDigit(clabe.substring(0, 17));
    }

    /** Dígito verificador de los primeros 17 dígitos. */
    static int checkDigit(String first17) {
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            sum += ((first17.charAt(i) - '0') * WEIGHTS[i % 3]) % 10;
        }
        return (10 - sum % 10) % 10;
    }

    /** Nombre del banco, o cadena vacía si no es de los conocidos. */
    public static String bank(String clabe) {
        return clabe == null || clabe.length() < 3 ? "" : BANKS.getOrDefault(clabe.substring(0, 3), "");
    }

    /** Los últimos cuatro dígitos: lo único de la CLABE que la app guarda y enseña. */
    public static String ending(String clabe) {
        return clabe == null || clabe.length() < 4 ? "" : clabe.substring(clabe.length() - 4);
    }
}
