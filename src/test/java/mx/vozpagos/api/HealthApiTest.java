package mx.vozpagos.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import mx.vozpagos.storage.DurableFiles;
import mx.vozpagos.storage.StorageTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

/** Revisión de salud: abierta aunque haya código de acceso, y en 503 mientras un archivo no se guarda. */
// Servidor propio para esta clase: lo que deja una clase de prueba no debe verlo la siguiente.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.gateway.file=", "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=",
        "vozpagos.ai.mode=reglas", "VOZPAGOS_ACCESS_CODE=jurado-2026-demo"})
@AutoConfigureMockMvc
class HealthApiTest {

    @Autowired
    private MockMvc mvc;

    @TempDir
    Path dir;

    @BeforeEach
    void limpia() {
        // El registro de fallas es de todo el proceso: otra prueba pudo dejar una anotada.
        StorageTestSupport.forgetFailures();
    }

    @Test
    void respondeSinCodigoDeAccesoYNoRevelaConfiguracion() throws Exception {
        mvc.perform(post("/api/sessions")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/health")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.storage.ok").value(true))
                .andExpect(jsonPath("$.uptimeSeconds").isNumber())
                .andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void unArchivoQueNoSeGuardaLaPoneEn503HastaQueSeGuarda() throws Exception {
        Path file = dir.resolve("pedidos.json");
        DurableFiles.failed(file, new IOException("disco lleno"));
        try {
            mvc.perform(get("/api/health")).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.status").value("DEGRADED"))
                    .andExpect(jsonPath("$.storage.ok").value(false))
                    .andExpect(jsonPath("$.storage.failing[0].file").value("pedidos.json"))
                    .andExpect(jsonPath("$.storage.failing[0].error").value("IOException"));
        } finally {
            Path tmp = dir.resolve("pedidos.json.tmp");
            Files.writeString(tmp, "{}");
            DurableFiles.replace(tmp, file);
        }
        mvc.perform(get("/api/health")).andExpect(status().isOk());
    }
}
