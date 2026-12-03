package mx.vozpagos.voice;

/** El usuario todavía no registra su voz. */
public class NotEnrolledException extends RuntimeException {

    public NotEnrolledException() {
        super("El usuario no tiene huella de voz registrada.");
    }
}
