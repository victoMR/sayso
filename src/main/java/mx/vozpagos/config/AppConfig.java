package mx.vozpagos.config;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.OutputConfig;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import mx.vozpagos.ai.ClaudeIntentInterpreter;
import mx.vozpagos.ai.GroqIntentInterpreter;
import mx.vozpagos.dialog.DialogEngine;
import mx.vozpagos.dialog.IntentInterpreter;
import mx.vozpagos.payments.InMemoryPaymentGateway;
import mx.vozpagos.payments.PaymentGateway;
import mx.vozpagos.payments.PeyClient;
import mx.vozpagos.payments.PeyGateway;
import mx.vozpagos.security.AuditLog;
import mx.vozpagos.security.ConfirmationService;
import mx.vozpagos.security.FraudShield;
import mx.vozpagos.security.InMemoryAuditLog;
import mx.vozpagos.security.SecondFactor;
import mx.vozpagos.security.SpeechTranscriber;
import mx.vozpagos.security.UnavailableSecondFactor;
import mx.vozpagos.voice.FakeSpeakerVerifier;
import mx.vozpagos.voice.InMemoryVoiceprintStore;
import mx.vozpagos.voice.OnnxSpeakerVerifier;
import mx.vozpagos.voice.SpeakerVerifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import mx.vozpagos.storage.Db;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Arma las piezas según application.properties. */
@Configuration
public class AppConfig {

    private static final Logger log = LoggerFactory.getLogger(AppConfig.class);

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * La base de datos (MariaDB). Solo existe con {@code vozpagos.db.url}: sin ella, todo se guarda en archivos
     * JSON como antes. Al crearse corre las migraciones (Flyway) y, si falta algo o no responde, la app no arranca:
     * es mejor no abrir que abrir guardando en otro lado.
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnExpression("'${vozpagos.db.url:}' != ''")
    public Db db(@Value("${vozpagos.db.url}") String url, @Value("${vozpagos.db.user:sayso_app}") String user,
                 @Value("${vozpagos.db.password:}") String password,
                 @Value("${vozpagos.db.migrate-user:}") String migrateUser,
                 @Value("${vozpagos.db.migrate-password:}") String migratePassword) {
        Db db = Db.connect(url, user, password, migrateUser, migratePassword);
        log.info("Datos en la base de datos (cuentas, sesiones, cuenta donde se recibe, libro de cobros, "
                + "bitácora de auditoría y bloqueos).");
        return db;
    }

    @Bean
    public mx.vozpagos.accounts.Accounts accounts(
            @Value("${vozpagos.accounts.file:data/agenda/usuarios.json}") String file, Clock clock,
            ObjectProvider<Db> db) {
        return new mx.vozpagos.accounts.Accounts(file.isBlank() ? null : Path.of(file), clock, db.getIfAvailable());
    }

    @Bean
    public Settings settings(
            @Value("${vozpagos.demo.account-id:demo}") String demoAccountId,
            @Value("${vozpagos.limits.max-transfer-centavos:1000000}") long maxTransferCentavos,
            @Value("${vozpagos.limits.daily-centavos:1500000}") long dailyCentavos,
            @Value("${vozpagos.limits.second-factor-threshold-centavos:300000}") long secondFactorThreshold,
            @Value("${vozpagos.confirmation.ttl-seconds:90}") long ttlSeconds,
            @Value("${vozpagos.confirmation.max-attempts:3}") int maxAttempts,
            @Value("${vozpagos.confirmation.lockout-after-failures:5}") int lockoutAfterFailures,
            @Value("${vozpagos.confirmation.lockout-minutes:15}") long lockoutMinutes) {
        return new Settings(demoAccountId, maxTransferCentavos, dailyCentavos, secondFactorThreshold,
                Duration.ofSeconds(ttlSeconds), maxAttempts, lockoutAfterFailures,
                Duration.ofMinutes(lockoutMinutes));
    }

    @Bean
    public AuditLog auditLog(@Value("${vozpagos.audit.file:data/agenda/bitacora.jsonl}") String file,
                             ObjectProvider<Db> db) {
        Db database = db.getIfAvailable();
        if (database != null) {
            log.info("Bitácora de auditoría en la tabla audit_events (solo-anexar).");
            return new mx.vozpagos.security.JdbcAuditLog(database, file.isBlank() ? null : Path.of(file));
        }
        if (file.isBlank()) {
            return new InMemoryAuditLog();
        }
        log.info("Bitácora de auditoría en {} (solo-anexar).", file);
        return new mx.vozpagos.security.FileAuditLog(Path.of(file));
    }

    /**
     * Dónde viven las huellas de voz. Con carpeta configurada van a disco cifradas; cada modo de
     * verificación usa su propia subcarpeta porque sus huellas no son intercambiables.
     */
    private mx.vozpagos.voice.VoiceprintStore voiceprintStore(String mode, String dir, String key, String keyFile,
            Db database) {
        if (dir.isBlank()) {
            log.info("Huellas de voz solo en memoria: se pierden al reiniciar.");
            return new InMemoryVoiceprintStore();
        }
        byte[] aes = key.isBlank()
                ? mx.vozpagos.voice.EncryptedFileVoiceprintStore.loadOrCreateKey(Path.of(keyFile))
                : mx.vozpagos.voice.EncryptedFileVoiceprintStore.decodeKey(key);
        log.info("Huellas de voz cifradas {} (llave: {}).",
                database != null ? "en la base de datos (las de " + dir + " se pasan al usarse)" : "en " + dir,
                key.isBlank() ? "archivo " + keyFile : "variable de entorno");
        return new mx.vozpagos.voice.EncryptedFileVoiceprintStore(Path.of(dir).resolve(mode.toLowerCase()), aes,
                database);
    }

    /** La cuenta bancaria donde el negocio recibe sus cobros. Con cobros de demostración no se usa. */
    @Bean
    public mx.vozpagos.payments.ReceivingAccounts receivingAccounts(Clock clock,
            @Value("${vozpagos.receiving.file:data/agenda/cuenta-cobro.json}") String file, ObjectProvider<Db> db) {
        return new mx.vozpagos.payments.ReceivingAccounts(file.isBlank() ? null : Path.of(file), clock,
                db.getIfAvailable());
    }

    @Bean
    public PaymentGateway paymentGateway(@Value("${vozpagos.gateway:mock}") String kind, Clock clock,
            Settings settings, mx.vozpagos.payments.ReceivingAccounts receiving, @Value("${vozpagos.gateway.file:data/agenda/libro-demo.json}") String ledgerFile,
            @Value("${vozpagos.pey.base-url:https://api.pey.mx}") String peyBaseUrl,
            @Value("${PEY_API_KEY:}") String peyApiKey,
            @Value("${vozpagos.pey.bank-account-id:}") String peyBankAccountId,
            @Value("${vozpagos.pey.charge-ttl-seconds:600}") long peyTtlSeconds,
            @Value("${vozpagos.pey.poll-seconds:5}") long peyPollSeconds,
            @Value("${vozpagos.pey.timeout-seconds:15}") long peyTimeoutSeconds,
            @Value("${vozpagos.public-url:}") String publicUrl, ObjectProvider<Db> db) {
        boolean pey = "pey".equalsIgnoreCase(kind);
        if (!pey && !"mock".equalsIgnoreCase(kind)) {
            throw new IllegalStateException("vozpagos.gateway debe ser 'mock' o 'pey'");
        }
        Db database = db.getIfAvailable();
        java.nio.file.Path legacyLedger = ledgerFile.isBlank() ? null : java.nio.file.Path.of(ledgerFile);
        InMemoryPaymentGateway demo = database != null
                ? InMemoryPaymentGateway.withDemoData(clock, settings, database, legacyLedger)
                : InMemoryPaymentGateway.withDemoData(clock, settings, legacyLedger);
        String book = database != null ? "base de datos" + (demo.restored() ? " (recuperado)" : " (nuevo)")
                : ledgerFile.isBlank() ? "solo en memoria"
                : ledgerFile + (demo.restored() ? " (recuperado)" : " (nuevo)");
        if (!pey) {
            log.info("Pasarela de pagos de demostración (no mueve dinero real). Libro: {}.", book);
            return demo;
        }
        // La llave se lee del entorno o de config/application.properties; nunca se escribe en el log.
        PeyClient client = new PeyClient(peyBaseUrl, peyApiKey, peyBankAccountId,
                Duration.ofSeconds(peyTimeoutSeconds));
        // La cuenta que el negocio registra desde la app recibe los cobros en cuanto queda activa.
        receiving.connect(client);
        client.receiveIn(receiving::receivingId);
        log.warn("*** COBROS REALES: «Cobrar» genera cobros CoDi en producción con la API de Pey ({}). "
                + "«Enviar», saldo y contactos siguen siendo de demostración. Libro: {}. ***", peyBaseUrl, book);
        return new PeyGateway(demo, client, clock, peyTtlSeconds, Duration.ofSeconds(peyPollSeconds), publicUrl);
    }

    @Bean
    public SpeakerVerifier speakerVerifier(
            @Value("${vozpagos.voice.mode:fake}") String mode,
            @Value("${vozpagos.voice.model-path:models/speaker.onnx}") String modelPath,
            @Value("${vozpagos.voice.threshold:0.45}") double threshold,
            @Value("${vozpagos.voice.min-enroll-samples:3}") int minEnrollSamples,
            @Value("${vozpagos.voice.store.dir:data/enrollments}") String storeDir,
            @Value("${vozpagos.voice.store.key:}") String storeKey,
            @Value("${vozpagos.voice.store.key-file:config/voz.key}") String storeKeyFile,
            ObjectProvider<Db> db) {
        if ("onnx".equalsIgnoreCase(mode)) {
            log.info("Verificación de voz con modelo ONNX.");
            return new OnnxSpeakerVerifier(Path.of(modelPath), threshold, minEnrollSamples,
                    voiceprintStore("onnx", storeDir, storeKey, storeKeyFile, db.getIfAvailable()));
        }
        if (!"fake".equalsIgnoreCase(mode)) {
            throw new IllegalStateException("vozpagos.voice.mode debe ser 'fake' u 'onnx'");
        }
        log.warn("*** VERIFICACIÓN DE VOZ EN MODO DEMO (fake): NO ES SEGURA, acepta casi cualquier voz. ***");
        return new FakeSpeakerVerifier(voiceprintStore("fake", storeDir, storeKey, storeKeyFile, db.getIfAvailable()));
    }

    @Bean
    public FraudShield fraudShield(@Value("${vozpagos.fraud.enabled:true}") boolean enabled, Clock clock,
                                   AuditLog auditLog) {
        if (!enabled) {
            log.warn("Escudo anti-fraude APAGADO (vozpagos.fraud.enabled=false).");
            return FraudShield.DISABLED;
        }
        return new FraudShield(clock, auditLog, FraudShield.Policy.defaults());
    }

    @Bean
    public SecondFactor secondFactor() {
        return new UnavailableSecondFactor();
    }

    @Bean
    public SpeechTranscriber speechTranscriber() {
        return SpeechTranscriber.NONE;
    }

    @Bean
    public ConfirmationService confirmationService(PaymentGateway gateway, SpeakerVerifier verifier,
                                                   SecondFactor secondFactor, SpeechTranscriber transcriber,
                                                   AuditLog auditLog, Settings settings, Clock clock,
            @Value("${vozpagos.lockout.file:data/agenda/bloqueos.json}") String lockoutFile, ObjectProvider<Db> db) {
        return new ConfirmationService(gateway, verifier, secondFactor, transcriber, auditLog, settings, clock,
                lockoutFile.isBlank() ? null : Path.of(lockoutFile), db.getIfAvailable());
    }

    /** Intérpretes de frases en el orden de vozpagos.ai.mode (por ejemplo «groq,claude»). */
    @Bean
    public List<IntentInterpreter> intentInterpreters(
            @Value("${vozpagos.ai.mode:reglas}") String mode,
            @Value("${vozpagos.ai.model:claude-opus-5-5}") String claudeModel,
            @Value("${vozpagos.ai.effort:low}") String effort,
            @Value("${vozpagos.ai.groq.model:openai/gpt-oss-120b}") String groqModel,
            @Value("${GROQ_API_KEY:}") String groqKey,
            @Value("${vozpagos.ai.timeout-seconds:10}") long timeoutSeconds) {
        List<IntentInterpreter> chain = new ArrayList<>();
        for (String raw : mode.split(",")) {
            String kind = raw.strip().toLowerCase();
            switch (kind) {
                case "reglas", "" -> {
                    // las reglas siempre van al final
                }
                case "groq" -> {
                    if (groqKey.isBlank()) {
                        log.warn("Groq está en vozpagos.ai.mode pero falta la variable GROQ_API_KEY; lo omito.");
                    } else {
                        log.info("Intérprete de frases: Groq ({}).", groqModel);
                        chain.add(new GroqIntentInterpreter(groqKey, groqModel, Duration.ofSeconds(timeoutSeconds)));
                    }
                }
                case "claude" -> {
                    IntentInterpreter claude = claude(claudeModel, effort, timeoutSeconds);
                    if (claude != IntentInterpreter.NONE) {
                        chain.add(claude);
                    }
                }
                default -> throw new IllegalStateException(
                        "vozpagos.ai.mode acepta 'groq', 'claude' y 'reglas', separados por comas");
            }
        }
        if (chain.isEmpty()) {
            log.info("Intérprete de frases: solo reglas.");
        }
        return chain;
    }

    private static IntentInterpreter claude(String model, String effort, long timeoutSeconds) {
        try {
            // Credenciales: ANTHROPIC_API_KEY o el perfil de `ant auth login`. Nunca en este archivo.
            AnthropicClient client = AnthropicOkHttpClient.builder()
                    .fromEnv()
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .maxRetries(0)
                    .build();
            log.info("Intérprete de frases: Claude ({}, esfuerzo {}), con las reglas como respaldo.", model, effort);
            return new ClaudeIntentInterpreter(client, model, OutputConfig.Effort.of(effort));
        } catch (RuntimeException e) {
            log.warn("No pude iniciar el cliente de Claude ({}); uso solo reglas.", e.getMessage());
            return IntentInterpreter.NONE;
        }
    }

    /**
     * Agenda de cobros recurrentes, guardada en un archivo para que sobreviva a los reinicios. Con la
     * pasarela de demostración trae uno de ejemplo que toca hoy.
     */
    @Bean
    public mx.vozpagos.payments.RecurringCharges recurringCharges(PaymentGateway gateway, Settings settings,
            Clock clock, @Value("${vozpagos.recurring.file:data/agenda/cobros-recurrentes.json}") String file,
            ObjectProvider<Db> db) {
        var recurring = new mx.vozpagos.payments.RecurringCharges(gateway, clock,
                file.isBlank() ? null : java.nio.file.Path.of(file), db.getIfAvailable());
        // El ejemplo solo se siembra la primera vez: si ya hay agenda guardada, se respeta tal cual.
        if (gateway instanceof InMemoryPaymentGateway && !recurring.restored()) {
            recurring.create(settings.demoAccountId(), 30_000L, "clases de guitarra",
                    mx.vozpagos.payments.RecurringCharges.Frequency.WEEKLY, recurring.today(), null);
        }
        return recurring;
    }

    /**
     * Catálogo de productos y clave de la tienda pública. Con la pasarela de demostración trae tres
     * productos de ejemplo la primera vez.
     */
    @Bean
    public mx.vozpagos.payments.Catalog catalog(PaymentGateway gateway, Settings settings,
            @Value("${vozpagos.catalog.file:data/agenda/catalogo.json}") String file, ObjectProvider<Db> db) {
        var catalog = new mx.vozpagos.payments.Catalog(file.isBlank() ? null : java.nio.file.Path.of(file),
                settings.maxTransferCentavos(), db.getIfAvailable());
        if (gateway instanceof InMemoryPaymentGateway && !catalog.restored()) {
            catalog.add(settings.demoAccountId(), "Café", 3_500L);
            catalog.add(settings.demoAccountId(), "Pan dulce", 1_800L);
            catalog.add(settings.demoAccountId(), "Torta", 6_500L);
        }
        return catalog;
    }

    /** Vendedores del negocio, cada uno con su propio código. */
    @Bean
    public mx.vozpagos.payments.Sellers sellers(
            @Value("${vozpagos.sellers.file:data/agenda/vendedores.json}") String file, ObjectProvider<Db> db) {
        return new mx.vozpagos.payments.Sellers(file.isBlank() ? null : java.nio.file.Path.of(file), db.getIfAvailable());
    }

    /** Tarjeta de sellos para clientes frecuentes. */
    @Bean
    public mx.vozpagos.payments.Loyalty loyalty(Clock clock,
            @Value("${vozpagos.loyalty.file:data/agenda/sellos.json}") String file, ObjectProvider<Db> db) {
        return new mx.vozpagos.payments.Loyalty(file.isBlank() ? null : java.nio.file.Path.of(file), clock, db.getIfAvailable());
    }

    /** Lo que se sabe de cada venta: pedidos por entregar, existencias, vendedor y sellos. */
    @Bean
    public mx.vozpagos.payments.Orders orders(PaymentGateway gateway, Clock clock,
            mx.vozpagos.payments.Catalog catalog, mx.vozpagos.payments.Loyalty loyalty,
            @Value("${vozpagos.orders.file:data/agenda/pedidos.json}") String file, ObjectProvider<Db> db) {
        return new mx.vozpagos.payments.Orders(file.isBlank() ? null : java.nio.file.Path.of(file), clock, gateway,
                catalog, loyalty, db.getIfAvailable());
    }

    /** La libreta de fiado: quién le debe cuánto al negocio. */
    @Bean
    public mx.vozpagos.payments.Tabs tabs(PaymentGateway gateway, Settings settings, Clock clock,
            @Value("${vozpagos.tabs.file:data/agenda/fiado.json}") String file, ObjectProvider<Db> db) {
        return new mx.vozpagos.payments.Tabs(file.isBlank() ? null : java.nio.file.Path.of(file), clock, gateway,
                settings.maxTransferCentavos(), db.getIfAvailable());
    }

    /** Cooperachas: una meta y un link donde cada quien pone lo que quiera. */
    @Bean
    public mx.vozpagos.payments.Pools pools(Settings settings, Clock clock,
            @Value("${vozpagos.pools.file:data/agenda/cooperachas.json}") String file, ObjectProvider<Db> db) {
        return new mx.vozpagos.payments.Pools(file.isBlank() ? null : java.nio.file.Path.of(file), clock,
                settings.maxTransferCentavos(), db.getIfAvailable());
    }

    /** Cuentas divididas que se comparten por link. */
    @Bean
    public mx.vozpagos.payments.Bills bills(Clock clock,
            @Value("${vozpagos.bills.file:data/agenda/cuentas.json}") String file, ObjectProvider<Db> db) {
        return new mx.vozpagos.payments.Bills(file.isBlank() ? null : java.nio.file.Path.of(file), clock, db.getIfAvailable());
    }

    @Bean
    public mx.vozpagos.payments.CashSales cashSales(Clock clock,
            @Value("${vozpagos.cash.file:data/agenda/efectivo.json}") String file, ObjectProvider<Db> db) {
        return new mx.vozpagos.payments.CashSales(file.isBlank() ? null : java.nio.file.Path.of(file), clock, db.getIfAvailable());
    }

    @Bean
    public DialogEngine dialogEngine(PaymentGateway gateway, ConfirmationService confirmations,
                                     Settings settings, List<IntentInterpreter> interpreters,
                                     FraudShield shield, Clock clock,
                                     mx.vozpagos.payments.RecurringCharges recurring,
                                     mx.vozpagos.payments.Catalog catalog,
                                     mx.vozpagos.payments.Tabs tabs, mx.vozpagos.payments.Pools pools,
                                     mx.vozpagos.payments.Orders orders, mx.vozpagos.payments.Sellers sellers,
                                     mx.vozpagos.payments.CashSales cashSales,
                                     @Value("${vozpagos.insights.enabled:true}") boolean insightsEnabled) {
        DialogEngine engine = new DialogEngine(gateway, confirmations, settings, interpreters, shield, clock,
                insightsEnabled ? new mx.vozpagos.dialog.Insights(gateway, clock, settings, recurring) : null,
                recurring);
        engine.setCatalog(catalog);
        var books = new mx.vozpagos.dialog.SideBooks(tabs, pools);
        var shopVoice = new mx.vozpagos.dialog.ShopVoice(catalog, orders, sellers, pools, clock);
        shopVoice.setCash(cashSales);
        books.setShop(shopVoice);
        engine.setCash(cashSales);
        engine.setBooks(books);
        engine.setCartListener((charge, lines) -> orders.record(charge, false, null, null, null, lines));
        return engine;
    }
}
