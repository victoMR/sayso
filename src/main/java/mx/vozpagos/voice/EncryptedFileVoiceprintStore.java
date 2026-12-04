package mx.vozpagos.voice;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import mx.vozpagos.storage.DurableFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Huellas de voz en disco, cifradas con AES-256-GCM, para que sobrevivan a un reinicio.
 *
 * <p>Qué se guarda: solo la huella (el vector que sale del modelo), nunca el audio. Un archivo por
 * persona, con nombre derivado del identificador (un hash), de modo que la carpeta no dice de quién es
 * cada huella. El identificador va atado al cifrado: una huella copiada al archivo de otra persona no abre.
 *
 * <p>La llave vive aparte de las huellas (otra carpeta, o una variable de entorno). Esto protege una
 * copia suelta de la carpeta de huellas o un respaldo; NO protege contra quien controla el servidor,
 * que tiene las dos cosas. En producción la llave va en un HSM o servicio de llaves.
 */
public class EncryptedFileVoiceprintStore implements VoiceprintStore {

    private static final Logger log = LoggerFactory.getLogger(EncryptedFileVoiceprintStore.class);
    private static final byte VERSION = 1;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_BYTES = 32;
    private static final int MAX_FILE_BYTES = 1 << 20;

    private final Path dir;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    /** @param key llave AES de 32 bytes */
    public EncryptedFileVoiceprintStore(Path dir, byte[] key) {
        if (key == null || key.length != KEY_BYTES) {
            throw new IllegalArgumentException("La llave de las huellas de voz debe medir 32 bytes");
        }
        this.dir = dir;
        this.key = new SecretKeySpec(key.clone(), "AES");
    }

    /**
     * Lee la llave (32 bytes en base64) de {@code keyFile}; si el archivo no existe, genera una llave
     * nueva y la guarda ahí. Si la llave se pierde, las huellas guardadas ya no abren y hay que volver
     * a registrar la voz.
     */
    public static byte[] loadOrCreateKey(Path keyFile) {
        try {
            if (Files.exists(keyFile)) {
                return decodeKey(Files.readString(keyFile));
            }
            byte[] fresh = new byte[KEY_BYTES];
            new SecureRandom().nextBytes(fresh);
            Path parent = keyFile.toAbsolutePath().getParent();
            Files.createDirectories(parent);
            Path tmp = Files.createTempFile(parent, "llave", ".tmp");
            Files.writeString(tmp, Base64.getEncoder().encodeToString(fresh));
            Files.move(tmp, keyFile, StandardCopyOption.ATOMIC_MOVE);
            try {
                Files.setPosixFilePermissions(keyFile, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException e) {
                // Windows: los permisos se heredan de la carpeta
            }
            return fresh;
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo leer ni crear la llave de las huellas de voz en " + keyFile, e);
        }
    }

    /** @param base64 llave de 32 bytes en base64 */
    public static byte[] decodeKey(String base64) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(base64.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("La llave de las huellas de voz no es base64 válido");
        }
        if (key.length != KEY_BYTES) {
            throw new IllegalStateException("La llave de las huellas de voz debe medir 32 bytes");
        }
        return key;
    }

    @Override
    public synchronized void save(String userId, float[] voiceprint) {
        if (userId == null || userId.isBlank() || voiceprint == null || voiceprint.length == 0) {
            throw new IllegalArgumentException("Huella de voz inválida");
        }
        ByteBuffer plain = ByteBuffer.allocate(voiceprint.length * Float.BYTES);
        for (float f : voiceprint) {
            plain.putFloat(f);
        }
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        try {
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, iv, userId).doFinal(plain.array());
            ByteBuffer out = ByteBuffer.allocate(1 + IV_BYTES + sealed.length);
            out.put(VERSION).put(iv).put(sealed);
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "huella", ".tmp");
            Files.write(tmp, out.array());
            DurableFiles.replace(tmp, fileOf(userId));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("No se pudo cifrar la huella de voz", e);
        } catch (IOException e) {
            DurableFiles.failed(fileOf(userId), e);
            // Sin esto la persona creería que su voz quedó registrada y la perdería al reiniciar.
            throw new IllegalStateException("No se pudo guardar la huella de voz", e);
        }
    }

    @Override
    public synchronized Optional<float[]> find(String userId) {
        if (userId == null || userId.isBlank()) {
            return Optional.empty();
        }
        Path file = fileOf(userId);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw new IOException("archivo demasiado grande");
            }
            ByteBuffer in = ByteBuffer.wrap(Files.readAllBytes(file));
            if (in.remaining() < 1 + IV_BYTES + TAG_BITS / 8 + Float.BYTES || in.get() != VERSION) {
                throw new IOException("formato desconocido");
            }
            byte[] iv = new byte[IV_BYTES];
            in.get(iv);
            byte[] sealed = new byte[in.remaining()];
            in.get(sealed);
            ByteBuffer plain = ByteBuffer.wrap(cipher(Cipher.DECRYPT_MODE, iv, userId).doFinal(sealed));
            if (plain.remaining() % Float.BYTES != 0) {
                throw new IOException("tamaño inesperado");
            }
            float[] voiceprint = new float[plain.remaining() / Float.BYTES];
            for (int i = 0; i < voiceprint.length; i++) {
                voiceprint[i] = plain.getFloat();
            }
            return Optional.of(voiceprint);
        } catch (IOException | GeneralSecurityException e) {
            // Llave distinta o archivo alterado: se trata como «sin voz registrada». Nunca se registra el contenido.
            log.warn("Hay una huella de voz guardada que no se pudo abrir ({}). Hay que registrar la voz de nuevo.",
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    @Override
    public synchronized void delete(String userId) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(fileOf(userId));
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo borrar la huella de voz", e);
        }
    }

    private Cipher cipher(int mode, byte[] iv, String userId) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
        cipher.updateAAD(userId.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    private Path fileOf(String userId) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(userId.getBytes(StandardCharsets.UTF_8));
            return dir.resolve(HexFormat.of().formatHex(hash, 0, 16) + ".huella");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
