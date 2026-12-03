package mx.vozpagos.payments;

import com.fasterxml.jackson.databind.JsonNode;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.vozpagos.payments.InMemoryPaymentGateway.Settled;
import mx.vozpagos.payments.InMemoryPaymentGateway.Settlement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cobros reales con CoDi a través de la API de Pey. Se activa con {@code vozpagos.gateway=pey}.
 *
 * <p>La API de Pey solo sirve para cobrar: no tiene saldo, contactos ni envíos. Por eso esta pasarela
 * genera los cobros en Pey (código QR o notificación al celular) y deja lo demás —saldo, contactos y
 * envíos— en el libro de demostración, que también guarda los cobros para el corte de caja, los avisos y
 * los cobros recurrentes.
 *
 * <p>Un cobro se da por pagado cuando Pey lo avisa: por el webhook firmado ({@link #onWebhook}) o, si no
 * hay URL pública, preguntándole a Pey cada tanto mientras alguien mira el cobro.
 */
public class PeyGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(PeyGateway.class);
    /** Pey exige que un cobro que vence dure al menos 6 minutos. */
    public static final long MIN_TTL_SECONDS = 360;
    private static final int MAX_IMAGES = 50;
    /** Cuántos cobros pendientes se consultan como máximo al listar. */
    private static final int MAX_POLLED = 5;

    private final InMemoryPaymentGateway ledger;
    private final PeyClient client;
    private final Clock clock;
    private final long ttlSeconds;
    private final Duration pollEvery;
    private final String publicUrl;
    private final SecureRandom random = new SecureRandom();

    /** Imagen del código que entregó Pey, por id de cobro. Solo en memoria: sin ella, se dibuja del texto. */
    private final Map<String, byte[]> images = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
            return size() > MAX_IMAGES;
        }
    });
    private final Map<String, Instant> lastPoll = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Instant> eldest) {
            return size() > 500;
        }
    });

    /**
     * @param ttlSeconds cuánto dura un cobro (mínimo 360)
     * @param pollEvery  cada cuánto se le pregunta a Pey por un cobro pendiente; cero para no preguntar
     *                   nunca y depender solo del webhook
     */
    public PeyGateway(InMemoryPaymentGateway ledger, PeyClient client, Clock clock, long ttlSeconds,
                      Duration pollEvery) {
        this(ledger, client, clock, ttlSeconds, pollEvery, "");
    }

    /**
     * @param publicUrl dirección HTTPS pública de la app (a donde regresa quien paga un link), o vacío si
     *                  no hay: sin ella no se pueden generar links de cobro
     */
    public PeyGateway(InMemoryPaymentGateway ledger, PeyClient client, Clock clock, long ttlSeconds,
                      Duration pollEvery, String publicUrl) {
        String url = publicUrl == null ? "" : publicUrl.strip().replaceAll("/+$", "");
        if (!url.isEmpty() && !url.startsWith("https://")) {
            throw new IllegalStateException("vozpagos.public-url debe empezar con https://");
        }
        this.publicUrl = url;
        if (ttlSeconds < MIN_TTL_SECONDS) {
            throw new IllegalStateException("vozpagos.pey.charge-ttl-seconds debe ser al menos " + MIN_TTL_SECONDS);
        }
        this.ledger = ledger;
        this.client = client;
        this.clock = clock;
        this.ttlSeconds = ttlSeconds;
        this.pollEvery = pollEvery;
    }

    // ------------------------------------------------------------------ cobros reales

    @Override
    public Charge createCharge(String accountId, long amountCentavos, String concept) {
        ledger.checkCharge(accountId, amountCentavos);
        String clean = InMemoryPaymentGateway.cleanConcept(concept);
        PeyClient.Qr qr = client.createQr(amountCentavos, clean, ttlSeconds, numRef());
        Charge charge = ledger.recordExternalCharge(accountId, qr.id(), amountCentavos, clean, qr.qrString(),
                clock.instant().plusSeconds(ttlSeconds));
        if (qr.imageBase64() != null) {
            try {
                images.put(charge.id(), Base64.getDecoder().decode(qr.imageBase64()));
            } catch (IllegalArgumentException e) {
                // Imagen ilegible: el código se dibuja a partir de qrString.
            }
        }
        return charge;
    }

    @Override
    public Charge createPushCharge(String accountId, long amountCentavos, String concept, String phone) {
        ledger.checkCharge(accountId, amountCentavos);
        InMemoryPaymentGateway.requirePhone(phone);
        String clean = InMemoryPaymentGateway.cleanConcept(concept);
        PeyClient.Push push = client.createPush(amountCentavos, phone, clean, ttlSeconds, numRef());
        // Del celular solo se guarda la terminación; el número completo se queda en Pey.
        return ledger.recordExternalCharge(accountId, push.transactionId(), amountCentavos, clean,
                Charge.pushPayload(phone), clock.instant().plusSeconds(ttlSeconds));
    }

    /** Un link de pago vive un día: Pey no lo vence, pero el cobro no debe quedarse abierto para siempre. */
    private static final Duration LINK_TTL = Duration.ofHours(24);

    @Override
    public Charge createLinkCharge(String accountId, long amountCentavos, String concept) {
        ledger.checkCharge(accountId, amountCentavos);
        if (publicUrl.isEmpty()) {
            throw new PaymentException(PaymentException.Code.INVALID_REQUEST, "Para generar links de cobro "
                    + "falta configurar la dirección pública de la app (vozpagos.public-url).");
        }
        String reference = "vp-" + Long.toString(random.nextLong() & Long.MAX_VALUE, 36);
        PeyClient.Link link = client.createLink(amountCentavos, publicUrl + "/gracias.html",
                publicUrl + "/gracias.html?regreso=1", reference);
        return ledger.recordExternalCharge(accountId, link.id(), amountCentavos,
                InMemoryPaymentGateway.cleanConcept(concept), Charge.LINK_PREFIX + link.url(),
                clock.instant().plus(LINK_TTL));
    }

    @Override
    public void registerSplit(String chargeId, int people) {
        ledger.registerSplit(chargeId, people);
    }

    @Override
    public Split split(String chargeId) {
        return ledger.split(chargeId);
    }

    @Override
    public Charge chargeStatus(String chargeId) {
        Charge charge = ledger.chargeStatus(chargeId);
        // Una cuenta dividida se sigue consultando después del primer pago, mientras falte alguien.
        Split split = ledger.split(chargeId);
        boolean open = charge.status() == ChargeStatus.PENDING || (split != null
                && charge.status() == ChargeStatus.PAID && split.paid() < split.people()
                && clock.instant().isBefore(charge.expiresAt()));
        // El pago de un link solo se sabe por el webhook.
        if (!open || charge.link() || pollEvery.isZero() || !due(chargeId)) {
            return charge;
        }
        try {
            if (charge.push()) {
                PeyClient.Payment p = client.transaction(chargeId);
                if (p.paid()) {
                    ledger.settleExternal(chargeId, chargeId, p.amountCentavos());
                }
            } else {
                for (PeyClient.Payment p : client.qrPayments(chargeId)) {
                    if (p.paid() && !p.transactionId().isBlank()) {
                        ledger.settleExternal(chargeId, p.transactionId(), p.amountCentavos());
                    }
                }
            }
        } catch (PaymentException e) {
            // La consulta es un respaldo del webhook: si falla, el cobro sigue pendiente y se reintenta.
        }
        return ledger.chargeStatus(chargeId);
    }

    private boolean due(String chargeId) {
        Instant now = clock.instant();
        synchronized (lastPoll) {
            Instant last = lastPoll.get(chargeId);
            if (last != null && Duration.between(last, now).compareTo(pollEvery) < 0) {
                return false;
            }
            lastPoll.put(chargeId, now);
            return true;
        }
    }

    /**
     * Atiende un evento de Pey cuya firma ya se verificó. Devuelve el cobro que quedó pagado, o null si el
     * evento no es un pago, no corresponde a ningún cobro de esta app o ya estaba anotado.
     */
    public Charge onWebhook(JsonNode event) {
        String type = event.path("type").asText("");
        String transactionId = event.path("transactionId").asText("");
        String chargeId;
        if ("codi.qr.payment_received".equals(type)) {
            chargeId = event.path("codiQrId").asText("");
        } else if ("codi.pn.payment_received".equals(type)) {
            chargeId = transactionId; // la notificación se identifica por su transacción
        } else if ("payment_link.status_updated".equals(type)) {
            if (!"PAID".equals(event.path("status").asText())) {
                return null; // PROCESSING o PARTIAL: todavía no está pagado
            }
            chargeId = event.path("paymentLinkId").asText("");
            Settled linkPaid = ledger.settleExternal(chargeId, "link-" + chargeId, 0L);
            return linkPaid.result() == Settlement.PAID ? linkPaid.charge() : null;
        } else {
            return null;
        }
        Settled settled = ledger.settleExternal(chargeId, transactionId, PeyClient.centavos(event.get("amount")));
        if (settled.result() == Settlement.UNKNOWN) {
            log.warn("Pey avisó de un pago ({}) que no corresponde a ningún cobro de esta app.", type);
            return null;
        }
        return settled.result() == Settlement.DUPLICATE ? null : settled.charge();
    }

    /** Imagen PNG del código tal como la entregó Pey, o null si ya no se tiene. */
    public byte[] qrImage(String chargeId) {
        return images.get(chargeId);
    }

    /** Referencia numérica del cobro: de 1 a 7 dígitos. */
    private String numRef() {
        return Integer.toString(1 + random.nextInt(9_999_999));
    }

    // ------------------------------------------------------------------ lo que la API de Pey no tiene

    @Override
    public long balanceCentavos(String accountId) {
        return ledger.balanceCentavos(accountId);
    }

    @Override
    public List<Contact> findContacts(String accountId, String query) {
        return ledger.findContacts(accountId, query);
    }

    @Override
    public TransferReceipt transfer(TransferRequest request) {
        return ledger.transfer(request);
    }

    @Override
    public long remainingDailyCentavos(String accountId) {
        return ledger.remainingDailyCentavos(accountId);
    }

    @Override
    public List<Contact> contacts(String accountId) {
        return ledger.contacts(accountId);
    }

    @Override
    public boolean payLinks() {
        return !publicUrl.isEmpty();
    }

    @Override
    public List<Charge> charges(String accountId) {
        // Sin webhook, alguien tiene que preguntar: al listar (corte de caja, avisos, modo mostrador) se
        // consultan en Pey los cobros pendientes más recientes, con la misma pausa entre consultas.
        if (!pollEvery.isZero()) {
            List<Charge> all = ledger.charges(accountId);
            int asked = 0;
            for (int i = all.size() - 1; i >= 0 && asked < MAX_POLLED; i--) {
                if (all.get(i).status() == ChargeStatus.PENDING && !all.get(i).link()) {
                    chargeStatus(all.get(i).id());
                    asked++;
                }
            }
        }
        return ledger.charges(accountId);
    }

    @Override
    public List<TransferReceipt> recentTransfers(String accountId, int limit) {
        return ledger.recentTransfers(accountId, limit);
    }
}
