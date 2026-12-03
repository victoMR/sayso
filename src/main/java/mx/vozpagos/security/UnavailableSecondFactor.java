package mx.vozpagos.security;

/** Implementación por defecto: no hay segundo factor, así que nunca aprueba (falla en cerrado). */
public class UnavailableSecondFactor implements SecondFactor {

    @Override
    public boolean isAvailable() {
        return false;
    }

    @Override
    public boolean verify(String userId, String operationId, String proof) {
        return false;
    }
}
