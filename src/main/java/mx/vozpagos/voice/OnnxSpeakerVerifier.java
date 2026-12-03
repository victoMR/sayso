package mx.vozpagos.voice;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Verificador real: modelo ONNX de embeddings de locutor (por ejemplo un ResNet/ECAPA exportado
 * por WeSpeaker). Entrada esperada: tensor float [1, cuadros, 80] de fbank con media normalizada.
 * Salida esperada: [1, D]. El embedding se normaliza (L2) y se compara por similitud coseno
 * contra el centroide de las muestras de registro.
 *
 * <p>El archivo del modelo NO está en el repositorio; su ruta es configuración.
 * Nunca se registran en logs ni el audio ni los embeddings.
 */
public class OnnxSpeakerVerifier implements SpeakerVerifier, AutoCloseable {

    private final OrtEnvironment environment;
    private final OrtSession session;
    private final String inputName;
    private final double threshold;
    private final int minEnrollSamples;
    private final VoiceprintStore store;
    private final FbankExtractor fbank = new FbankExtractor();

    public OnnxSpeakerVerifier(Path modelPath, double threshold, int minEnrollSamples, VoiceprintStore store) {
        if (modelPath == null || !Files.isRegularFile(modelPath)) {
            throw new IllegalStateException("No se encontró el modelo ONNX de voz en: " + modelPath
                    + ". Configura vozpagos.voice.model-path o usa vozpagos.voice.mode=fake.");
        }
        if (threshold <= -1.0 || threshold >= 1.0) {
            throw new IllegalArgumentException("El umbral debe estar entre -1 y 1");
        }
        this.threshold = threshold;
        this.minEnrollSamples = Math.max(1, minEnrollSamples);
        this.store = store;
        try {
            this.environment = OrtEnvironment.getEnvironment();
            this.session = environment.createSession(modelPath.toAbsolutePath().toString(),
                    new OrtSession.SessionOptions());
            this.inputName = session.getInputNames().iterator().next();
        } catch (OrtException e) {
            throw new IllegalStateException("No se pudo cargar el modelo ONNX de voz: " + e.getMessage(), e);
        }
    }

    @Override
    public void enroll(String userId, List<byte[]> wavSamples) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("Usuario inválido");
        }
        if (wavSamples == null || wavSamples.size() < minEnrollSamples) {
            throw new InvalidAudioException("Se necesitan al menos " + minEnrollSamples + " muestras de voz.");
        }
        List<float[]> embeddings = new ArrayList<>();
        for (byte[] wav : wavSamples) {
            embeddings.add(embed(wav));
        }
        float[] centroid = new float[embeddings.get(0).length];
        for (float[] e : embeddings) {
            if (e.length != centroid.length) {
                throw new IllegalStateException("El modelo devolvió embeddings de tamaños distintos");
            }
            for (int i = 0; i < centroid.length; i++) {
                centroid[i] += e[i];
            }
        }
        l2Normalize(centroid);
        store.save(userId, centroid);
    }

    @Override
    public VerificationResult verify(String userId, byte[] wavAudio) {
        float[] enrolled = store.find(userId).orElseThrow(NotEnrolledException::new);
        float[] probe = embed(wavAudio);
        if (probe.length != enrolled.length) {
            throw new IllegalStateException("El embedding no coincide con la huella registrada");
        }
        double score = 0;
        for (int i = 0; i < probe.length; i++) {
            score += (double) probe[i] * enrolled[i];
        }
        return new VerificationResult(score >= threshold, score, threshold);
    }

    @Override
    public boolean isEnrolled(String userId) {
        return store.find(userId).isPresent();
    }

    @Override
    public void delete(String userId) {
        store.delete(userId);
    }

    @Override
    public String mode() {
        return "onnx";
    }

    private float[] embed(byte[] wav) {
        float[] samples = WavAudio.decode(wav);
        float[][] features = fbank.compute(samples);
        FbankExtractor.subtractMean(features);
        float[][][] batch = new float[][][] {features};
        try (OnnxTensor input = OnnxTensor.createTensor(environment, batch);
             OrtSession.Result result = session.run(Map.of(inputName, input))) {
            Object value = result.get(0).getValue();
            float[] embedding;
            if (value instanceof float[][] matrix && matrix.length > 0) {
                embedding = matrix[0].clone();
            } else if (value instanceof float[] vector) {
                embedding = vector.clone();
            } else {
                throw new IllegalStateException("Salida inesperada del modelo ONNX de voz");
            }
            l2Normalize(embedding);
            return embedding;
        } catch (OrtException e) {
            // No incluir datos de audio en el mensaje.
            throw new IllegalStateException("Falló la inferencia del modelo de voz: " + e.getMessage(), e);
        }
    }

    private static void l2Normalize(float[] v) {
        double norm = 0;
        for (float x : v) {
            norm += (double) x * x;
        }
        norm = Math.sqrt(norm);
        if (norm < 1e-12) {
            throw new InvalidAudioException("No se pudo calcular la huella de voz de este audio.");
        }
        for (int i = 0; i < v.length; i++) {
            v[i] = (float) (v[i] / norm);
        }
    }

    @Override
    public void close() throws OrtException {
        session.close();
    }
}
