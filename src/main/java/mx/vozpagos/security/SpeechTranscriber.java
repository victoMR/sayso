package mx.vozpagos.security;

import java.util.Optional;

/**
 * Gancho para transcribir en el SERVIDOR el audio de confirmación.
 *
 * <p>Hoy la transcripción la manda el navegador (Web Speech API), así que el servidor no puede
 * comprobar que el audio recibido realmente contiene el código de reto: un atacante que controle
 * el cliente puede mandar una grabación vieja junto con el texto correcto. Para que el reto
 * anti-repetición sea real hay que conectar aquí un reconocedor de voz del lado del servidor;
 * cuando devuelve un texto, se usa ese y se ignora el del cliente.
 */
public interface SpeechTranscriber {

    Optional<String> transcribe(byte[] wavAudio);

    /** Sin reconocedor en el servidor: se confía en la transcripción del cliente. */
    SpeechTranscriber NONE = wavAudio -> Optional.empty();
}
