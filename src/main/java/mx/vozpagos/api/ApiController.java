package mx.vozpagos.api;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import mx.vozpagos.api.Dtos.ChargeDto;
import mx.vozpagos.api.Dtos.ChargeRequest;
import mx.vozpagos.api.Dtos.EnrollmentResponse;
import mx.vozpagos.api.Dtos.PendingDto;
import mx.vozpagos.api.Dtos.ReplyDto;
import mx.vozpagos.api.Dtos.StatusResponse;
import mx.vozpagos.api.Dtos.UtteranceRequest;
import mx.vozpagos.config.Settings;
import mx.vozpagos.dialog.DialogEngine;
import mx.vozpagos.dialog.DialogReply;
import mx.vozpagos.dialog.DialogSession;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.InMemoryPaymentGateway;
import mx.vozpagos.payments.PaymentException;
import mx.vozpagos.payments.PaymentGateway;
import mx.vozpagos.security.AuditEvent;
import mx.vozpagos.security.AuditLog;
import mx.vozpagos.security.ConfirmationService;
import mx.vozpagos.text.Money;
import mx.vozpagos.voice.SpeakerVerifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * API HTTP. En este prototipo todas las sesiones son del usuario de demostración: NO hay inicio de
 * sesión. En un banco, la identidad viene de la sesión autenticada de la app y el registro de voz
 * exige autenticación fuerte previa.
 */
@RestController
@RequestMapping("/api")
public class ApiController {

    private static final int MAX_ENROLL_SAMPLES = 5;
    private static final int MAX_TRANSCRIPT_CHARS = 300;
    private static final int MAX_AUDIO_BYTES = 1_000_000;

    private final DialogEngine engine;
    private final SessionStore sessions;
    private final PaymentGateway gateway;
    private final SpeakerVerifier verifier;
    private final ConfirmationService confirmations;
    private final AuditLog audit;
    private final Settings settings;
    private final Clock clock;
    private final String gatewayKind;
    private final int minEnrollSamples;
    private final boolean allowEnrollmentOverwrite;
    private final AccessGate access;
    private final mx.vozpagos.payments.ReceivingAccounts receiving;

    public ApiController(DialogEngine engine, SessionStore sessions, PaymentGateway gateway,
                         SpeakerVerifier verifier, ConfirmationService confirmations, AuditLog audit,
                         Settings settings, Clock clock, AccessGate access,
                         mx.vozpagos.payments.ReceivingAccounts receiving,
                         @Value("${vozpagos.gateway:mock}") String gatewayKind,
                         @Value("${vozpagos.voice.min-enroll-samples:3}") int minEnrollSamples,
                         @Value("${vozpagos.enrollment.allow-overwrite:false}") boolean allowEnrollmentOverwrite) {
        this.engine = engine;
        this.sessions = sessions;
        this.gateway = gateway;
        this.verifier = verifier;
        this.confirmations = confirmations;
        this.audit = audit;
        this.settings = settings;
        this.clock = clock;
        this.gatewayKind = gatewayKind;
        this.access = access;
        this.receiving = receiving;
        this.minEnrollSamples = minEnrollSamples;
        this.allowEnrollmentOverwrite = allowEnrollmentOverwrite;
    }

    private String user() {
        return settings.demoAccountId();
    }

    @GetMapping("/status")
    public StatusResponse status(jakarta.servlet.http.HttpServletRequest request) {
        return new StatusResponse(verifier.mode(), gatewayKind, verifier.isEnrolled(user()), minEnrollSamples,
                gateway instanceof InMemoryPaymentGateway, engine.interpreterName(),
                gateway instanceof mx.vozpagos.payments.PeyGateway, access.locked(request),
                // Con cobros reales: si ya hay cuenta donde recibirlos (none, pending, active o error).
                receiving.available() ? receiving.state() : null);
    }

    // ------------------------------------------------------------------ conversación

    @PostMapping("/sessions")
    public ReplyDto startSession() {
        DialogSession session = sessions.create(user());
        audit.record(new AuditEvent(clock.instant(), session.userId(), "SESSION_STARTED", null, "OK", null));
        return toDto(session, engine.start(session));
    }

    @PostMapping("/sessions/{sessionId}/utterances")
    public ReplyDto utterance(@PathVariable String sessionId, @RequestBody UtteranceRequest request) {
        DialogSession session = sessions.require(sessionId);
        String text = request == null ? null : request.text();
        if (text != null && text.length() > DialogEngine.MAX_UTTERANCE_CHARS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "El texto es demasiado largo.");
        }
        DialogReply reply = engine.handle(session, text);
        return toDto(session, reply, session.understoodBy(), reportDto(session.report()));
    }

    /** Avisos que se adelantan: el siguiente aviso sin decir, o 204 si no hay ninguno. */
    @GetMapping("/sessions/{sessionId}/insight")
    public org.springframework.http.ResponseEntity<Dtos.InsightDto> insight(@PathVariable String sessionId) {
        DialogSession session = sessions.require(sessionId);
        return engine.nextInsight(session)
                .map(i -> org.springframework.http.ResponseEntity.ok(Dtos.InsightDto.from(i)))
                .orElseGet(() -> org.springframework.http.ResponseEntity.noContent().build());
    }

    @PostMapping("/sessions/{sessionId}/confirmations")
    public ReplyDto confirm(@PathVariable String sessionId,
                            @RequestParam("operationId") String operationId,
                            @RequestParam(value = "transcript", required = false) String transcript,
                            @RequestParam(value = "secondFactor", required = false) String secondFactor,
                            @RequestParam("audio") MultipartFile audio) {
        DialogSession session = sessions.require(sessionId);
        if (transcript != null && transcript.length() > MAX_TRANSCRIPT_CHARS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "La transcripción es demasiado larga.");
        }
        byte[] wav = readAudio(audio);
        return toDto(session, engine.confirmWithVoice(session, operationId, transcript, wav, secondFactor));
    }

    // ------------------------------------------------------------------ registro de voz

    @PostMapping("/enrollment")
    public EnrollmentResponse enroll(@RequestParam("audio") List<MultipartFile> audio,
                                     @RequestParam(value = "consent", defaultValue = "false") boolean consent) {
        String user = user();
        if (!consent) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Para registrar tu voz necesitamos tu consentimiento expreso.");
        }
        if (verifier.isEnrolled(user) && !allowEnrollmentOverwrite) {
            audit.record(new AuditEvent(clock.instant(), user, "VOICE_ENROLLMENT", null, "REJECTED",
                    "ya existe una huella"));
            throw new ApiException(HttpStatus.CONFLICT, "Ya hay una voz registrada para esta cuenta.");
        }
        if (audio == null || audio.size() < minEnrollSamples || audio.size() > MAX_ENROLL_SAMPLES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Se necesitan entre " + minEnrollSamples + " y "
                    + MAX_ENROLL_SAMPLES + " muestras de voz.");
        }
        List<byte[]> samples = new ArrayList<>();
        for (MultipartFile file : audio) {
            samples.add(readAudio(file));
        }
        verifier.enroll(user, samples);
        audit.record(new AuditEvent(clock.instant(), user, "VOICE_ENROLLMENT", null, "OK",
                "muestras=" + samples.size() + " modo=" + verifier.mode()));
        return new EnrollmentResponse(true, "Listo, registré tu voz. Ya puedes confirmar envíos hablando.");
    }

    @DeleteMapping("/enrollment")
    public EnrollmentResponse deleteEnrollment() {
        if (!allowEnrollmentOverwrite) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "El borrado de la voz desde esta interfaz está deshabilitado.");
        }
        verifier.delete(user());
        audit.record(new AuditEvent(clock.instant(), user(), "VOICE_ENROLLMENT_DELETED", null, "OK", null));
        return new EnrollmentResponse(false, "Borré tu huella de voz.");
    }

    // ------------------------------------------------------------------ cobros (modo terminal)

    @PostMapping("/sessions/{sessionId}/charges")
    public ChargeDto createCharge(@PathVariable String sessionId, @RequestBody ChargeRequest request) {
        DialogSession session = sessions.require(sessionId);
        if (request == null || request.amountCentavos() == null || request.amountCentavos() <= 0
                || request.amountCentavos() > settings.maxTransferCentavos()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "El monto a cobrar debe estar entre $0.01 y "
                    + Money.display(settings.maxTransferCentavos()) + ".");
        }
        Charge charge = gateway.createCharge(session.userId(), request.amountCentavos(), request.concept());
        auditCharge(session.userId(), "CHARGE_CREATED", charge);
        return chargeDto(charge);
    }

    @GetMapping("/sessions/{sessionId}/charges/{chargeId}")
    public ChargeDto chargeStatus(@PathVariable String sessionId, @PathVariable String chargeId) {
        DialogSession session = sessions.require(sessionId);
        return chargeDto(ownCharge(session, chargeId));
    }

    /** El código del cobro como imagen PNG: la que entregó Pey o, si no se tiene, dibujada del texto. */
    @GetMapping(value = "/sessions/{sessionId}/charges/{chargeId}/qr.png",
            produces = org.springframework.http.MediaType.IMAGE_PNG_VALUE)
    public org.springframework.http.ResponseEntity<byte[]> chargeQr(@PathVariable String sessionId,
                                                                   @PathVariable String chargeId) {
        DialogSession session = sessions.require(sessionId);
        Charge charge = ownCharge(session, chargeId);
        if (charge.push() || charge.link() || charge.payload().isBlank()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Este cobro no tiene código.");
        }
        byte[] png = gateway instanceof mx.vozpagos.payments.PeyGateway pey ? pey.qrImage(chargeId) : null;
        if (png == null) {
            png = QrImage.png(charge.payload());
        }
        return org.springframework.http.ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.noStore()).body(png);
    }

    /** Comprobante de un cobro ya pagado, como texto para compartir. No es una factura. */
    @GetMapping("/sessions/{sessionId}/charges/{chargeId}/receipt")
    public Dtos.ReceiptDto receipt(@PathVariable String sessionId, @PathVariable String chargeId) {
        DialogSession session = sessions.require(sessionId);
        Charge charge = ownCharge(session, chargeId);
        Dtos.ReceiptDto receipt = Receipts.of(charge, gateway instanceof InMemoryPaymentGateway, clock);
        audit.record(new AuditEvent(clock.instant(), session.userId(), "RECEIPT_ISSUED", charge.id(), "OK", null));
        return receipt;
    }

    /** Modo mostrador: cuánto se ha vendido hoy y cuántos cobros siguen esperando. Solo lectura. */
    @GetMapping("/sessions/{sessionId}/counter")
    public Dtos.CounterDto counter(@PathVariable String sessionId) {
        DialogSession session = sessions.require(sessionId);
        var sales = mx.vozpagos.payments.DaySales.of(gateway.charges(session.userId()),
                clock.instant().atZone(mx.vozpagos.payments.DaySales.MEXICO).toLocalDate());
        return new Dtos.CounterDto(sales.salesCount(), Money.display(sales.salesCentavos()), sales.pending().size(),
                Money.display(sales.pendingCentavos()));
    }

    /** Solo existe con la pasarela de demostración: simula que el cliente pagó. */
    @PostMapping("/sessions/{sessionId}/charges/{chargeId}/simulate-payment")
    public ChargeDto simulatePayment(@PathVariable String sessionId, @PathVariable String chargeId) {
        DialogSession session = sessions.require(sessionId);
        if (!(gateway instanceof InMemoryPaymentGateway mock)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Solo disponible con la pasarela de demostración.");
        }
        ownCharge(session, chargeId);
        Charge charge = mock.simulateChargePaid(chargeId);
        auditCharge(session.userId(), "CHARGE_PAYMENT_SIMULATED", charge);
        return chargeDto(charge);
    }

    // ------------------------------------------------------------------ utilidades

    private ChargeDto chargeDto(Charge charge) {
        return ChargeDto.from(charge, gateway.split(charge.id()));
    }

    private Charge ownCharge(DialogSession session, String chargeId) {
        Charge charge = gateway.chargeStatus(chargeId);
        if (!charge.accountId().equals(session.userId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No encontré ese cobro.");
        }
        return charge;
    }

    private void auditCharge(String userId, String type, Charge charge) {
        audit.record(new AuditEvent(clock.instant(), userId, type, charge.id(), charge.status().name(),
                "monto=" + charge.amountCentavos()));
    }

    private static byte[] readAudio(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "No se recibió audio.");
        }
        if (file.getSize() > MAX_AUDIO_BYTES) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "El audio es demasiado grande.");
        }
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "No se pudo leer el audio.");
        }
    }

    private java.util.List<Dtos.RecurringDto> recurringDto(DialogSession session) {
        var list = session.recurringList();
        if (list == null) {
            return null;
        }
        java.time.LocalDate today = clock.instant().atZone(mx.vozpagos.payments.DaySales.MEXICO).toLocalDate();
        return list.stream().map(r -> new Dtos.RecurringDto(Money.display(r.amountCentavos()), r.concept(),
                r.frequency().spoken(), DialogEngine.whenText(r, today))).toList();
    }

    private ReplyDto toDto(DialogSession session, DialogReply reply) {
        return toDto(session, reply, null, null);
    }

    private static Dtos.SalesReportDto reportDto(DialogSession.SalesReport r) {
        if (r == null) {
            return null;
        }
        var s = r.sales();
        return new Dtos.SalesReportDto(r.kind(), s.salesCount(), Money.display(s.salesCentavos()),
                s.byConcept().stream().map(c -> new Dtos.ConceptDto(c.concept(), c.count(),
                        Money.display(c.centavos()))).toList(),
                s.pending().size(), Money.display(s.pendingCentavos()),
                s.pending().stream().map(c -> new Dtos.PendingChargeDto(Money.display(c.amountCentavos()),
                        c.concept(), Math.max(0, java.time.Duration.between(c.createdAt(), r.at()).toMinutes())))
                        .toList(),
                s.expiredCount());
    }

    private ReplyDto toDto(DialogSession session, DialogReply reply, String understoodBy,
                           Dtos.SalesReportDto report) {
        PendingDto pending = reply.pending() == null ? null
                : PendingDto.from(reply.pending(), confirmations.attemptsLeft(reply.pending()));
        ChargeDto charge = reply.charge() == null ? null : chargeDto(reply.charge());
        if (reply.charge() != null) {
            auditCharge(session.userId(), "CHARGE_CREATED", reply.charge());
        }
        String outcome = reply.confirmation() == null ? null : reply.confirmation().outcome().name();
        DialogSession.RiskWarning warning = session.riskWarning();
        Dtos.RiskDto risk = warning == null ? null : new Dtos.RiskDto(warning.recipient(),
                Money.display(warning.amountCentavos()), warning.reasons());
        Long balance = null;
        try {
            balance = gateway.balanceCentavos(session.userId());
        } catch (PaymentException e) {
            // Sin saldo disponible (por ejemplo con el stub de CoDi): se omite.
        }
        return new ReplyDto(session.id(), reply.say(), reply.state().name(), pending, charge, outcome, balance,
                balance == null ? null : Money.display(balance), understoodBy, risk, report,
                Dtos.InsightDto.from(session.insight()), recurringDto(session));
    }
}
