package mx.vozpagos;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import mx.vozpagos.config.Settings;
import mx.vozpagos.dialog.DialogEngine;
import mx.vozpagos.payments.InMemoryPaymentGateway;
import mx.vozpagos.security.ConfirmationService;
import mx.vozpagos.security.InMemoryAuditLog;
import mx.vozpagos.security.PendingOperation;
import mx.vozpagos.security.SpeechTranscriber;
import mx.vozpagos.security.UnavailableSecondFactor;
import mx.vozpagos.voice.FakeSpeakerVerifier;
import mx.vozpagos.voice.WavAudio;

/** Utilidades compartidas por las pruebas. */
public final class TestSupport {

    public static final String USER = "demo";
    public static final long INITIAL_BALANCE = 1_250_000L;

    private TestSupport() {
    }

    /** Reloj que solo avanza cuando la prueba lo pide. */
    public static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-15T18:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }

        public void advance(Duration d) {
            now = now.plus(d);
        }
    }

    /** Tono puro como WAV de 16 kHz. Con el verificador falso, la frecuencia hace de "voz". */
    public static byte[] tone(double frequencyHz, double seconds) {
        int n = (int) Math.round(seconds * WavAudio.SAMPLE_RATE);
        float[] samples = new float[n];
        for (int i = 0; i < n; i++) {
            samples[i] = (float) (0.5 * Math.sin(2.0 * Math.PI * frequencyHz * i / WavAudio.SAMPLE_RATE));
        }
        return WavAudio.encode(samples);
    }

    public static byte[] ownerVoice() {
        return tone(200, 1.5);
    }

    public static byte[] impostorVoice() {
        return tone(3000, 1.5);
    }

    /** Lo que diría el titular para confirmar: "confirmo, código 4 7 1 9". */
    public static String spokenChallenge(PendingOperation op) {
        return op.challengePhrase();
    }

    /** Un código que seguro no es el de la operación. */
    public static String wrongChallenge(PendingOperation op) {
        String wrong = op.challenge().equals("1234") ? "4321" : "1234";
        return "confirmo, código " + String.join(" ", wrong.split(""));
    }

    /** Todas las piezas armadas con la pasarela de demostración y el verificador falso. */
    public static final class Fixture {
        public final MutableClock clock = new MutableClock();
        public final Settings settings = Settings.defaults();
        public final InMemoryPaymentGateway gateway = InMemoryPaymentGateway.withDemoData(clock, settings);
        public final FakeSpeakerVerifier verifier = new FakeSpeakerVerifier();
        public final InMemoryAuditLog audit = new InMemoryAuditLog();
        public final ConfirmationService confirmations = new ConfirmationService(gateway, verifier,
                new UnavailableSecondFactor(), SpeechTranscriber.NONE, audit, settings, clock);
        public final DialogEngine engine = new DialogEngine(gateway, confirmations, settings);

        public Fixture() {
            verifier.enroll(USER, List.of(ownerVoice(), ownerVoice(), ownerVoice()));
        }

        public long balance() {
            return gateway.balanceCentavos(USER);
        }
    }
}
