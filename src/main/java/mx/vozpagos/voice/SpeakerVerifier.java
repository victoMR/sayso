package mx.vozpagos.voice;

import java.util.List;

/**
 * Verificación de locutor: ¿este audio es de la persona registrada?
 * El audio siempre es WAV PCM de 16 bits, mono, 16 kHz.
 * Las implementaciones NO deben escribir audio ni huellas de voz en logs.
 */
public interface SpeakerVerifier {

    /**
     * Registra (o reemplaza) la huella de voz del usuario a partir de varias muestras.
     *
     * @throws InvalidAudioException si alguna muestra no es válida o son muy pocas
     */
    void enroll(String userId, List<byte[]> wavSamples);

    /**
     * Compara el audio contra la huella registrada.
     *
     * @throws NotEnrolledException  si el usuario no tiene huella de voz
     * @throws InvalidAudioException si el audio no es válido
     */
    VerificationResult verify(String userId, byte[] wavAudio);

    boolean isEnrolled(String userId);

    /** Borra la huella de voz (revocación del consentimiento). */
    void delete(String userId);

    /** Nombre corto del modo ("fake", "onnx") para mostrarlo en la interfaz y en auditoría. */
    String mode();
}
