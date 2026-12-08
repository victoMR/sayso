package mx.vozpagos.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import mx.vozpagos.storage.Db;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

/** La app completa arrancando con base de datos: se crea la cuenta por la API y queda en las tablas. */
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {"vozpagos.voice.mode=fake", "vozpagos.recurring.file=", "vozpagos.catalog.file=", "vozpagos.bills.file=", "vozpagos.tabs.file=", "vozpagos.pools.file=", "vozpagos.orders.file=", "vozpagos.sellers.file=", "vozpagos.loyalty.file=", "vozpagos.cash.file=",
        "vozpagos.gateway.file=", "vozpagos.voice.store.dir=", "vozpagos.audit.file=", "vozpagos.lockout.file=",
        "vozpagos.accounts.file=", "vozpagos.receiving.file=", "vozpagos.ai.mode=reglas",
        "vozpagos.db.url=jdbc:h2:mem:cableado;MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "vozpagos.db.user=sa", "vozpagos.db.password="})
@AutoConfigureMockMvc
class DbWiringApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Db db;

    @Test
    void laCuentaCreadaPorLaApiQuedaEnLaBaseYLaSaludEstaArriba() throws Exception {
        mvc.perform(post("/api/auth/register").contentType("application/json")
                .content("{\"name\":\"Ana López\",\"email\":\"ana@ejemplo.mx\",\"password\":\"clave-larga-1\"}"))
                .andExpect(status().isOk());

        assertThat(db.jdbc().queryForObject("SELECT name FROM accounts WHERE email = ?", String.class, "ana@ejemplo.mx"))
                .isEqualTo("Ana López");
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM sessions", Integer.class)).isEqualTo(1);
        mvc.perform(get("/api/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void lasMigracionesDejaronTodasLasTablas() {
        for (String table : new String[] {"accounts", "sessions", "receiving_accounts", "receiving_choice", "audit_events",
                "lockouts", "ledger_charges", "ledger_external_payments", "ledger_practice", "store_documents", "voiceprints", "shops", "products", "orders", "order_lines", "tabs", "tab_links", "pools", "pool_gifts", "bills", "bill_parts", "bill_part_charges", "sellers", "loyalty_programs", "loyalty_cards", "cash_sales", "cash_sale_lines", "recurring_charges"}) {
            assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isNotNull();
        }
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM \"flyway_schema_history\" WHERE \"success\" = TRUE",
                Integer.class)).isGreaterThanOrEqualTo(1);
    }
}
