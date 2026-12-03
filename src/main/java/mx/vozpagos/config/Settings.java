package mx.vozpagos.config;

import java.time.Duration;

/** Límites y parámetros de seguridad. Todos los montos van en centavos (enteros). */
public record Settings(
        String demoAccountId,
        long maxTransferCentavos,
        long dailyLimitCentavos,
        long secondFactorThresholdCentavos,
        Duration confirmationTtl,
        int maxAttempts,
        int lockoutAfterFailures,
        Duration lockoutDuration) {

    public Settings {
        if (maxTransferCentavos <= 0 || dailyLimitCentavos <= 0 || secondFactorThresholdCentavos <= 0) {
            throw new IllegalArgumentException("Los límites deben ser positivos");
        }
        if (maxAttempts <= 0 || lockoutAfterFailures <= 0) {
            throw new IllegalArgumentException("Los intentos deben ser positivos");
        }
        if (confirmationTtl == null || confirmationTtl.isZero() || confirmationTtl.isNegative()) {
            throw new IllegalArgumentException("La vigencia de la confirmación debe ser positiva");
        }
        if (lockoutDuration == null || lockoutDuration.isNegative()) {
            throw new IllegalArgumentException("La duración del bloqueo no puede ser negativa");
        }
    }

    public static Settings defaults() {
        return new Settings("demo", 1_000_000L, 1_500_000L, 300_000L,
                Duration.ofSeconds(90), 3, 5, Duration.ofMinutes(15));
    }
}
