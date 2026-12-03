package mx.vozpagos.voice;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Prueba el verificador real con el modelo ONNX y audios de voces sintéticas distintas.
 * Se omite si falta el modelo (models/speaker.onnx) o los audios (scripts/make-test-voices.ps1).
 */
class OnnxSpeakerVerifierModelTest {

    private static final Path MODEL = Path.of("models", "speaker.onnx");
    private static final Path AUDIO = Path.of("data", "tts");

    @Test
    void distinguishesSpeakers() throws Exception {
        assumeTrue(Files.isRegularFile(MODEL), "falta models/speaker.onnx");
        assumeTrue(Files.isDirectory(AUDIO), "falta data/tts");
        List<String> voices;
        try (Stream<Path> files = Files.list(AUDIO)) {
            voices = files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith("-1.wav"))
                    .map(n -> n.substring(0, n.length() - "-1.wav".length())).sorted().toList();
        }
        assumeTrue(voices.size() >= 2, "se necesitan al menos dos voces");

        double worstGenuine = 1;
        double bestImpostor = -1;
        for (String owner : voices) {
            try (OnnxSpeakerVerifier verifier = new OnnxSpeakerVerifier(MODEL, 0.0, 3, new InMemoryVoiceprintStore())) {
                List<byte[]> enrollment = new ArrayList<>();
                for (int i = 1; i <= 3; i++) {
                    enrollment.add(read(owner, i));
                }
                verifier.enroll("u", enrollment);
                for (String speaker : voices) {
                    double score = verifier.verify("u", read(speaker, 4)).score();
                    System.out.printf("VOZ registro=%s prueba=%s puntaje=%.3f%n", owner, speaker, score);
                    if (speaker.equals(owner)) {
                        worstGenuine = Math.min(worstGenuine, score);
                    } else {
                        bestImpostor = Math.max(bestImpostor, score);
                    }
                }
            }
        }
        assertTrue(worstGenuine > bestImpostor + 0.15,
                "la misma voz debe puntuar claramente más alto que una voz distinta: " + worstGenuine + " vs " + bestImpostor);
    }

    private static byte[] read(String voice, int index) throws IOException {
        return Files.readAllBytes(AUDIO.resolve(voice + "-" + index + ".wav"));
    }
}
