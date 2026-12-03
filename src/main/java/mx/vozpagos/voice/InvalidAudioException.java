package mx.vozpagos.voice;

/** El audio recibido no se puede usar (formato, duración o volumen). Mensaje apto para el usuario. */
public class InvalidAudioException extends RuntimeException {

    public InvalidAudioException(String message) {
        super(message);
    }
}
