package mx.vozpagos.text;

import java.util.Locale;

/** Formato de montos a partir de centavos enteros. */
public final class Money {

    private Money() {
    }

    /** Para leer en voz alta: "1,250 pesos con 50 centavos". */
    public static String spoken(long centavos) {
        long pesos = centavos / 100;
        long cents = Math.abs(centavos % 100);
        StringBuilder sb = new StringBuilder(String.format(Locale.US, "%,d", pesos));
        sb.append(pesos == 1 ? " peso" : " pesos");
        if (cents > 0) {
            sb.append(" con ").append(cents).append(cents == 1 ? " centavo" : " centavos");
        }
        return sb.toString();
    }

    /** Para mostrar en pantalla: "$1,250.50". */
    public static String display(long centavos) {
        return String.format(Locale.US, "$%,d.%02d", centavos / 100, Math.abs(centavos % 100));
    }
}
