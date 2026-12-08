package mx.vozpagos.voice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DbTestSupport;
import mx.vozpagos.storage.DurableFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Las huellas de voz en la base de datos: solo texto cifrado, atado a la persona, y borrado de verdad. */
class VoiceprintDbTest {

    private static final float[] PRINT = {0.25f, -0.5f, 0.125f, 0.75f};

    @TempDir
    Path tmp;
    private Db db;
    private Path dir;
    private byte[] key;

    @BeforeEach
    void setUp() {
        db = DbTestSupport.fresh();
        dir = tmp.resolve("huellas").resolve("onnx");
        key = EncryptedFileVoiceprintStore.loadOrCreateKey(tmp.resolve("llaves").resolve("voz.key"));
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    private EncryptedFileVoiceprintStore open() {
        return new EncryptedFileVoiceprintStore(dir, key, db);
    }

    @Test
    void laHuellaSobreviveAlReinicioYEnLaBaseSoloHayTextoCifrado() {
        open().save("ana", PRINT);

        assertThat(open().find("ana").orElseThrow()).containsExactly(PRINT);
        byte[] sealed = db.jdbc().queryForObject("SELECT sealed FROM voiceprints", byte[].class);
        assertThat(sealed).isNotNull();
        // Ni el identificador ni los números de la huella aparecen en claro.
        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain("ana");
        assertThat(db.jdbc().queryForObject("SELECT user_hash FROM voiceprints", String.class)).doesNotContain("ana");
    }

    @Test
    void volverAGuardarReemplazaLaHuella() {
        EncryptedFileVoiceprintStore store = open();
        store.save("ana", PRINT);
        store.save("ana", new float[] {1f, 2f});

        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM voiceprints", Integer.class)).isEqualTo(1);
        assertThat(open().find("ana").orElseThrow()).containsExactly(1f, 2f);
    }

    @Test
    void unaHuellaCopiadaAOtraPersonaNoAbre() {
        open().save("ana", PRINT);
        String sealedHex = db.jdbc().queryForObject("SELECT user_hash FROM voiceprints", String.class);
        byte[] sealed = db.jdbc().queryForObject("SELECT sealed FROM voiceprints", byte[].class);
        // Se copia el texto cifrado de Ana al registro de Beto.
        EncryptedFileVoiceprintStore store = open();
        store.save("beto", PRINT);
        db.jdbc().update("UPDATE voiceprints SET sealed = ? WHERE user_hash <> ?", sealed, sealedHex);

        assertThat(store.find("beto")).isEmpty();
        assertThat(store.find("ana")).isPresent();
    }

    @Test
    void conOtraLlaveLaHuellaNoAbre() {
        open().save("ana", PRINT);
        byte[] other = new byte[32];
        Arrays.fill(other, (byte) 7);

        assertThat(new EncryptedFileVoiceprintStore(dir, other, db).find("ana")).isEmpty();
    }

    @Test
    void losModosNoComparteRegistro() {
        open().save("ana", PRINT);
        Path fake = tmp.resolve("huellas").resolve("fake");

        assertThat(new EncryptedFileVoiceprintStore(fake, key, db).find("ana")).isEmpty();
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM voiceprints", Integer.class)).isEqualTo(1);
    }

    @Test
    void laHuellaDeArchivoSePasaALaBaseAlArrancarYElArchivoQueda() throws Exception {
        new EncryptedFileVoiceprintStore(dir, key).save("ana", PRINT);

        EncryptedFileVoiceprintStore store = open();
        // Al arrancar ya pasó a la base, sin que nadie tenga que usar su voz.
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM voiceprints", Integer.class)).isEqualTo(1);
        assertThat(store.find("ana").orElseThrow()).containsExactly(PRINT);
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM voiceprints", Integer.class)).isEqualTo(1);
        try (var files = Files.list(dir)) {
            assertThat(files.count()).isEqualTo(1);
        }
    }

    @Test
    void borrarQuitaLaHuellaDeLaBaseYDelArchivoDeAntesYNoVuelve() throws Exception {
        new EncryptedFileVoiceprintStore(dir, key).save("ana", PRINT);
        EncryptedFileVoiceprintStore store = open();
        assertThat(store.find("ana")).isPresent();

        store.delete("ana");

        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM voiceprints", Integer.class)).isZero();
        try (var files = Files.list(dir)) {
            assertThat(files.count()).isZero();
        }
        assertThat(open().find("ana")).isEmpty();
    }

    @Test
    void siLaBaseFallaAlGuardarSeAvisaYSeMarcaEnLaSalud() {
        DurableFiles.storeSaved("voiceprints");
        EncryptedFileVoiceprintStore store = open();
        db.close();

        assertThatThrownBy(() -> store.save("ana", PRINT)).isInstanceOf(IllegalStateException.class);
        assertThat(DurableFiles.failures()).anyMatch(f -> f.file().equals("mariadb-voiceprints"));
        DurableFiles.storeSaved("voiceprints");
    }

    @Test
    void conLaBaseCaidaNoSeDiceQueNoHayVozRegistrada() {
        EncryptedFileVoiceprintStore store = open();
        store.save("ana", PRINT);
        db.close();

        assertThatThrownBy(() -> store.find("ana")).isInstanceOf(IllegalStateException.class);
    }
}
