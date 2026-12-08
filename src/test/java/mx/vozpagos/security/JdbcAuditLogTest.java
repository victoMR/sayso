package mx.vozpagos.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DbTestSupport;
import mx.vozpagos.storage.DurableFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** La bitácora de auditoría en la base: se anexa, sobrevive al reinicio y no se reescribe. */
class JdbcAuditLogTest {

    @TempDir
    Path dir;

    private Db db;

    @BeforeEach
    void abre() {
        db = DbTestSupport.fresh();
    }

    @AfterEach
    void cierra() {
        db.close();
    }

    private static AuditEvent event(String type, long second) {
        return new AuditEvent(Instant.parse("2026-12-07T12:00:00Z").plusSeconds(second), "demo", type, "op-" + second,
                "OK", "monto=100");
    }

    @Test
    void guardaLosEventosEnOrdenYSobrevivenAlReinicio() {
        JdbcAuditLog log = new JdbcAuditLog(db, null);
        log.record(event("TRANSFER_CONFIRMATION", 1));
        log.record(event("RECEIVING_ACCOUNT_CHOSEN", 2));

        List<AuditEvent> after = new JdbcAuditLog(db, null).recent();

        assertThat(after).extracting(AuditEvent::type).containsExactly("TRANSFER_CONFIRMATION", "RECEIVING_ACCOUNT_CHOSEN");
        assertThat(after.get(0)).isEqualTo(event("TRANSFER_CONFIRMATION", 1));
    }

    @Test
    void recortaLoQueNoCabeSinTirarElEvento() {
        JdbcAuditLog log = new JdbcAuditLog(db, null);
        log.record(new AuditEvent(Instant.parse("2026-12-07T12:00:00Z"), "u".repeat(200), "T", null, null, "d".repeat(5_000)));

        AuditEvent saved = log.recent().get(0);

        assertThat(saved.userId()).hasSize(80);
        assertThat(saved.detail()).hasSize(1_000);
    }

    @Test
    void laBitacoraDeArchivoSeImportaUnaSolaVez() throws Exception {
        Path file = dir.resolve("bitacora.jsonl");
        FileAuditLog legacy = new FileAuditLog(file);
        legacy.record(event("UNO", 1));
        legacy.record(event("DOS", 2));
        String before = Files.readString(file);

        assertThat(new JdbcAuditLog(db, file).recent()).extracting(AuditEvent::type).containsExactly("UNO", "DOS");
        assertThat(new JdbcAuditLog(db, file).recent()).hasSize(2);
        assertThat(Files.readString(file)).isEqualTo(before);
    }

    @Test
    void siLaBaseFallaLaOperacionSigueYSeAvisaEnLaSalud() {
        DurableFiles.storeSaved("audit_events");
        JdbcAuditLog log = new JdbcAuditLog(db, null);
        db.close();

        log.record(event("X", 1));

        assertThat(DurableFiles.failures()).anyMatch(f -> f.file().equals("mariadb-audit_events"));
        DurableFiles.storeSaved("audit_events");
    }

    @Test
    void unTextoConComillasOSqlSeGuardaTalCualSinEjecutarse() {
        JdbcAuditLog log = new JdbcAuditLog(db, null);
        String hostile = "x'); DROP TABLE audit_events; --";

        log.record(new AuditEvent(Instant.parse("2026-12-07T12:00:00Z"), hostile, "T", hostile, hostile, hostile));

        assertThat(log.recent()).hasSize(1);
        assertThat(log.recent().get(0).detail()).isEqualTo(hostile);
        assertThatThrownBy(() -> db.jdbc().queryForObject("SELECT COUNT(*) FROM tabla_que_no_existe", Integer.class))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
}
