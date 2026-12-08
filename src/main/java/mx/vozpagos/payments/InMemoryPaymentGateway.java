package mx.vozpagos.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import mx.vozpagos.config.Settings;
import mx.vozpagos.payments.PaymentException.Code;
import mx.vozpagos.storage.DurableFiles;
import mx.vozpagos.text.Money;
import mx.vozpagos.text.TextNormalizer;

/**
 * Pasarela de demostración: cuentas y contactos en memoria. No habla con ningún banco.
 * Todos los métodos están sincronizados para que débito y abono sean atómicos.
 *
 * <p>Con un archivo configurado ({@link #withDemoData(Clock, Settings, Path)}) guarda su libro completo
 * en cada cambio —saldos, contactos, cobros, historial de envíos, lo enviado por día y las llaves de
 * idempotencia— y lo recupera al arrancar. Se guarda todo junto porque un historial sin su saldo, o un
 * cobro pagado sin su abono, dejaría cuentas que no cuadran.
 */
public class InMemoryPaymentGateway implements PaymentGateway {

    private static final ZoneId MEXICO = ZoneId.of("America/Mexico_City");
    private static final Duration CHARGE_TTL = Duration.ofMinutes(5);
    private static final int MAX_CONCEPT_CHARS = 40;

    private final Clock clock;
    private final long maxTransferCentavos;
    private final long dailyLimitCentavos;

    private final Map<String, Long> balances = new HashMap<>();
    private final Map<String, List<Contact>> contactsByOwner = new HashMap<>();
    private final Map<String, IdempotentTransfer> transfersByKey = new HashMap<>();
    private final Map<String, Long> sentByDay = new HashMap<>();
    private final Map<String, Charge> charges = new LinkedHashMap<>();
    private final Map<String, List<TransferReceipt>> historyByOwner = new HashMap<>();
    /** Pagos externos ya anotados: id de la transacción → id del cobro. Evita anotar dos veces el mismo. */
    private final Map<String, String> externalPayments = new LinkedHashMap<>();
    /** Cuentas divididas: id del cobro → entre cuántas personas. */
    private final Map<String, Integer> splits = new HashMap<>();

    private record IdempotentTransfer(TransferRequest request, TransferReceipt receipt) {
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(InMemoryPaymentGateway.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Dónde se guarda el libro (archivo o base de datos), o null para no guardarlo. */
    private LedgerStore store;
    private boolean restored;

    /**
     * Pasarela de demostración que guarda su libro en {@code file}. Si el archivo existe se carga tal
     * cual; si no existe (o no se puede leer) se empieza con los datos de demostración.
     */
    public static InMemoryPaymentGateway withDemoData(Clock clock, Settings settings, Path file) {
        return withStore(clock, settings, file == null ? null : new FileLedgerStore(file));
    }

    /**
     * Lo mismo, guardando el libro en la base de datos. Si las tablas están vacías y {@code legacyFile} existe, el
     * libro de archivo se importa una sola vez.
     */
    public static InMemoryPaymentGateway withDemoData(Clock clock, Settings settings, mx.vozpagos.storage.Db db,
                                                      Path legacyFile) {
        return withStore(clock, settings, db == null ? null : new JdbcLedgerStore(db, legacyFile));
    }

    static InMemoryPaymentGateway withStore(Clock clock, Settings settings, LedgerStore store) {
        if (store != null) {
            JsonNode root = null;
            boolean readable = true;
            try {
                root = store.load().orElse(null);
            } catch (IOException | RuntimeException e) {
                readable = false;
            }
            if (root != null || !readable) {
                InMemoryPaymentGateway saved = new InMemoryPaymentGateway(clock, settings);
                if (readable && saved.apply(root) && saved.balances.containsKey(settings.demoAccountId())) {
                    saved.store = store;
                    saved.restored = true;
                    return saved;
                }
                store.setAside();
            }
        }
        InMemoryPaymentGateway fresh = withDemoData(clock, settings);
        fresh.store = store;
        fresh.save();
        return fresh;
    }

    /** ¿Arrancó con un libro guardado? */
    public boolean restored() {
        return restored;
    }

    private static ObjectNode receiptJson(TransferReceipt r) {
        ObjectNode n = JSON.createObjectNode();
        n.put("transferId", r.transferId());
        n.put("fromAccountId", r.fromAccountId());
        n.put("toContactId", r.toContactId());
        n.put("toDisplayName", r.toDisplayName());
        n.put("amountCentavos", r.amountCentavos());
        n.put("balanceAfterCentavos", r.balanceAfterCentavos());
        n.put("executedAt", r.executedAt().toString());
        return n;
    }

    private static TransferReceipt receiptOf(JsonNode n) {
        return new TransferReceipt(text(n, "transferId"), text(n, "fromAccountId"), text(n, "toContactId"),
                text(n, "toDisplayName"), n.path("amountCentavos").asLong(),
                n.path("balanceAfterCentavos").asLong(), Instant.parse(text(n, "executedAt")));
    }

    private static String text(JsonNode n, String field) {
        if (!n.hasNonNull(field)) {
            throw new IllegalArgumentException("falta " + field);
        }
        return n.get(field).asText();
    }

    /** Guarda el libro completo. Escribe a un temporal y lo renombra, para no dejar un archivo a medias. */
    private void save() {
        if (store == null) {
            return;
        }
        ObjectNode root = JSON.createObjectNode();
        root.put("version", 1);
        ObjectNode bal = root.putObject("balances");
        balances.forEach(bal::put);
        ObjectNode contacts = root.putObject("contacts");
        contactsByOwner.forEach((owner, list) -> {
            ArrayNode arr = contacts.putArray(owner);
            for (Contact c : list) {
                ObjectNode n = arr.addObject();
                n.put("id", c.id());
                n.put("displayName", c.displayName());
                ArrayNode aliases = n.putArray("aliases");
                c.aliases().forEach(aliases::add);
            }
        });
        ArrayNode ch = root.putArray("charges");
        for (Charge c : charges.values()) {
            ObjectNode n = ch.addObject();
            n.put("id", c.id());
            n.put("accountId", c.accountId());
            n.put("amountCentavos", c.amountCentavos());
            n.put("concept", c.concept());
            n.put("status", c.status().name());
            n.put("payload", c.payload());
            n.put("createdAt", c.createdAt().toString());
            n.put("expiresAt", c.expiresAt().toString());
        }
        ObjectNode history = root.putObject("history");
        historyByOwner.forEach((owner, list) -> {
            ArrayNode arr = history.putArray(owner);
            list.forEach(r -> arr.add(receiptJson(r)));
        });
        ObjectNode sent = root.putObject("sentByDay");
        sentByDay.forEach(sent::put);
        ObjectNode sp = root.putObject("splits");
        splits.forEach(sp::put);
        ObjectNode payments = root.putObject("externalPayments");
        externalPayments.forEach(payments::put);
        ArrayNode keys = root.putArray("idempotency");
        transfersByKey.forEach((key, t) -> {
            ObjectNode n = keys.addObject();
            n.put("key", key);
            n.put("fromAccountId", t.request().fromAccountId());
            n.put("toContactId", t.request().toContactId());
            n.put("amountCentavos", t.request().amountCentavos());
            n.set("receipt", receiptJson(t.receipt()));
        });
        try {
            store.save(root);
        } catch (IOException e) {
            // La operación ya quedó en memoria: no se deshace por no poder escribir. El almacén ya anotó la falla
            // para /api/health; aquí solo se deja constancia en el registro.
            log.warn("No se pudo guardar el libro de la pasarela en {}: {}", store.describe(), e.toString());
        }
    }

    private boolean apply(JsonNode root) {
        try {
            root.path("balances").fields().forEachRemaining(e -> {
                if (e.getValue().asLong() < 0) {
                    throw new IllegalArgumentException("saldo negativo");
                }
                balances.put(e.getKey(), e.getValue().asLong());
            });
            root.path("contacts").fields().forEachRemaining(e -> {
                List<Contact> list = new ArrayList<>();
                for (JsonNode n : e.getValue()) {
                    List<String> aliases = new ArrayList<>();
                    n.path("aliases").forEach(a -> aliases.add(a.asText()));
                    list.add(new Contact(text(n, "id"), text(n, "displayName"), aliases));
                }
                contactsByOwner.put(e.getKey(), list);
            });
            balances.keySet().forEach(id -> contactsByOwner.computeIfAbsent(id, k -> new ArrayList<>()));
            for (JsonNode n : root.path("charges")) {
                Charge c = new Charge(text(n, "id"), text(n, "accountId"), n.path("amountCentavos").asLong(),
                        n.path("concept").asText(""), ChargeStatus.valueOf(text(n, "status")), text(n, "payload"),
                        Instant.parse(text(n, "createdAt")), Instant.parse(text(n, "expiresAt")));
                charges.put(c.id(), c);
            }
            root.path("history").fields().forEachRemaining(e -> {
                List<TransferReceipt> list = new ArrayList<>();
                e.getValue().forEach(n -> list.add(receiptOf(n)));
                historyByOwner.put(e.getKey(), list);
            });
            root.path("sentByDay").fields().forEachRemaining(e -> sentByDay.put(e.getKey(), e.getValue().asLong()));
            root.path("splits").fields().forEachRemaining(e -> splits.put(e.getKey(), e.getValue().asInt()));
            root.path("externalPayments").fields()
                    .forEachRemaining(e -> externalPayments.put(e.getKey(), e.getValue().asText()));
            for (JsonNode n : root.path("idempotency")) {
                String key = text(n, "key");
                transfersByKey.put(key, new IdempotentTransfer(new TransferRequest(text(n, "fromAccountId"),
                        text(n, "toContactId"), n.path("amountCentavos").asLong(), key), receiptOf(n.path("receipt"))));
            }
            return !balances.isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public InMemoryPaymentGateway(Clock clock, Settings settings) {
        this.clock = clock;
        this.maxTransferCentavos = settings.maxTransferCentavos();
        this.dailyLimitCentavos = settings.dailyLimitCentavos();
    }

    /** Crea la pasarela con la cuenta de demostración y sus contactos. */
    public static InMemoryPaymentGateway withDemoData(Clock clock, Settings settings) {
        InMemoryPaymentGateway gateway = new InMemoryPaymentGateway(clock, settings);
        String owner = settings.demoAccountId();
        gateway.addAccount(owner, 1_250_000L); // $12,500.00
        gateway.addContact(owner, new Contact("acc-juan-perez", "Juan Pérez", List.of()), 150_000L);
        gateway.addContact(owner, new Contact("acc-juan-garcia", "Juan García", List.of()), 80_000L);
        gateway.addContact(owner, new Contact("acc-maria-hernandez", "María Hernández", List.of("mamá")), 320_000L);
        gateway.addContact(owner, new Contact("acc-luis-ramirez", "Luis Ramírez", List.of()), 45_000L);
        gateway.addContact(owner, new Contact("acc-tienda-don-pepe", "Tienda Don Pepe", List.of("la tienda")), 0L);
        // Historial de ejemplo, para frases como «pásale lo mismo que la otra vez a mi mamá».
        Instant now = clock.instant();
        gateway.addPastTransfer(owner, "acc-juan-perez", 25_000L, now.minus(Duration.ofDays(9)));
        // Tres semanas seguidas el mismo envío: de aquí sale el aviso «cada semana le envías… y hoy toca».
        gateway.addPastTransfer(owner, "acc-maria-hernandez", 50_000L, now.minus(Duration.ofDays(21)));
        gateway.addPastTransfer(owner, "acc-maria-hernandez", 50_000L, now.minus(Duration.ofDays(14)));
        gateway.addPastTransfer(owner, "acc-maria-hernandez", 50_000L, now.minus(Duration.ofDays(7)));
        return gateway;
    }

    public synchronized void addAccount(String accountId, long balanceCentavos) {
        if (accountId == null || accountId.isBlank() || balanceCentavos < 0) {
            throw new IllegalArgumentException("Cuenta inválida");
        }
        balances.put(accountId, balanceCentavos);
        contactsByOwner.computeIfAbsent(accountId, k -> new ArrayList<>());
        save();
    }

    /** Agrega un contacto al dueño y, si no existe, crea la cuenta destino con el saldo indicado. */
    public synchronized void addContact(String ownerAccountId, Contact contact, long contactBalanceCentavos) {
        requireAccount(ownerAccountId);
        balances.putIfAbsent(contact.id(), contactBalanceCentavos);
        contactsByOwner.get(ownerAccountId).add(contact);
        save();
    }

    /** Registra un envío pasado en el historial, sin mover saldos (solo datos de demostración). */
    public synchronized void addPastTransfer(String ownerAccountId, String contactId, long amountCentavos,
                                             Instant when) {
        requireAccount(ownerAccountId);
        Contact contact = contactsByOwner.get(ownerAccountId).stream().filter(c -> c.id().equals(contactId))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Contacto desconocido"));
        historyByOwner.computeIfAbsent(ownerAccountId, k -> new ArrayList<>()).add(new TransferReceipt(
                UUID.randomUUID().toString(), ownerAccountId, contact.id(), contact.displayName(), amountCentavos,
                balances.get(ownerAccountId), when));
        save();
    }

    @Override
    public synchronized List<Contact> contacts(String accountId) {
        requireAccount(accountId);
        return List.copyOf(contactsByOwner.getOrDefault(accountId, List.of()));
    }

    @Override
    public synchronized List<TransferReceipt> recentTransfers(String accountId, int limit) {
        requireAccount(accountId);
        List<TransferReceipt> all = new ArrayList<>(historyByOwner.getOrDefault(accountId, List.of()));
        all.sort(Comparator.comparing(TransferReceipt::executedAt).reversed());
        return List.copyOf(all.subList(0, Math.min(Math.max(limit, 0), all.size())));
    }

    @Override
    public synchronized long balanceCentavos(String accountId) {
        requireAccount(accountId);
        return balances.get(accountId);
    }

    @Override
    public synchronized List<Contact> findContacts(String accountId, String query) {
        requireAccount(accountId);
        String q = TextNormalizer.normalize(query);
        if (q.isEmpty()) {
            return List.of();
        }
        List<Contact> all = contactsByOwner.getOrDefault(accountId, List.of());
        List<Contact> exact = new ArrayList<>();
        for (Contact c : all) {
            if (namesOf(c).contains(q)) {
                exact.add(c);
            }
        }
        if (exact.size() == 1) {
            return List.copyOf(exact);
        }
        List<String> queryTokens = TextNormalizer.tokens(q);
        List<Contact> partial = new ArrayList<>();
        for (Contact c : all) {
            Set<String> words = new HashSet<>();
            for (String name : namesOf(c)) {
                words.addAll(TextNormalizer.tokens(name));
            }
            if (words.containsAll(queryTokens)) {
                partial.add(c);
            }
        }
        return List.copyOf(partial);
    }

    private static List<String> namesOf(Contact c) {
        List<String> names = new ArrayList<>();
        names.add(TextNormalizer.normalize(c.displayName()));
        for (String alias : c.aliases()) {
            names.add(TextNormalizer.normalize(alias));
        }
        return names;
    }

    @Override
    public synchronized TransferReceipt transfer(TransferRequest request) {
        if (request == null || isBlank(request.fromAccountId()) || isBlank(request.toContactId())
                || isBlank(request.idempotencyKey())) {
            throw new PaymentException(Code.INVALID_REQUEST, "La solicitud de transferencia está incompleta.");
        }
        IdempotentTransfer previous = transfersByKey.get(request.idempotencyKey());
        if (previous != null) {
            if (previous.request().equals(request)) {
                return previous.receipt();
            }
            throw new PaymentException(Code.IDEMPOTENCY_CONFLICT,
                    "La llave de idempotencia ya se usó con otra operación.");
        }
        long amount = request.amountCentavos();
        if (amount <= 0) {
            throw new PaymentException(Code.INVALID_AMOUNT, "El monto debe ser mayor a cero.");
        }
        if (amount > maxTransferCentavos) {
            throw new PaymentException(Code.LIMIT_EXCEEDED,
                    "El monto supera el máximo por envío de " + Money.spoken(maxTransferCentavos) + ".");
        }
        String from = request.fromAccountId();
        requireAccount(from);
        Contact recipient = null;
        for (Contact c : contactsByOwner.getOrDefault(from, List.of())) {
            if (c.id().equals(request.toContactId())) {
                recipient = c;
                break;
            }
        }
        if (recipient == null || !balances.containsKey(recipient.id())) {
            throw new PaymentException(Code.UNKNOWN_CONTACT, "El destinatario no está en tus contactos.");
        }
        if (recipient.id().equals(from)) {
            throw new PaymentException(Code.INVALID_REQUEST, "No puedes transferirte a tu misma cuenta.");
        }
        long balance = balances.get(from);
        if (balance < amount) {
            throw new PaymentException(Code.INSUFFICIENT_FUNDS, "Saldo insuficiente.");
        }
        String dayKey = from + "|" + LocalDate.now(clock.withZone(MEXICO));
        long sentToday = sentByDay.getOrDefault(dayKey, 0L);
        if (sentToday + amount > dailyLimitCentavos) {
            throw new PaymentException(Code.LIMIT_EXCEEDED,
                    "Con este envío superarías tu límite diario de " + Money.spoken(dailyLimitCentavos) + ".");
        }

        long newBalance = balance - amount;
        balances.put(from, newBalance);
        balances.put(recipient.id(), Math.addExact(balances.get(recipient.id()), amount));
        sentByDay.put(dayKey, sentToday + amount);

        TransferReceipt receipt = new TransferReceipt(UUID.randomUUID().toString(), from, recipient.id(),
                recipient.displayName(), amount, newBalance, clock.instant());
        transfersByKey.put(request.idempotencyKey(), new IdempotentTransfer(request, receipt));
        historyByOwner.computeIfAbsent(from, k -> new ArrayList<>()).add(receipt);
        save();
        return receipt;
    }

    @Override
    public synchronized long remainingDailyCentavos(String accountId) {
        String dayKey = accountId + "|" + LocalDate.now(clock.withZone(MEXICO));
        return Math.max(0, dailyLimitCentavos - sentByDay.getOrDefault(dayKey, 0L));
    }

    @Override
    public synchronized Charge createCharge(String accountId, long amountCentavos, String concept) {
        checkCharge(accountId, amountCentavos);
        String cleanConcept = cleanConcept(concept);
        String id = UUID.randomUUID().toString();
        Instant now = clock.instant();
        // Texto de demostración. El mensaje de cobro real de CoDi sale de la API de Pey; ver PeyGateway.
        String payload = "DEMO-NO-ES-CODI|" + id + "|" + amountCentavos + "|" + cleanConcept;
        Charge charge = new Charge(id, accountId, amountCentavos, cleanConcept, ChargeStatus.PENDING, payload,
                now, now.plus(CHARGE_TTL));
        charges.put(id, charge);
        save();
        return charge;
    }

    /** Demostración del cobro por celular: no se envía ninguna notificación. */
    @Override
    public synchronized Charge createPushCharge(String accountId, long amountCentavos, String concept,
                                                String phone) {
        checkCharge(accountId, amountCentavos);
        requirePhone(phone);
        Instant now = clock.instant();
        Charge charge = new Charge(UUID.randomUUID().toString(), accountId, amountCentavos, cleanConcept(concept),
                ChargeStatus.PENDING, Charge.pushPayload(phone), now, now.plus(CHARGE_TTL));
        charges.put(charge.id(), charge);
        save();
        return charge;
    }

    /** Demostración del link de cobro: no existe ninguna página de pago detrás. */
    @Override
    public synchronized Charge createLinkCharge(String accountId, long amountCentavos, String concept) {
        checkCharge(accountId, amountCentavos);
        Instant now = clock.instant();
        Charge charge = new Charge(UUID.randomUUID().toString(), accountId, amountCentavos, cleanConcept(concept),
                ChargeStatus.PENDING, Charge.LINK_PREFIX, now, now.plus(CHARGE_TTL));
        charges.put(charge.id(), charge);
        save();
        return charge;
    }

    public static final int MAX_SPLIT = 20;

    @Override
    public synchronized void registerSplit(String chargeId, int people) {
        Charge charge = charges.get(chargeId);
        if (charge == null || charge.push() || charge.link() || people < 2 || people > MAX_SPLIT) {
            throw new PaymentException(Code.INVALID_REQUEST, "Ese cobro no se puede dividir.");
        }
        splits.put(chargeId, people);
        save();
    }

    @Override
    public synchronized Split split(String chargeId) {
        Integer people = splits.get(chargeId);
        if (people == null) {
            return null;
        }
        // El primer pago deja pagado el cobro; cada pago siguiente se anota como «id-transacción».
        int paid = 0;
        for (Charge c : charges.values()) {
            if (c.status() == ChargeStatus.PAID && (c.id().equals(chargeId) || c.id().startsWith(chargeId + "-"))) {
                paid++;
            }
        }
        return new Split(people, paid);
    }

    /** Valida cuenta y monto de un cobro con las mismas reglas para cualquier pasarela. */
    public synchronized void checkCharge(String accountId, long amountCentavos) {
        requireAccount(accountId);
        if (amountCentavos <= 0) {
            throw new PaymentException(Code.INVALID_AMOUNT, "El monto a cobrar debe ser mayor a cero.");
        }
        if (amountCentavos > maxTransferCentavos) {
            throw new PaymentException(Code.LIMIT_EXCEEDED,
                    "El monto supera el máximo por cobro de " + Money.spoken(maxTransferCentavos) + ".");
        }
    }

    public static void requirePhone(String phone) {
        if (phone == null || !phone.matches("[0-9]{10}")) {
            throw new PaymentException(Code.INVALID_REQUEST, "El celular debe tener 10 dígitos.");
        }
    }

    /** Concepto apto para el mensaje de cobro: sin caracteres de control y de máximo 40 caracteres. */
    public static String cleanConcept(String concept) {
        String clean = concept == null ? "" : concept.replaceAll("[\\p{Cntrl}|]", " ").trim();
        return clean.length() > MAX_CONCEPT_CHARS ? clean.substring(0, MAX_CONCEPT_CHARS).trim() : clean;
    }

    // ------------------------------------------------------------------ cobros creados fuera (API de Pey)

    /**
     * Anota un cobro que se creó en un proveedor externo, con el id que ese proveedor le dio. El libro lo
     * guarda para que el corte de caja, los avisos y los cobros recurrentes lo vean igual que a los demás.
     */
    public synchronized Charge recordExternalCharge(String accountId, String id, long amountCentavos,
                                                    String concept, String payload, Instant expiresAt) {
        requireAccount(accountId);
        if (isBlank(id) || charges.containsKey(id)) {
            throw new PaymentException(Code.INVALID_REQUEST, "El proveedor devolvió un identificador de cobro "
                    + "que no puedo usar.");
        }
        Charge charge = new Charge(id, accountId, amountCentavos, cleanConcept(concept), ChargeStatus.PENDING,
                payload == null ? "" : payload, clock.instant(), expiresAt);
        charges.put(id, charge);
        save();
        return charge;
    }

    /** Qué pasó al anotar un pago externo. */
    public enum Settlement {
        /** El cobro quedó pagado con este pago. */
        PAID,
        /** Este pago ya estaba anotado: no cambió nada. */
        DUPLICATE,
        /** El cobro ya estaba pagado y este es otro pago del mismo código: se anotó como venta aparte. */
        EXTRA,
        /** No hay ningún cobro con ese id. */
        UNKNOWN
    }

    public record Settled(Settlement result, Charge charge) {
    }

    /**
     * Anota el pago de un cobro externo. Es idempotente por {@code transactionId}. No toca el saldo de
     * demostración: el dinero real llega a la cuenta bancaria, que esta app no ve.
     *
     * <p>Si el aviso llega cuando el cobro ya venció aquí, se marca pagado igual: el dinero ya entró.
     */
    public synchronized Settled settleExternal(String chargeId, String transactionId, long amountCentavos) {
        if (isBlank(transactionId)) {
            return new Settled(Settlement.UNKNOWN, null);
        }
        String known = externalPayments.get(transactionId);
        if (known != null) {
            return new Settled(Settlement.DUPLICATE, charges.get(known));
        }
        Charge charge = chargeId == null ? null : charges.get(chargeId);
        if (charge == null) {
            return new Settled(Settlement.UNKNOWN, null);
        }
        // Un código abierto deja que quien paga escriba el monto: vale lo que de verdad se pagó.
        long amount = amountCentavos > 0 ? amountCentavos : charge.amountCentavos();
        Settlement result = Settlement.PAID;
        String id = chargeId;
        Instant created = charge.createdAt();
        if (charge.status() == ChargeStatus.PAID) {
            result = Settlement.EXTRA;
            id = chargeId + "-" + transactionId;
            created = clock.instant();
        }
        Charge paid = new Charge(id, charge.accountId(), amount, charge.concept(), ChargeStatus.PAID,
                charge.payload(), created, charge.expiresAt());
        charges.put(id, paid);
        externalPayments.put(transactionId, id);
        save();
        return new Settled(result, paid);
    }

    @Override
    public synchronized Charge chargeStatus(String chargeId) {
        Charge charge = chargeId == null ? null : charges.get(chargeId);
        if (charge == null) {
            throw new PaymentException(Code.UNKNOWN_CHARGE, "No encontré ese cobro.");
        }
        if (charge.status() == ChargeStatus.PENDING && !clock.instant().isBefore(charge.expiresAt())) {
            charge = charge.withStatus(ChargeStatus.EXPIRED);
            charges.put(chargeId, charge);
            save();
        }
        return charge;
    }

    @Override
    public synchronized List<Charge> charges(String accountId) {
        requireAccount(accountId);
        List<Charge> mine = new ArrayList<>();
        for (String id : List.copyOf(charges.keySet())) {
            Charge c = chargeStatus(id); // actualiza los vencidos
            if (c.accountId().equals(accountId)) {
                mine.add(c);
            }
        }
        return List.copyOf(mine);
    }

    /** Solo para la demo: simula que el cliente pagó el cobro y abona el dinero a la cuenta. */
    public synchronized Charge simulateChargePaid(String chargeId) {
        Charge charge = chargeStatus(chargeId);
        Split split = split(chargeId);
        if (split != null && charge.status() == ChargeStatus.PAID && split.paid() < split.people()
                && clock.instant().isBefore(charge.expiresAt())) {
            // Cuenta dividida: paga la siguiente persona con el mismo código.
            settleExternal(chargeId, "demo-" + UUID.randomUUID(), charge.amountCentavos());
            balances.put(charge.accountId(),
                    Math.addExact(balances.get(charge.accountId()), charge.amountCentavos()));
            save();
            return charge;
        }
        if (charge.status() != ChargeStatus.PENDING) {
            return charge;
        }
        balances.put(charge.accountId(), Math.addExact(balances.get(charge.accountId()), charge.amountCentavos()));
        Charge paid = charge.withStatus(ChargeStatus.PAID);
        charges.put(chargeId, paid);
        save();
        return paid;
    }

    private void requireAccount(String accountId) {
        if (accountId == null || !balances.containsKey(accountId)) {
            throw new PaymentException(Code.UNKNOWN_ACCOUNT, "No encontré la cuenta.");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
