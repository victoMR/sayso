package mx.vozpagos.dialog;

import java.util.List;
import java.util.Optional;
import mx.vozpagos.payments.Contact;

/**
 * Traduce una frase a una {@link Interpretation}. Puede ser un modelo de lenguaje; por eso nunca recibe
 * saldos ni datos de seguridad (códigos, huellas) y nunca ejecuta nada.
 *
 * <p>Si no responde a tiempo o no está seguro, devuelve vacío y el motor usa sus reglas.
 */
public interface IntentInterpreter {

    /** Sin intérprete: el motor solo usa sus reglas. */
    IntentInterpreter NONE = new IntentInterpreter() {
        @Override
        public Optional<Interpretation> interpret(Context context) {
            return Optional.empty();
        }

        @Override
        public String name() {
            return "reglas";
        }
    };

    Optional<Interpretation> interpret(Context context);

    /** Nombre corto para la interfaz y la bitácora («claude», «reglas»). */
    String name();

    /**
     * Lo que el intérprete puede saber del turno.
     *
     * @param utterance       la frase tal como se dijo
     * @param state           en qué paso va la conversación
     * @param inProgress      resumen de la operación en curso («envío a María Hernández por 300 pesos»), o null
     * @param contacts        contactos de la persona (nombres y alias, sin cuentas)
     * @param recentRecipients a quién le ha enviado últimamente (solo nombres)
     * @param conversation    últimos turnos, alternando «Persona:» y «Asistente:»
     */
    record Context(String utterance, DialogState state, String inProgress, List<Contact> contacts,
                   List<String> recentRecipients, List<String> conversation) {
    }
}
