package mx.vozpagos.voice;

import static mx.vozpagos.TestSupport.USER;
import static mx.vozpagos.TestSupport.impostorVoice;
import static mx.vozpagos.TestSupport.ownerVoice;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** La huella de voz sobrevive a un reinicio, cifrada, y se puede borrar. */
class EncryptedFileVoiceprintStoreTest {

    private static final float[] PRINT = {0.25f, -0.5f, 0.125f, 0.75f};

    @TempDir
    Path tmp;
    private Path dir;
    private byte[] key;

    @BeforeEach
    void setUp() {
        dir = tmp.resolve("huellas");
        key = EncryptedFileVoiceprintStore.loadOrCreateKey(tmp.resolve("llaves").resolve("voz.key"));
    }

    private EncryptedFileVoiceprintStore open() {
        return new EncryptedFileVoiceprintStore(dir, key);
    }

    private Path onlyFile() throws IOException {
        try (var files = Files.list(dir)) {
            List<Path> all = files.toList();
            assertEquals(1, all.size());
            return all.get(0);
        }
    }

    @Test
    void aSavedVoiceprintIsStillThereAfterARestart() {
        open().save(USER, PRINT);
        assertArrayEquals(PRINT, open().find(USER).orElseThrow());
        assertTrue(open().find("otra-persona").isEmpty());
    }

    @Test
    void theKeyFileIsCreatedOnceAndReused() {
        Path keyFile = tmp.resolve("llaves").resolve("voz.key");
        assertTrue(Files.exists(keyFile));
        assertArrayEquals(key, EncryptedFileVoiceprintStore.loadOrCreateKey(keyFile));
        assertEquals(32, key.length);
    }

    @Test
    void theFileShowsNeitherTheVoiceprintNorWhoseItIs() throws IOException {
        open().save(USER, PRINT);
        Path file = onlyFile();
        assertFalse(file.getFileName().toString().contains(USER));
        byte[] raw = Files.readAllBytes(file);
        ByteBuffer plain = ByteBuffer.allocate(PRINT.length * Float.BYTES);
        for (float f : PRINT) {
            plain.putFloat(f);
        }
        assertFalse(contains(raw, plain.array()));
        // Cada guardado usa un vector de inicio nuevo: el mismo contenido no produce el mismo archivo.
        open().save(USER, PRINT);
        assertFalse(Arrays.equals(raw, Files.readAllBytes(onlyFile())));
    }

    @Test
    void withAnotherKeyOrATamperedFileThereIsNoVoiceprint() throws IOException {
        open().save(USER, PRINT);
        byte[] other = key.clone();
        other[0] ^= 1;
        assertTrue(new EncryptedFileVoiceprintStore(dir, other).find(USER).isEmpty());

        Path file = onlyFile();
        byte[] raw = Files.readAllBytes(file);
        raw[raw.length - 1] ^= 1;
        Files.write(file, raw);
        assertTrue(open().find(USER).isEmpty());
    }

    @Test
    void aVoiceprintCopiedOntoAnotherPersonsFileDoesNotOpen() throws IOException {
        EncryptedFileVoiceprintStore store = open();
        store.save("atacante", PRINT);
        Path attacker = onlyFile();
        store.save(USER, new float[] {1f, 0f, 0f, 0f});
        try (var files = Files.list(dir)) {
            Path victim = files.filter(p -> !p.equals(attacker)).findFirst().orElseThrow();
            Files.copy(attacker, victim, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        assertTrue(open().find(USER).isEmpty());
    }

    @Test
    void deletingRemovesItFromDisk() throws IOException {
        EncryptedFileVoiceprintStore store = open();
        store.save(USER, PRINT);
        store.delete(USER);
        assertTrue(open().find(USER).isEmpty());
        try (var files = Files.list(dir)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void aBadKeyIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new EncryptedFileVoiceprintStore(dir, new byte[16]));
        assertThrows(IllegalStateException.class, () -> EncryptedFileVoiceprintStore.decodeKey("no es base64 !!"));
        assertThrows(IllegalStateException.class, () -> EncryptedFileVoiceprintStore.decodeKey("AAAA"));
    }

    @Test
    void theDemoVerifierKeepsItsEnrollmentAcrossARestart() {
        new FakeSpeakerVerifier(open()).enroll(USER, List.of(ownerVoice(), ownerVoice(), ownerVoice()));
        FakeSpeakerVerifier restarted = new FakeSpeakerVerifier(open());
        assertTrue(restarted.isEnrolled(USER));
        assertTrue(restarted.verify(USER, ownerVoice()).accepted());
        assertFalse(restarted.verify(USER, impostorVoice()).accepted());
        restarted.delete(USER);
        assertFalse(new FakeSpeakerVerifier(open()).isEnrolled(USER));
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            if (Arrays.equals(haystack, i, i + needle.length, needle, 0, needle.length)) {
                return true;
            }
        }
        return false;
    }
}
