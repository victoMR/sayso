package mx.vozpagos.voice;

/**
 * Banco de filtros mel logarítmico de 80 bandas, al estilo Kaldi (el que usa WeSpeaker):
 * ventana de 25 ms, paso de 10 ms, Hamming, pre-énfasis 0.97, sin dither, espectro de potencia,
 * FFT de 512, mel de 20 Hz a 8 kHz, sin bordes parciales (snip_edges).
 *
 * <p>Los valores deben coincidir con la extracción con la que se entrenó el modelo ONNX que se use.
 * Si el modelo fue entrenado con otra configuración, hay que ajustar estas constantes.
 */
public final class FbankExtractor {

    public static final int SAMPLE_RATE = 16_000;
    public static final int FRAME_LENGTH = 400;
    public static final int FRAME_SHIFT = 160;
    public static final int FFT_SIZE = 512;
    public static final int NUM_MEL_BINS = 80;

    private static final double PREEMPHASIS = 0.97;
    private static final double LOW_FREQ = 20.0;
    private static final double HIGH_FREQ = SAMPLE_RATE / 2.0;
    private static final double LOG_FLOOR = 1.1920928955078125e-7; // epsilon de float, como Kaldi

    private final double[] window = new double[FRAME_LENGTH];
    private final double[][] melWeights = new double[NUM_MEL_BINS][FFT_SIZE / 2];

    public FbankExtractor() {
        for (int i = 0; i < FRAME_LENGTH; i++) {
            window[i] = 0.54 - 0.46 * Math.cos(2.0 * Math.PI * i / (FRAME_LENGTH - 1));
        }
        double melLow = mel(LOW_FREQ);
        double melHigh = mel(HIGH_FREQ);
        double delta = (melHigh - melLow) / (NUM_MEL_BINS + 1);
        double binWidth = SAMPLE_RATE / (double) FFT_SIZE;
        for (int b = 0; b < NUM_MEL_BINS; b++) {
            double left = melLow + b * delta;
            double center = left + delta;
            double right = center + delta;
            for (int k = 0; k < FFT_SIZE / 2; k++) {
                double m = mel(binWidth * k);
                if (m > left && m < right) {
                    melWeights[b][k] = m <= center ? (m - left) / (center - left) : (right - m) / (right - center);
                }
            }
        }
    }

    static double mel(double hz) {
        return 1127.0 * Math.log(1.0 + hz / 700.0);
    }

    /** Frecuencia central (Hz) de la banda mel indicada. */
    public static double centerFrequency(int bin) {
        double melLow = mel(LOW_FREQ);
        double delta = (mel(HIGH_FREQ) - melLow) / (NUM_MEL_BINS + 1);
        double m = melLow + (bin + 1) * delta;
        return 700.0 * (Math.exp(m / 1127.0) - 1.0);
    }

    /**
     * @param samples audio mono a 16 kHz en el rango [-1, 1]
     * @return matriz [cuadros][80] de energías log-mel (sin normalizar)
     */
    public float[][] compute(float[] samples) {
        if (samples == null || samples.length < FRAME_LENGTH) {
            throw new InvalidAudioException("El audio es muy corto.");
        }
        int frames = 1 + (samples.length - FRAME_LENGTH) / FRAME_SHIFT;
        float[][] out = new float[frames][NUM_MEL_BINS];
        double[] re = new double[FFT_SIZE];
        double[] im = new double[FFT_SIZE];
        for (int f = 0; f < frames; f++) {
            int start = f * FRAME_SHIFT;
            double mean = 0;
            for (int i = 0; i < FRAME_LENGTH; i++) {
                // Kaldi trabaja con la escala de enteros de 16 bits.
                re[i] = samples[start + i] * 32768.0;
                mean += re[i];
            }
            mean /= FRAME_LENGTH;
            for (int i = 0; i < FRAME_LENGTH; i++) {
                re[i] -= mean;
            }
            for (int i = FRAME_LENGTH - 1; i > 0; i--) {
                re[i] -= PREEMPHASIS * re[i - 1];
            }
            re[0] -= PREEMPHASIS * re[0];
            for (int i = 0; i < FRAME_LENGTH; i++) {
                re[i] *= window[i];
            }
            for (int i = FRAME_LENGTH; i < FFT_SIZE; i++) {
                re[i] = 0;
            }
            java.util.Arrays.fill(im, 0);
            fft(re, im);
            for (int b = 0; b < NUM_MEL_BINS; b++) {
                double energy = 0;
                double[] w = melWeights[b];
                for (int k = 0; k < FFT_SIZE / 2; k++) {
                    if (w[k] != 0) {
                        energy += w[k] * (re[k] * re[k] + im[k] * im[k]);
                    }
                }
                out[f][b] = (float) Math.log(Math.max(energy, LOG_FLOOR));
            }
        }
        return out;
    }

    /** Normalización de media por banda a lo largo del tiempo (CMN), en el mismo arreglo. */
    public static void subtractMean(float[][] features) {
        if (features.length == 0) {
            return;
        }
        int dims = features[0].length;
        for (int d = 0; d < dims; d++) {
            double sum = 0;
            for (float[] frame : features) {
                sum += frame[d];
            }
            float mean = (float) (sum / features.length);
            for (float[] frame : features) {
                frame[d] -= mean;
            }
        }
    }

    /** FFT radix-2 iterativa en el lugar. La longitud debe ser potencia de dos. */
    static void fft(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) {
                j ^= bit;
            }
            j ^= bit;
            if (i < j) {
                double t = re[i];
                re[i] = re[j];
                re[j] = t;
                t = im[i];
                im[i] = im[j];
                im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double angle = -2.0 * Math.PI / len;
            double wRe = Math.cos(angle);
            double wIm = Math.sin(angle);
            for (int i = 0; i < n; i += len) {
                double curRe = 1.0;
                double curIm = 0.0;
                for (int k = 0; k < len / 2; k++) {
                    int a = i + k;
                    int b = i + k + len / 2;
                    double tRe = re[b] * curRe - im[b] * curIm;
                    double tIm = re[b] * curIm + im[b] * curRe;
                    re[b] = re[a] - tRe;
                    im[b] = im[a] - tIm;
                    re[a] += tRe;
                    im[a] += tIm;
                    double nextRe = curRe * wRe - curIm * wIm;
                    curIm = curRe * wIm + curIm * wRe;
                    curRe = nextRe;
                }
            }
        }
    }
}
