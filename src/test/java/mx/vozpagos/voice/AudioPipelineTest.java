package mx.vozpagos.voice;

import static mx.vozpagos.TestSupport.impostorVoice;
import static mx.vozpagos.TestSupport.ownerVoice;
import static mx.vozpagos.TestSupport.tone;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;

class AudioPipelineTest {

    // ------------------------------------------------------------------ WAV

    @Test
    void wavRoundTrip() {
        float[] original = new float[WavAudio.SAMPLE_RATE * 2];
        for (int i = 0; i < original.length; i++) {
            original[i] = (float) (0.4 * Math.sin(2.0 * Math.PI * 440 * i / WavAudio.SAMPLE_RATE));
        }
        float[] decoded = WavAudio.decode(WavAudio.encode(original));
        assertEquals(original.length, decoded.length);
        for (int i = 0; i < original.length; i += 97) {
            assertEquals(original[i], decoded[i], 1e-3);
        }
    }

    @Test
    void wavRejectsBadInput() {
        assertThrows(InvalidAudioException.class, () -> WavAudio.decode(null));
        assertThrows(InvalidAudioException.class, () -> WavAudio.decode(new byte[100]));
        // Muy corto.
        assertThrows(InvalidAudioException.class, () -> WavAudio.decode(tone(200, 0.3)));
        // Muy largo.
        assertThrows(InvalidAudioException.class, () -> WavAudio.decode(tone(200, 16)));
        // Silencio.
        assertThrows(InvalidAudioException.class,
                () -> WavAudio.decode(WavAudio.encode(new float[WavAudio.SAMPLE_RATE * 2])));
        // Frecuencia de muestreo distinta de 16 kHz.
        byte[] wrongRate = tone(200, 2);
        ByteBuffer.wrap(wrongRate).order(ByteOrder.LITTLE_ENDIAN).putInt(24, 8_000);
        assertThrows(InvalidAudioException.class, () -> WavAudio.decode(wrongRate));
    }

    // ------------------------------------------------------------------ FFT y fbank

    @Test
    void fftOfImpulseIsFlat() {
        double[] re = new double[16];
        double[] im = new double[16];
        re[0] = 1.0;
        FbankExtractor.fft(re, im);
        for (int k = 0; k < 16; k++) {
            assertEquals(1.0, re[k], 1e-9);
            assertEquals(0.0, im[k], 1e-9);
        }
    }

    @Test
    void fftOfCosineHasEnergyInItsBin() {
        int n = 16;
        double[] re = new double[n];
        double[] im = new double[n];
        for (int i = 0; i < n; i++) {
            re[i] = Math.cos(2.0 * Math.PI * 3 * i / n);
        }
        FbankExtractor.fft(re, im);
        for (int k = 0; k < n; k++) {
            double expected = (k == 3 || k == n - 3) ? n / 2.0 : 0.0;
            assertEquals(expected, re[k], 1e-9, "bin " + k);
            assertEquals(0.0, im[k], 1e-9, "bin " + k);
        }
    }

    @Test
    void fbankHasExpectedShapeAndPeaksAtTheToneFrequency() {
        float[] samples = WavAudio.decode(tone(1000, 1.0));
        float[][] features = new FbankExtractor().compute(samples);
        assertEquals(98, features.length); // 1 + (16000 - 400) / 160
        assertEquals(FbankExtractor.NUM_MEL_BINS, features[0].length);

        float[] middle = features[features.length / 2];
        int argmax = 0;
        for (int b = 1; b < middle.length; b++) {
            if (middle[b] > middle[argmax]) {
                argmax = b;
            }
        }
        assertEquals(1000.0, FbankExtractor.centerFrequency(argmax), 120.0);
    }

    @Test
    void meanNormalisationCentersEveryBand() {
        float[][] features = new FbankExtractor().compute(WavAudio.decode(tone(700, 1.0)));
        FbankExtractor.subtractMean(features);
        for (int b = 0; b < FbankExtractor.NUM_MEL_BINS; b++) {
            double sum = 0;
            for (float[] frame : features) {
                sum += frame[b];
            }
            assertEquals(0.0, sum / features.length, 1e-3);
        }
    }

    // ------------------------------------------------------------------ verificador falso

    @Test
    void fakeVerifierIsDeterministic() {
        FakeSpeakerVerifier verifier = new FakeSpeakerVerifier();
        assertFalse(verifier.isEnrolled("ana"));
        assertThrows(NotEnrolledException.class, () -> verifier.verify("ana", ownerVoice()));

        verifier.enroll("ana", List.of(ownerVoice(), ownerVoice()));
        assertTrue(verifier.isEnrolled("ana"));

        VerificationResult same = verifier.verify("ana", ownerVoice());
        assertTrue(same.accepted());
        assertEquals(1.0, same.score(), 1e-6);

        VerificationResult other = verifier.verify("ana", impostorVoice());
        assertFalse(other.accepted());
        assertTrue(other.score() < 0.2, "puntaje: " + other.score());

        assertThrows(InvalidAudioException.class, () -> verifier.verify("ana", new byte[10]));

        verifier.delete("ana");
        assertFalse(verifier.isEnrolled("ana"));
    }
}
