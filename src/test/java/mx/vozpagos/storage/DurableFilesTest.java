package mx.vozpagos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Reemplazo de archivos de los almacenes y registro de los que no se pudieron guardar. */
class DurableFilesTest {

    @TempDir
    Path dir;

    @BeforeEach
    void limpia() {
        DurableFiles.reset();
    }

    @Test
    void reemplazaElArchivoYNoDejaElTemporal() throws IOException {
        Path file = dir.resolve("libro.json");
        Files.writeString(file, "viejo");
        Path tmp = dir.resolve("libro.json.tmp");
        Files.writeString(tmp, "nuevo");

        DurableFiles.replace(tmp, file);

        assertThat(Files.readString(file)).isEqualTo("nuevo");
        assertThat(tmp).doesNotExist();
    }

    @Test
    void creaElArchivoSiTodaviaNoExiste() throws IOException {
        Path file = dir.resolve("nuevo.json");
        Path tmp = dir.resolve("nuevo.json.tmp");
        Files.writeString(tmp, "{}");

        DurableFiles.replace(tmp, file);

        assertThat(Files.readString(file)).isEqualTo("{}");
    }

    @Test
    void siNoSePuedeMoverBorraElTemporalYLanzaElError() throws IOException {
        // El destino es una carpeta con algo adentro: no se puede reemplazar por un archivo.
        Path target = dir.resolve("ocupado");
        Files.createDirectories(target);
        Files.writeString(target.resolve("adentro.txt"), "x");
        Path tmp = dir.resolve("ocupado.tmp");
        Files.writeString(tmp, "nuevo");

        assertThatThrownBy(() -> DurableFiles.replace(tmp, target)).isInstanceOf(IOException.class);

        assertThat(tmp).doesNotExist();
        assertThat(target.resolve("adentro.txt")).exists();
    }

    @Test
    void unaFallaQuedaAnotadaHastaQueEseArchivoSeGuardaBien() throws IOException {
        Path file = dir.resolve("fiado.json");

        DurableFiles.failed(file, new IOException("disco lleno"));
        DurableFiles.failed(file, new IOException("otra vez"));

        assertThat(DurableFiles.failures()).filteredOn(f -> f.file().equals("fiado.json"))
                .singleElement().satisfies(f -> {
                    assertThat(f.error()).isEqualTo("IOException");
                    assertThat(f.since()).isNotNull();
                });

        Path tmp = dir.resolve("fiado.json.tmp");
        Files.writeString(tmp, "{}");
        DurableFiles.replace(tmp, file);

        assertThat(DurableFiles.failures()).noneMatch(f -> f.file().equals("fiado.json"));
    }
}
