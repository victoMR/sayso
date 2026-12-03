package mx.vozpagos.dialog;

import mx.vozpagos.security.FraudShield;

/**
 * Lo que la persona quiso decir, ya estructurado. Es solo una propuesta: {@link DialogEngine} la valida
 * contra contactos, saldo y límites, y ningún envío se ejecuta sin la confirmación por voz.
 *
 * @param intent            qué quiere hacer
 * @param contact           a quién se refiere (nombre o alias tal como lo dijo o como aparece en contactos), o null
 * @param amountCentavos    monto que dijo explícitamente, en centavos, o null
 * @param repeatLastAmount  pidió «lo mismo que la otra vez»: el monto lo busca el sistema en el historial
 * @param concept           concepto de un cobro, o null
 * @param pressure          presión que se nota en la frase; es una señal más para el escudo anti-fraude
 */
public record Interpretation(Intent intent, String contact, Long amountCentavos, boolean repeatLastAmount,
                             String concept, FraudShield.Pressure pressure) {

    public Interpretation(Intent intent, String contact, Long amountCentavos, boolean repeatLastAmount,
                          String concept) {
        this(intent, contact, amountCentavos, repeatLastAmount, concept, FraudShield.Pressure.NONE);
    }

    public Interpretation {
        pressure = pressure == null ? FraudShield.Pressure.NONE : pressure;
        intent = intent == null ? Intent.UNKNOWN : intent;
        contact = blankToNull(contact);
        concept = blankToNull(concept);
        if (amountCentavos != null && amountCentavos <= 0) {
            amountCentavos = null;
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
