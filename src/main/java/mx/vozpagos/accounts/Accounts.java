package mx.vozpagos.accounts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import mx.vozpagos.storage.Db;
import mx.vozpagos.storage.DurableFiles;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;

/**
 * Cuentas para entrar a la app: nombre, correo y contraseña, y las sesiones abiertas.
 *
 * <p>Es la puerta de la app, no una separación de datos: todas las cuentas ven el mismo negocio (la app sigue
 * teniendo un solo libro, una sola tienda y una sola huella de voz). Quien entra puede cobrar; para enviar
 * dinero sigue haciendo falta la voz registrada.
 *
 * <p>Las contraseñas nunca se guardan: se guarda su derivado PBKDF2-HMAC-SHA256 con sal propia. De las
 * sesiones se guarda el SHA-256 de la ficha, no la ficha: quien lea el archivo no puede entrar con él.
 *
 * <p>Con base de datos ({@link Db}) las cuentas y las sesiones viven en las tablas {@code accounts} y
 * {@code sessions}: cada alta, sesión abierta o cerrada es una escritura transaccional, y el correo es único por
 * restricción de la base, no solo por la revisión del código. La memoria es una copia de lo leído al arrancar. Sin
 * base, se guardan en el archivo JSON de siempre.
 */
public final class Accounts {

    /** Lo que se le puede enseñar a quien ya entró. */
    public record Account(String name, String email) {
    }

    /** Un dato del formulario que no pasa la validación. {@code field} dice cuál, para marcarlo en pantalla. */
    public static final class Invalid extends RuntimeException {
        private final String field;
        private final boolean duplicate;

        Invalid(String field, String message, boolean duplicate) {
            super(message);
            this.field = field;
            this.duplicate = duplicate;
        }

        public String field() {
            return field;
        }

        /** El correo ya tiene cuenta. */
        public boolean duplicate() {
            return duplicate;
        }
    }

    public static final Duration SESSION_TTL = Duration.ofDays(7);
    static final int MAX_ACCOUNTS = 500;
    private static final int MAX_SESSIONS = 2_000;
    private static final int DEFAULT_ITERATIONS = 600_000;
    private static final int KEY_BITS = 256;
    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+$");

    private record Stored(String name, String email, String salt, String hash, int iterations, long createdAt) {
    }

    private record Session(String email, long expires) {
    }

    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Stored> accounts = new LinkedHashMap<>();
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final Path file;
    private final Db db;
    private final Clock clock;
    private final int iterations;
    /** Para gastar el mismo tiempo cuando el correo no existe: no se nota desde fuera cuáles tienen cuenta. */
    private final byte[] decoySalt = new byte[16];

    public Accounts(Path file, Clock clock) {
        this(file, clock, DEFAULT_ITERATIONS, null);
    }

    /** @param db la base de datos, o null para guardar en {@code file} (o solo en memoria si tampoco hay archivo) */
    public Accounts(Path file, Clock clock, Db db) {
        this(file, clock, DEFAULT_ITERATIONS, db);
    }

    /** Para pruebas: menos vueltas de PBKDF2, que con las de verdad cada contraseña tarda décimas de segundo. */
    Accounts(Path file, Clock clock, int iterations) {
        this(file, clock, iterations, null);
    }

    Accounts(Path file, Clock clock, int iterations, Db db) {
        this.file = file;
        this.db = db;
        this.clock = clock;
        this.iterations = iterations;
        random.nextBytes(decoySalt);
        load();
    }

    public synchronized int count() {
        return accounts.size();
    }

    /** La cuenta que abrió el negocio: la primera que se creó. Es la única que decide dónde se recibe. */
    public synchronized Optional<Account> first() {
        return accounts.values().stream().findFirst().map(s -> new Account(s.name(), s.email()));
    }

    // ------------------------------------------------------------------ validación

    /** El nombre como se va a guardar, o {@link Invalid}. */
    public static String cleanName(String name) {
        String clean = name == null ? "" : name.strip().replaceAll("\\s+", " ");
        if (clean.isEmpty()) {
            throw new Invalid("name", "Escribe tu nombre.", false);
        }
        if (clean.length() < 2 || clean.length() > 60) {
            throw new Invalid("name", "El nombre debe tener entre 2 y 60 letras.", false);
        }
        if (clean.chars().anyMatch(Character::isISOControl) || clean.contains("<") || clean.contains(">")) {
            throw new Invalid("name", "El nombre tiene caracteres que no se pueden usar.", false);
        }
        return clean;
    }

    /** El correo en minúsculas, o {@link Invalid}. */
    public static String cleanEmail(String email) {
        String clean = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) {
            throw new Invalid("email", "Escribe tu correo.", false);
        }
        if (clean.length() > 120 || !EMAIL.matcher(clean).matches()) {
            throw new Invalid("email", "Ese correo no parece válido. Revisa que tenga @ y dominio.", false);
        }
        return clean;
    }

    /** Revisa una contraseña nueva: largo, una letra y un número, y que no sea el correo. */
    public static void checkPassword(String password, String email) {
        String p = password == null ? "" : password;
        if (p.isEmpty()) {
            throw new Invalid("password", "Escribe una contraseña.", false);
        }
        if (p.length() < 8) {
            throw new Invalid("password", "La contraseña debe tener al menos 8 caracteres.", false);
        }
        if (p.length() > 72) {
            throw new Invalid("password", "La contraseña no puede pasar de 72 caracteres.", false);
        }
        if (p.chars().noneMatch(Character::isLetter) || p.chars().noneMatch(Character::isDigit)) {
            throw new Invalid("password", "La contraseña debe llevar al menos una letra y un número.", false);
        }
        if (email != null && p.equalsIgnoreCase(email)) {
            throw new Invalid("password", "La contraseña no puede ser tu correo.", false);
        }
    }

    // ------------------------------------------------------------------ cuentas

    /** Crea la cuenta. Lanza {@link Invalid} si un dato no pasa o el correo ya tiene cuenta. */
    public synchronized Account register(String name, String email, String password) {
        String cleanName = cleanName(name);
        String cleanEmail = cleanEmail(email);
        checkPassword(password, cleanEmail);
        if (accounts.containsKey(cleanEmail)) {
            throw new Invalid("email", "Ya hay una cuenta con ese correo. Entra con tu contraseña.", true);
        }
        if (accounts.size() >= MAX_ACCOUNTS) {
            throw new Invalid("email", "Esta demostración ya no admite más cuentas.", false);
        }
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        Stored stored = new Stored(cleanName, cleanEmail, b64(salt), b64(derive(password, salt, iterations)),
                iterations, clock.instant().getEpochSecond());
        accounts.put(cleanEmail, stored);
        try {
            persistAccount(stored);
        } catch (RuntimeException e) {
            accounts.remove(cleanEmail); // que nadie crea que tiene cuenta si no quedó guardada
            throw e;
        }
        return new Account(stored.name(), stored.email());
    }

    /** La cuenta, si el correo existe y la contraseña es la suya. */
    public Optional<Account> authenticate(String email, String password) {
        String key = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
        String given = password == null ? "" : password;
        Stored stored;
        synchronized (this) {
            stored = accounts.get(key);
        }
        if (stored == null || given.length() > 72) {
            derive(given.length() > 72 ? "" : given, decoySalt, iterations);
            return Optional.empty();
        }
        byte[] expected = Base64.getDecoder().decode(stored.hash());
        byte[] actual = derive(given, Base64.getDecoder().decode(stored.salt()), stored.iterations());
        return MessageDigest.isEqual(expected, actual)
                ? Optional.of(new Account(stored.name(), stored.email())) : Optional.empty();
    }

    // ------------------------------------------------------------------ sesiones

    /** Abre una sesión y devuelve su ficha, que solo conoce el navegador (va en una cookie). */
    public synchronized String openSession(Account account) {
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        prune();
        Session session = new Session(account.email(), clock.instant().plus(SESSION_TTL).getEpochSecond());
        sessions.put(fingerprint(token), session);
        persistSession(fingerprint(token), session);
        return token;
    }

    /** De quién es esa ficha, si la sesión sigue abierta. */
    public synchronized Optional<Account> session(String token) {
        if (token == null || token.isBlank() || token.length() > 128) {
            return Optional.empty();
        }
        Session s = sessions.get(fingerprint(token));
        if (s == null || s.expires() <= clock.instant().getEpochSecond()) {
            return Optional.empty();
        }
        Stored stored = accounts.get(s.email());
        return stored == null ? Optional.empty() : Optional.of(new Account(stored.name(), stored.email()));
    }

    public synchronized void closeSession(String token) {
        if (token != null && !token.isBlank() && sessions.remove(fingerprint(token)) != null) {
            forgetSession(fingerprint(token));
        }
    }

    private void prune() {
        long now = clock.instant().getEpochSecond();
        sessions.values().removeIf(s -> s.expires() <= now);
        if (db != null) {
            try {
                db.jdbc().update("DELETE FROM sessions WHERE expires <= ?", now);
            } catch (DataAccessException e) {
                // Se vuelve a intentar en la siguiente sesión que se abra; las vencidas no entran de todos modos.
            }
        }
        var oldest = sessions.keySet().iterator();
        while (sessions.size() >= MAX_SESSIONS && oldest.hasNext()) {
            String id = oldest.next();
            oldest.remove();
            forgetSession(id);
        }
    }

    // ------------------------------------------------------------------ cifrado

    private static byte[] derive(String password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        } finally {
            spec.clearPassword();
        }
    }

    private static String fingerprint(String token) {
        try {
            return b64(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String b64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    // ------------------------------------------------------------------ archivo

    private void load() {
        if (db == null) {
            loadFile();
            return;
        }
        try {
            if (db.isEmpty("accounts") && file != null && Files.isRegularFile(file)) {
                // Primer arranque con base de datos: lo que había en el archivo pasa a las tablas, una sola vez y
                // en una sola transacción. El archivo no se toca: queda como respaldo.
                loadFile();
                importToDb();
                return;
            }
            for (var row : db.jdbc().queryForList(
                    "SELECT email, name, salt, hash, iterations, created_at FROM accounts ORDER BY id")) {
                Stored s = new Stored((String) row.get("name"), (String) row.get("email"), (String) row.get("salt"),
                        (String) row.get("hash"), ((Number) row.get("iterations")).intValue(),
                        ((Number) row.get("created_at")).longValue());
                accounts.put(s.email(), s);
            }
            for (var row : db.jdbc().queryForList("SELECT s.id, a.email, s.expires FROM sessions s "
                    + "JOIN accounts a ON a.id = s.account_id WHERE s.expires > ?", clock.instant().getEpochSecond())) {
                sessions.put((String) row.get("id"), new Session((String) row.get("email"),
                        ((Number) row.get("expires")).longValue()));
            }
        } catch (DataAccessException e) {
            throw new IllegalStateException("No pude leer las cuentas de la base de datos: " + e.getMessage(), e);
        }
    }

    private void importToDb() {
        db.tx(() -> {
            for (Stored a : accounts.values()) {
                insertAccount(a);
            }
            for (var entry : sessions.entrySet()) {
                insertSession(entry.getKey(), entry.getValue());
            }
        });
    }

    private void insertAccount(Stored a) {
        db.jdbc().update("INSERT INTO accounts (email, name, salt, hash, iterations, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                a.email(), a.name(), a.salt(), a.hash(), a.iterations(), a.createdAt());
    }

    private void insertSession(String id, Session s) {
        db.jdbc().update("INSERT INTO sessions (id, account_id, expires) SELECT ?, id, ? FROM accounts WHERE email = ?",
                id, s.expires(), s.email());
    }

    /** El alta de una cuenta: una fila en la base (o el archivo). El correo repetido lo rechaza la base misma. */
    private void persistAccount(Stored stored) {
        if (db == null) {
            save();
            return;
        }
        try {
            insertAccount(stored);
            DurableFiles.storeSaved("accounts");
        } catch (DuplicateKeyException e) {
            throw new Invalid("email", "Ya hay una cuenta con ese correo. Entra con tu contraseña.", true);
        } catch (DataAccessException e) {
            DurableFiles.storeFailed("accounts", e);
            throw new IllegalStateException("No pude guardar las cuentas: " + e.getClass().getSimpleName(), e);
        }
    }

    /** Una sesión que no se pudo guardar sigue sirviendo hasta el siguiente reinicio: no se tira el inicio. */
    private void persistSession(String id, Session s) {
        if (db == null) {
            saveQuietly();
            return;
        }
        try {
            insertSession(id, s);
            DurableFiles.storeSaved("sessions");
        } catch (DataAccessException e) {
            DurableFiles.storeFailed("sessions", e);
        }
    }

    private void forgetSession(String id) {
        if (db == null) {
            saveQuietly();
            return;
        }
        try {
            db.jdbc().update("DELETE FROM sessions WHERE id = ?", id);
            DurableFiles.storeSaved("sessions");
        } catch (DataAccessException e) {
            DurableFiles.storeFailed("sessions", e);
        }
    }

    private void loadFile() {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            JsonNode root = json.readTree(file.toFile());
            for (JsonNode a : root.path("accounts")) {
                Stored s = new Stored(a.path("name").asText(), a.path("email").asText(), a.path("salt").asText(),
                        a.path("hash").asText(), a.path("iterations").asInt(DEFAULT_ITERATIONS),
                        a.path("createdAt").asLong());
                accounts.put(s.email(), s);
            }
            long now = clock.instant().getEpochSecond();
            for (JsonNode s : root.path("sessions")) {
                if (s.path("expires").asLong() > now) {
                    sessions.put(s.path("id").asText(), new Session(s.path("email").asText(),
                            s.path("expires").asLong()));
                }
            }
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("No pude leer las cuentas en " + file + ": " + e.getMessage(), e);
        }
    }

    /** Una sesión que no se pudo guardar sigue sirviendo hasta el siguiente reinicio: no se tira el inicio. */
    private void saveQuietly() {
        try {
            save();
        } catch (RuntimeException e) {
            // DurableFiles ya la anotó: /api/health lo dice.
        }
    }

    private void save() {
        if (file == null) {
            return;
        }
        ObjectNode root = json.createObjectNode();
        ArrayNode list = root.putArray("accounts");
        accounts.values().forEach(a -> list.addObject().put("name", a.name()).put("email", a.email())
                .put("salt", a.salt()).put("hash", a.hash()).put("iterations", a.iterations())
                .put("createdAt", a.createdAt()));
        ArrayNode open = root.putArray("sessions");
        sessions.forEach((id, s) -> open.addObject().put("id", id).put("email", s.email())
                .put("expires", s.expires()));
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            json.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), root);
            DurableFiles.replace(tmp, file);
        } catch (IOException e) {
            DurableFiles.failed(file, e);
            throw new IllegalStateException("No pude guardar las cuentas: " + e.getMessage(), e);
        }
    }
}
