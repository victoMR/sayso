package mx.vozpagos.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import mx.vozpagos.storage.DurableFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** El libro en un archivo JSON, con reemplazo atómico (un temporal que se mueve sobre el bueno). */
final class FileLedgerStore implements LedgerStore {

    private static final Logger log = LoggerFactory.getLogger(FileLedgerStore.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path file;

    FileLedgerStore(Path file) {
        this.file = file;
    }

    @Override
    public Optional<JsonNode> load() throws IOException {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        return Optional.of(JSON.readTree(Files.readString(file)));
    }

    @Override
    public void save(ObjectNode root) throws IOException {
        try {
            Path dir = file.toAbsolutePath().getParent();
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "libro", ".tmp");
            Files.writeString(tmp, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root));
            DurableFiles.replace(tmp, file);
        } catch (IOException e) {
            DurableFiles.failed(file, e);
            throw e;
        }
    }

    // Un archivo ilegible no se pisa: se aparta para poder revisarlo.
    @Override
    public void setAside() {
        try {
            Files.move(file, file.resolveSibling(file.getFileName() + ".ilegible"), StandardCopyOption.REPLACE_EXISTING);
            log.warn("No se pudo leer el libro guardado; se apartó como {}.ilegible y se empieza de nuevo.",
                    file.getFileName());
        } catch (IOException e) {
            log.warn("No se pudo leer ni apartar el libro guardado {}: {}", file, e.toString());
        }
    }

    @Override
    public String describe() {
        return file.toString();
    }
}
