package mx.vozpagos.security;

/**
 * Gancho para un segundo factor (token del banco, OTP, biometría del dispositivo, etc.) exigido
 * en montos mayores al umbral configurado. Esta versión solo trae {@link UnavailableSecondFactor}.
 */
public interface SecondFactor {

    /** ¿Hay un segundo factor real conectado? Si no, los montos altos se rechazan desde el diálogo. */
    boolean isAvailable();

    /** Valida la prueba presentada para esta operación concreta. */
    boolean verify(String userId, String operationId, String proof);
}
