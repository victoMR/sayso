package mx.vozpagos.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** La bitácora sobrevive a un reinicio y solo crece. */
class FileAuditLogTest {

    private static final Instant T = Instant.parse("2026-01-15T18:00:00Z");

    @TempDir
    Path tmp;
    private Path file;

    @BeforeEach
    void setUp() {
        file = tmp.resolve("agenda").resolve("bitacora.jsonl");
    }

    private static AuditEvent event(int i) {
        return new AuditEvent(T.plusSeconds(i), "demo", "TRANSFER_CONFIRMATION", "op-" + i, "APPROVED",
                i % 2 == 0 ? null : "monto=50000 \"con comillas\" y acentos: María");
    }

    @Test
    void eventsAreStillThereAfterARestartInOrder() {
        FileAuditLog first = new FileAuditLog(file);
        first.record(event(1));
        first.record(event(2));
        FileAuditLog again = new FileAuditLog(file);
        assertEquals(List.of(event(1), event(2)), again.recent());
        again.record(event(3));
        assertEquals(List.of(event(1), event(2), event(3)), new FileAuditLog(file).recent());
    }

    @Test
    void theFileOnlyGrowsOneLinePerEvent() throws IOException {
        FileAuditLog log = new FileAuditLog(file);
        log.record(event(1));
        String before = Files.readString(file);
        new FileAuditLog(file).record(event(2));
        String after = Files.readString(file);
        assertTrue(after.startsWith(before));
        assertEquals(2, after.lines().count());
    }

    @Test
    void aDamagedLineIsSkippedAndLeftInTheFile() throws IOException {
        new FileAuditLog(file).record(event(1));
        Files.writeString(file, "esto no es un evento\n", StandardOpenOption.APPEND);
        FileAuditLog again = new FileAuditLog(file);
        again.record(event(2));
        assertEquals(List.of(event(1), event(2)), again.recent());
        assertTrue(Files.readString(file).contains("esto no es un evento"));
    }

    @Test
    void memoryKeepsOnlyTheMostRecentButTheFileKeepsEverything() throws IOException {
        FileAuditLog log = new FileAuditLog(file);
        for (int i = 0; i < 1_050; i++) {
            log.record(event(i));
        }
        List<AuditEvent> recent = new FileAuditLog(file).recent();
        assertEquals(1_000, recent.size());
        assertEquals(event(1_049), recent.get(recent.size() - 1));
        assertEquals(1_050, Files.readString(file).lines().count());
    }
}
