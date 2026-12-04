package mx.vozpagos.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Clock;
import java.util.Map;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.PaymentGateway;
import mx.vozpagos.payments.PeyGateway;
import mx.vozpagos.payments.ReceivingAccounts;
import mx.vozpagos.security.AuditEvent;
import mx.vozpagos.security.AuditLog;
import mx.vozpagos.security.WebhookSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Recibe los avisos de pago de Pey. Es la única entrada de la app que no viene de la persona, así que no
 * confía en nada: sin firma válida no se lee el contenido, y un aviso repetido no cuenta dos veces.
 */
@RestController
public class PeyWebhookController {

    private static final Logger log = LoggerFactory.getLogger(PeyWebhookController.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_BODY_BYTES = 64 * 1024;

    private final PaymentGateway gateway;
    private final ReceivingAccounts receiving;
    private final AuditLog audit;
    private final Clock clock;
    private final String secret;

    public PeyWebhookController(PaymentGateway gateway, ReceivingAccounts receiving, AuditLog audit, Clock clock,
                                @Value("${PEY_WEBHOOK_SECRET:}") String secret) {
        this.gateway = gateway;
        this.receiving = receiving;
        this.audit = audit;
        this.clock = clock;
        this.secret = secret == null ? "" : secret.strip();
        if (gateway instanceof PeyGateway && this.secret.isEmpty()) {
            log.warn("Falta PEY_WEBHOOK_SECRET: los avisos de pago de Pey se rechazarán. Los cobros solo se "
                    + "darán por pagados consultando a Pey.");
        }
    }

    @PostMapping("/api/webhooks/pey")
    public ResponseEntity<Map<String, Object>> receive(
            @RequestHeader(value = "webhook-id", required = false) String id,
            @RequestHeader(value = "webhook-timestamp", required = false) String timestamp,
            @RequestHeader(value = "webhook-signature", required = false) String signature,
            @RequestBody(required = false) byte[] body) {
        if (!(gateway instanceof PeyGateway pey)) {
            return answer(HttpStatus.NOT_FOUND, "La pasarela de Pey no está activa.");
        }
        if (secret.isEmpty()) {
            return answer(HttpStatus.SERVICE_UNAVAILABLE, "El receptor de avisos no está configurado.");
        }
        if (body == null || body.length == 0 || body.length > MAX_BODY_BYTES) {
            return answer(HttpStatus.BAD_REQUEST, "Aviso vacío o demasiado grande.");
        }
        if (!WebhookSignature.valid(secret, id, timestamp, signature, body, clock.instant())) {
            audit.record(new AuditEvent(clock.instant(), "pey", "PEY_WEBHOOK", null, "REJECTED", "firma inválida"));
            return answer(HttpStatus.UNAUTHORIZED, "Firma inválida.");
        }
        JsonNode event;
        try {
            event = JSON.readTree(body);
        } catch (IOException e) {
            return answer(HttpStatus.BAD_REQUEST, "El aviso no es JSON.");
        }
        if ("bank.account.updated".equals(event.path("type").asText())) {
            // Este aviso trae la CLABE completa: de él solo se usa el identificador de la cuenta.
            boolean ours = "ACTIVE".equals(event.path("codiStatus").asText())
                    && receiving.activated(event.path("bankAccountId").asText(""));
            if (ours) {
                audit.record(new AuditEvent(clock.instant(), "pey", "RECEIVING_ACCOUNT_ACTIVE",
                        event.path("bankAccountId").asText(""), "OK", "origen=webhook"));
            }
            return ResponseEntity.ok(Map.of("ok", true, "applied", ours));
        }
        Charge paid = pey.onWebhook(event);
        if (paid != null) {
            audit.record(new AuditEvent(clock.instant(), paid.accountId(), "CHARGE_PAID", paid.id(), "PAID",
                    "monto=" + paid.amountCentavos() + " origen=webhook"));
        }
        // Siempre 200 con firma válida: un evento que no nos toca no debe reintentarse.
        return ResponseEntity.ok(Map.of("ok", true, "applied", paid != null));
    }

    private static ResponseEntity<Map<String, Object>> answer(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("ok", false, "error", message));
    }
}
