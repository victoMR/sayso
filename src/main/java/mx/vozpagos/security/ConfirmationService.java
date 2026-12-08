package mx.vozpagos.security;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import mx.vozpagos.config.Settings;
import mx.vozpagos.payments.Contact;
import mx.vozpagos.payments.PaymentException;
import mx.vozpagos.payments.PaymentGateway;
import mx.vozpagos.payments.TransferReceipt;
import mx.vozpagos.payments.TransferRequest;
import mx.vozpagos.security.ConfirmationResult.Outcome;
import mx.vozpagos.security.PendingOperation.Status;
import mx.vozpagos.text.SpanishNumbers;
import mx.vozpagos.text.TextNormalizer;
import mx.vozpagos.voice.InvalidAudioException;
import mx.vozpagos.voice.NotEnrolledException;
import mx.vozpagos.voice.SpeakerVerifier;
import mx.vozpagos.voice.VerificationResult;

/**
 * Único lugar desde donde se ejecuta una transferencia.
 *
 * <p>Reglas:
 * <ul>
 *   <li>La transferencia se ejecuta solo si el audio pasa la verificación de voz del titular Y la
 *       transcripción contiene el código de reto generado para esa operación.</li>
 *   <li>La operación vence a los pocos segundos y se cancela al agotar los intentos.</li>
 *   <li>Montos por encima del umbral exigen además un {@link SecondFactor}.</li>
 *   <li>El id de la operación se usa como llave de idempotencia en la pasarela.</li>
 *   <li>Cada intento queda en la bitácora de auditoría, sin audio ni embeddings.</li>
 * </ul>
 */
public class ConfirmationService {

    private static final int CHALLENGE_DIGITS = 4;
    private static final int MAX_STORED_OPERATIONS = 5_000;

    private final PaymentGateway gateway;
    private final SpeakerVerifier verifier;
    private final SecondFactor secondFactor;
    private final SpeechTranscriber transcriber;
    private final AuditLog audit;
    private final Settings settings;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    private final Map<String, PendingOperation> operations = new ConcurrentHashMap<>();
    private final Map<String, String> activeByUser = new ConcurrentHashMap<>();
    private final Map<String, Lockout> lockouts = new ConcurrentHashMap<>();

    private static final class Lockout {
        int consecutiveFailures;
        Instant lockedUntil;
    }

    /** Archivo donde se guardan los intentos fallidos y bloqueos, o null para no guardarlos. */
    private final java.nio.file.Path lockoutFile;
    /** La base de datos (tabla lockouts), o null para guardarlos en {@code lockoutFile}. */
    private final mx.vozpagos.storage.Db db;
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ConfirmationService.class);

    public ConfirmationService(PaymentGateway gateway, SpeakerVerifier verifier, SecondFactor secondFactor,
                               SpeechTranscriber transcriber, AuditLog audit, Settings settings, Clock clock) {
        this(gateway, verifier, secondFactor, transcriber, audit, settings, clock, null);
    }

    /**
     * @param lockoutFile archivo de intentos fallidos y bloqueos: así un reinicio no le regala intentos
     *                    nuevos a quien está probando voces
     */
    public ConfirmationService(PaymentGateway gateway, SpeakerVerifier verifier, SecondFactor secondFactor,
                               SpeechTranscriber transcriber, AuditLog audit, Settings settings, Clock clock,
                               java.nio.file.Path lockoutFile) {
        this(gateway, verifier, secondFactor, transcriber, audit, settings, clock, lockoutFile, null);
    }

    /**
     * @param db si hay base de datos, los bloqueos viven en la tabla {@code lockouts} y {@code lockoutFile} solo
     *           se lee, una vez, para importar lo que había
     */
    public ConfirmationService(PaymentGateway gateway, SpeakerVerifier verifier, SecondFactor secondFactor,
                               SpeechTranscriber transcriber, AuditLog audit, Settings settings, Clock clock,
                               java.nio.file.Path lockoutFile, mx.vozpagos.storage.Db db) {
        this.lockoutFile = lockoutFile;
        this.db = db;
        loadLockouts();
        this.gateway = gateway;
        this.verifier = verifier;
        this.secondFactor = secondFactor;
        this.transcriber = transcriber;
        this.audit = audit;
        this.settings = settings;
        this.clock = clock;
    }

    public boolean isEnrolled(String userId) {
        return verifier.isEnrolled(userId);
    }

    /** ¿Se podría llegar a confirmar este monto? (falso si exige un segundo factor que no existe). */
    public boolean canAuthorize(long amountCentavos) {
        return amountCentavos <= settings.secondFactorThresholdCentavos() || secondFactor.isAvailable();
    }

    /**
     * Crea la operación pendiente con su código de reto. No mueve dinero.
     * Si el usuario ya tenía otra operación pendiente, esa se cancela.
     */
    public synchronized PendingOperation create(String userId, Contact recipient, long amountCentavos) {
        if (userId == null || userId.isBlank() || recipient == null) {
            throw new IllegalArgumentException("Operación incompleta");
        }
        if (amountCentavos <= 0 || amountCentavos > settings.maxTransferCentavos()) {
            throw new IllegalArgumentException("Monto fuera de los límites permitidos");
        }
        String previous = activeByUser.get(userId);
        if (previous != null) {
            cancel(userId, previous);
        }
        if (operations.size() >= MAX_STORED_OPERATIONS) {
            operations.values().removeIf(op -> op.status() != Status.PENDING);
        }
        StringBuilder challenge = new StringBuilder();
        for (int i = 0; i < CHALLENGE_DIGITS; i++) {
            challenge.append(1 + random.nextInt(9)); // 1-9: se evita el cero, que se transcribe peor
        }
        Instant now = clock.instant();
        PendingOperation op = new PendingOperation(UUID.randomUUID().toString(), userId, recipient,
                amountCentavos, challenge.toString(), now, now.plus(settings.confirmationTtl()));
        operations.put(op.id(), op);
        activeByUser.put(userId, op.id());
        audit(op, "TRANSFER_REQUESTED", "PENDING", "monto=" + amountCentavos + " destino=" + recipient.id());
        return op;
    }

    public Optional<PendingOperation> find(String operationId) {
        return operationId == null ? Optional.empty() : Optional.ofNullable(operations.get(operationId));
    }

    /** ¿La operación existe, es de este usuario, sigue pendiente y no ha vencido? */
    public boolean isActive(String userId, String operationId) {
        PendingOperation op = operationId == null ? null : operations.get(operationId);
        if (op == null || !op.userId().equals(userId)) {
            return false;
        }
        synchronized (op) {
            if (op.status() != Status.PENDING) {
                return false;
            }
            if (!clock.instant().isBefore(op.expiresAt())) {
                finish(op, Status.EXPIRED);
                audit(op, "TRANSFER_CONFIRMATION", Outcome.EXPIRED.name(), null);
                return false;
            }
            return true;
        }
    }

    /** Cancela la operación si sigue pendiente. Devuelve true si la canceló. */
    public boolean cancel(String userId, String operationId) {
        PendingOperation op = operationId == null ? null : operations.get(operationId);
        if (op == null || !op.userId().equals(userId)) {
            return false;
        }
        synchronized (op) {
            if (op.status() != Status.PENDING) {
                return false;
            }
            finish(op, Status.CANCELLED);
            audit(op, "TRANSFER_CANCELLED", "CANCELLED", "por el usuario o por una operación nueva");
            return true;
        }
    }

    public int attemptsLeft(PendingOperation op) {
        return Math.max(0, settings.maxAttempts() - op.attempts());
    }

    /**
     * Intenta confirmar la operación con un audio de voz.
     *
     * @param clientTranscript  lo que el cliente dice que se pronunció (ver {@link SpeechTranscriber})
     * @param wavAudio          audio WAV 16 kHz mono de la frase de confirmación
     * @param secondFactorProof prueba del segundo factor, o null
     */
    public ConfirmationResult confirm(String userId, String operationId, String clientTranscript,
                                      byte[] wavAudio, String secondFactorProof) {
        PendingOperation op = operationId == null ? null : operations.get(operationId);
        Instant now = clock.instant();
        if (op == null || userId == null || !op.userId().equals(userId)) {
            audit.record(new AuditEvent(now, userId, "TRANSFER_CONFIRMATION", operationId,
                    Outcome.NOT_FOUND.name(), null));
            return ConfirmationResult.of(Outcome.NOT_FOUND, 0);
        }
        synchronized (op) {
            if (op.status() != Status.PENDING) {
                audit(op, "TRANSFER_CONFIRMATION", Outcome.NOT_PENDING.name(), "estado=" + op.status());
                return ConfirmationResult.of(Outcome.NOT_PENDING, 0);
            }
            if (!now.isBefore(op.expiresAt())) {
                finish(op, Status.EXPIRED);
                audit(op, "TRANSFER_CONFIRMATION", Outcome.EXPIRED.name(), null);
                return ConfirmationResult.of(Outcome.EXPIRED, 0);
            }
            if (isLocked(userId, now)) {
                finish(op, Status.CANCELLED);
                audit(op, "TRANSFER_CONFIRMATION", Outcome.LOCKED.name(), null);
                return ConfirmationResult.of(Outcome.LOCKED, 0);
            }
            op.incrementAttempts();

            String transcript = transcriber.transcribe(wavAudio).orElse(clientTranscript);
            if (!containsChallenge(transcript, op.challenge())) {
                return fail(op, Outcome.CHALLENGE_MISMATCH, null);
            }

            VerificationResult voice;
            try {
                voice = verifier.verify(userId, wavAudio);
            } catch (NotEnrolledException e) {
                finish(op, Status.CANCELLED);
                audit(op, "TRANSFER_CONFIRMATION", Outcome.NOT_ENROLLED.name(), null);
                return ConfirmationResult.of(Outcome.NOT_ENROLLED, 0);
            } catch (InvalidAudioException e) {
                ConfirmationResult failed = fail(op, Outcome.INVALID_AUDIO, null);
                return new ConfirmationResult(failed.outcome(), failed.attemptsLeft(), null, e.getMessage());
            }
            String score = String.format(Locale.ROOT, "puntaje=%.3f umbral=%.3f modo=%s", voice.score(),
                    voice.threshold(), verifier.mode());
            if (!voice.accepted()) {
                registerVoiceFailure(userId, now);
                return fail(op, Outcome.VOICE_MISMATCH, score);
            }
            clearVoiceFailures(userId);

            if (op.amountCentavos() > settings.secondFactorThresholdCentavos()
                    && !secondFactor.verify(userId, op.id(), secondFactorProof)) {
                return fail(op, Outcome.SECOND_FACTOR_REQUIRED, score);
            }

            TransferReceipt receipt;
            try {
                receipt = gateway.transfer(new TransferRequest(userId, op.recipient().id(), op.amountCentavos(),
                        op.id()));
            } catch (PaymentException e) {
                finish(op, Status.FAILED);
                audit(op, "TRANSFER_CONFIRMATION", Outcome.PAYMENT_FAILED.name(), "codigo=" + e.code());
                return new ConfirmationResult(Outcome.PAYMENT_FAILED, 0, null, e.getMessage());
            }
            finish(op, Status.COMPLETED);
            audit(op, "TRANSFER_CONFIRMATION", Outcome.APPROVED.name(),
                    score + " transferencia=" + receipt.transferId());
            return new ConfirmationResult(Outcome.APPROVED, 0, receipt, null);
        }
    }

    private ConfirmationResult fail(PendingOperation op, Outcome outcome, String detail) {
        int left = attemptsLeft(op);
        if (left <= 0) {
            finish(op, Status.CANCELLED);
            audit(op, "TRANSFER_CONFIRMATION", Outcome.TOO_MANY_ATTEMPTS.name(),
                    "ultimo=" + outcome + (detail == null ? "" : " " + detail));
            return ConfirmationResult.of(Outcome.TOO_MANY_ATTEMPTS, 0);
        }
        audit(op, "TRANSFER_CONFIRMATION", outcome.name(), detail);
        return ConfirmationResult.of(outcome, left);
    }

    private void finish(PendingOperation op, Status status) {
        op.setStatus(status);
        activeByUser.remove(op.userId(), op.id());
    }

    /** true si el usuario está bloqueado por fallos de voz: no debe recibir retos nuevos. */
    public boolean isLocked(String userId) {
        return isLocked(userId, clock.instant());
    }

    private boolean isLocked(String userId, Instant now) {
        Lockout lockout = lockouts.get(userId);
        if (lockout == null) {
            return false;
        }
        synchronized (lockout) {
            return lockout.lockedUntil != null && now.isBefore(lockout.lockedUntil);
        }
    }

    private void loadLockouts() {
        if (db != null) {
            loadLockoutsDb();
            return;
        }
        loadLockoutsFile();
    }

    private void loadLockoutsDb() {
        try {
            if (db.isEmpty("lockouts") && lockoutFile != null && java.nio.file.Files.exists(lockoutFile)) {
                loadLockoutsFile();
                saveLockoutsDb();
                return;
            }
            for (var row : db.jdbc().queryForList(
                    "SELECT user_id, consecutive_failures, locked_until_ms FROM lockouts")) {
                Lockout l = new Lockout();
                l.consecutiveFailures = ((Number) row.get("consecutive_failures")).intValue();
                Object until = row.get("locked_until_ms");
                l.lockedUntil = until == null ? null : Instant.ofEpochMilli(((Number) until).longValue());
                lockouts.put((String) row.get("user_id"), l);
            }
        } catch (org.springframework.dao.DataAccessException e) {
            lockouts.clear();
            log.warn("No se pudieron leer los bloqueos de la base; se empieza sin bloqueos. ({})",
                    e.getClass().getSimpleName());
        }
    }

    /** Deja la tabla igual que la memoria en una sola transacción. */
    private void saveLockoutsDb() {
        try {
            db.tx(() -> {
                db.jdbc().update("DELETE FROM lockouts");
                lockouts.forEach((user, l) -> {
                    synchronized (l) {
                        db.jdbc().update("INSERT INTO lockouts (user_id, consecutive_failures, locked_until_ms) VALUES (?, ?, ?)",
                                user.length() > 80 ? user.substring(0, 80) : user, Math.max(0, l.consecutiveFailures),
                                l.lockedUntil == null ? null : l.lockedUntil.toEpochMilli());
                    }
                });
            });
            mx.vozpagos.storage.DurableFiles.storeSaved("lockouts");
        } catch (RuntimeException e) {
            mx.vozpagos.storage.DurableFiles.storeFailed("lockouts", e);
            // El bloqueo sigue valiendo en memoria; solo no sobreviviría a un reinicio.
            log.warn("No se pudieron guardar los bloqueos en la base: {}", e.getClass().getSimpleName());
        }
    }

    private void loadLockoutsFile() {
        if (lockoutFile == null || !java.nio.file.Files.exists(lockoutFile)) {
            return;
        }
        try {
            var root = JSON.readTree(java.nio.file.Files.readString(lockoutFile));
            root.path("lockouts").fields().forEachRemaining(e -> {
                Lockout l = new Lockout();
                l.consecutiveFailures = Math.max(0, e.getValue().path("consecutiveFailures").asInt());
                l.lockedUntil = e.getValue().hasNonNull("lockedUntil")
                        ? Instant.parse(e.getValue().get("lockedUntil").asText()) : null;
                lockouts.put(e.getKey(), l);
            });
        } catch (java.io.IOException | RuntimeException e) {
            lockouts.clear();
            log.warn("No se pudo leer el archivo de bloqueos {}; se empieza sin bloqueos. ({})", lockoutFile,
                    e.getClass().getSimpleName());
        }
    }

    private synchronized void saveLockouts() {
        if (db != null) {
            saveLockoutsDb();
            return;
        }
        if (lockoutFile == null) {
            return;
        }
        var root = JSON.createObjectNode();
        var all = root.putObject("lockouts");
        lockouts.forEach((user, l) -> {
            synchronized (l) {
                var n = all.putObject(user);
                n.put("consecutiveFailures", l.consecutiveFailures);
                n.put("lockedUntil", l.lockedUntil == null ? null : l.lockedUntil.toString());
            }
        });
        try {
            java.nio.file.Path dir = lockoutFile.toAbsolutePath().getParent();
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Path tmp = java.nio.file.Files.createTempFile(dir, "bloqueos", ".tmp");
            java.nio.file.Files.writeString(tmp, JSON.writeValueAsString(root));
            mx.vozpagos.storage.DurableFiles.replace(tmp, lockoutFile);
        } catch (java.io.IOException e) {
            mx.vozpagos.storage.DurableFiles.failed(lockoutFile, e);
            // El bloqueo sigue valiendo en memoria; solo no sobreviviría a un reinicio.
            log.warn("No se pudo guardar el archivo de bloqueos {}: {}", lockoutFile, e.toString());
        }
    }

    private void registerVoiceFailure(String userId, Instant now) {
        try {
            countVoiceFailure(userId, now);
        } finally {
            saveLockouts();
        }
    }

    private void countVoiceFailure(String userId, Instant now) {
        Lockout lockout = lockouts.computeIfAbsent(userId, k -> new Lockout());
        synchronized (lockout) {
            lockout.consecutiveFailures++;
            if (lockout.consecutiveFailures >= settings.lockoutAfterFailures()) {
                lockout.lockedUntil = now.plus(settings.lockoutDuration());
                lockout.consecutiveFailures = 0;
                audit.record(new AuditEvent(now, userId, "VOICE_LOCKOUT", null, "LOCKED",
                        "hasta=" + lockout.lockedUntil));
            }
        }
    }

    private void clearVoiceFailures(String userId) {
        Lockout lockout = lockouts.get(userId);
        if (lockout != null) {
            boolean changed;
            synchronized (lockout) {
                changed = lockout.consecutiveFailures != 0;
                lockout.consecutiveFailures = 0;
            }
            if (changed) {
                saveLockouts();
            }
        }
    }

    private void audit(PendingOperation op, String type, String outcome, String detail) {
        audit.record(new AuditEvent(clock.instant(), op.userId(), type, op.id(), outcome, detail));
    }

    /**
     * ¿La transcripción contiene los dígitos del reto, en orden y seguidos?
     * Acepta "4 7 1 9", "4719" y "cuatro siete uno nueve".
     */
    static boolean containsChallenge(String transcript, String challenge) {
        if (transcript == null || challenge == null || challenge.isEmpty()) {
            return false;
        }
        List<String> tokens = TextNormalizer.tokens(TextNormalizer.normalize(transcript));
        StringBuilder digits = new StringBuilder();
        for (String token : tokens) {
            int word = SpanishNumbers.digitWord(token);
            if (word >= 0) {
                digits.append(word);
                continue;
            }
            boolean hadDigit = false;
            for (int i = 0; i < token.length(); i++) {
                char c = token.charAt(i);
                if (c >= '0' && c <= '9') {
                    digits.append(c);
                    hadDigit = true;
                }
            }
            if (!hadDigit) {
                digits.append(' '); // una palabra cualquiera rompe la secuencia
            }
        }
        return digits.toString().contains(challenge);
    }
}
