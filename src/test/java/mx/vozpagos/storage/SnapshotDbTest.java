package mx.vozpagos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * El documento por almacén ({@code store_documents}): hoy sirve para importar lo que había antes de que los
 * almacenes pasaran a tablas propias, y es el modo de archivo cuando no hay base de datos.
 */
class SnapshotDbTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path tmp;
    private Db db;

    @BeforeEach
    void setUp() {
        db = DbTestSupport.fresh();
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    private static JsonNode doc(String value) throws Exception {
        return JSON.readTree("{\"v\":\"" + value + "\"}");
    }

    @Test
    void elDocumentoSobreviveAlReinicioYCadaGuardadoSubeLaRevision() throws Exception {
        Snapshot first = Snapshot.of("prueba", "la prueba", null, db);
        first.write(doc("uno"));
        first.write(doc("dos"));

        assertThat(Snapshot.of("prueba", "la prueba", null, db).read().path("v").asText()).isEqualTo("dos");
        Map<String, Object> row = db.jdbc().queryForMap("SELECT revision, checksum FROM store_documents WHERE name = 'prueba'");
        assertThat(((Number) row.get("revision")).longValue()).isEqualTo(2);
        assertThat(String.valueOf(row.get("checksum"))).hasSize(64);
    }

    @Test
    void sinNadaGuardadoLeeNulo() {
        assertThat(Snapshot.of("vacio", "lo vacío", null, db).read()).isNull();
    }

    @Test
    void elArchivoDeAntesSeImportaUnaSolaVezYQuedaIntacto() throws Exception {
        Path file = tmp.resolve("agenda").resolve("viejo.json");
        Snapshot.of("viejo", "lo viejo", file, null).write(doc("de archivo"));
        String before = Files.readString(file);

        Snapshot migrated = Snapshot.of("viejo", "lo viejo", file, db);
        assertThat(migrated.read().path("v").asText()).isEqualTo("de archivo");
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM store_documents", Integer.class)).isEqualTo(1);

        // Ya en la base, lo que cambie el archivo viejo no cuenta.
        Snapshot.of("viejo", "lo viejo", file, null).write(doc("intruso"));
        assertThat(Snapshot.of("viejo", "lo viejo", file, db).read().path("v").asText()).isEqualTo("de archivo");
        assertThat(before).contains("de archivo");
    }

    @Test
    void sinBaseSigueGuardandoEnArchivoComoSiempre() throws Exception {
        Path file = tmp.resolve("solo.json");
        Snapshot.of("solo", "lo solo", file, null).write(doc("hola"));

        assertThat(Files.isRegularFile(file)).isTrue();
        assertThat(Snapshot.of("solo", "lo solo", file, null).read().path("v").asText()).isEqualTo("hola");
    }

    @Test
    void siLaBaseFallaAlGuardarSeAvisaYSeMarcaEnLaSalud() throws Exception {
        DurableFiles.storeSaved("documents-prueba");
        Snapshot snapshot = Snapshot.of("prueba", "la prueba", null, db);
        db.close();

        assertThatThrownBy(() -> snapshot.write(doc("x"))).isInstanceOf(IllegalStateException.class);
        assertThat(DurableFiles.failures()).anyMatch(f -> f.file().equals("mariadb-documents-prueba"));
        DurableFiles.storeSaved("documents-prueba");
    }

    @Test
    void siLaBaseNoSeAlcanzaAlLeerNoSeDiceQueNoHayNada() {
        Snapshot snapshot = Snapshot.of("prueba", "la prueba", null, db);
        db.close();

        assertThatThrownBy(snapshot::read).isInstanceOf(IllegalStateException.class);
    }
}
