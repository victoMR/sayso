package mx.vozpagos.api;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import mx.vozpagos.api.Dtos.ChargeDto;
import mx.vozpagos.config.Settings;
import mx.vozpagos.dialog.DialogSession;
import mx.vozpagos.payments.BillSplit;
import mx.vozpagos.payments.Bills;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.ChargeStatus;
import mx.vozpagos.payments.InMemoryPaymentGateway;
import mx.vozpagos.payments.PaymentException;
import mx.vozpagos.payments.PaymentGateway;
import mx.vozpagos.security.AuditEvent;
import mx.vozpagos.security.AuditLog;
import mx.vozpagos.text.Money;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Cuenta por link. Quien pagó (o va a cobrar) arma la cuenta con propina y una parte por persona, y la
 * comparte con un solo link. Cada quien abre el link, toca su nombre y paga su parte; todos ven quién
 * falta.
 *
 * <p>La página pública no pide el código de acceso. Con el link de una cuenta solo se puede ver esa
 * cuenta y generar el cobro de una de sus partes, por el monto que fijó quien la armó.
 */
@RestController
@RequestMapping("/api")
public class BillController {

    private static final int MAX_CONCEPT = 40;

    public record BillRequest(Long billCentavos, Integer tipPercent, Integer people, Boolean includesMe,
                              String concept, List<Long> shares, List<String> names) {
        public BillRequest {
            concept = Text.clean(concept, Text.SHORT);
            names = Text.clean(names, Text.SHORT);
            if (shares != null && shares.size() > 100) {
                throw new IllegalArgumentException("Demasiadas partes.");
            }
        }
    }

    public record PartDto(int index, String name, long amountCentavos, String amountDisplay, boolean paid) {
    }

    /** @param url link que se comparte; {@code reachable} es false si solo abre en este equipo */
    public record BillDto(String token, String url, boolean reachable, String concept, String totalDisplay,
                          String tipDisplay, String mineDisplay, int paidCount, List<PartDto> parts, boolean demo) {
    }

    public record PayRequest(String mode) {
    }

    /** El cobro de una parte, como lo ve quien la paga. */
    public record PaymentDto(String name, String amountDisplay, String status, String expiresAt, String payUrl,
                             boolean code, boolean demo) {
    }

    private final SessionStore sessions;
    private final PaymentGateway gateway;
    private final Bills bills;
    private final Settings settings;
    private final AuditLog audit;
    private final Clock clock;
    private final PublicSide side;

    public BillController(SessionStore sessions, PaymentGateway gateway, Bills bills, Settings settings,
                          AuditLog audit, Clock clock, PublicSide side) {
        this.sessions = sessions;
        this.gateway = gateway;
        this.bills = bills;
        this.settings = settings;
        this.audit = audit;
        this.clock = clock;
        this.side = side;
    }

    private boolean demo() {
        return gateway instanceof InMemoryPaymentGateway;
    }

    // ------------------------------------------------------------------ estado de cada parte

    private Charge charge(String chargeId) {
        try {
            return gateway.chargeStatus(chargeId);
        } catch (PaymentException e) {
            return null; // un cobro que la pasarela ya no conoce no cuenta como pagado
        }
    }

    /** Una parte está pagada cuando la pasarela dice que alguno de sus cobros se pagó. */
    private boolean paid(Bills.Part part) {
        return part.chargeIds().stream().map(this::charge)
                .anyMatch(c -> c != null && c.status() == ChargeStatus.PAID);
    }

    /** El cobro pagado de la parte o, si no hay, el más reciente; null si no se ha generado ninguno. */
    private Charge latest(Bills.Part part) {
        Charge last = null;
        for (String id : part.chargeIds()) {
            Charge c = charge(id);
            if (c != null && c.status() == ChargeStatus.PAID) {
                return c;
            }
            last = c != null ? c : last;
        }
        return last;
    }

    private BillDto dto(Bills.Bill bill) {
        List<PartDto> parts = new ArrayList<>();
        int paidCount = 0;
        for (int i = 0; i < bill.parts().size(); i++) {
            Bills.Part p = bill.parts().get(i);
            boolean paid = paid(p);
            paidCount += paid ? 1 : 0;
            parts.add(new PartDto(i, p.name(), p.amountCentavos(), Money.display(p.amountCentavos()), paid));
        }
        String url = side.base() + "/cuenta.html?c=" + bill.token();
        return new BillDto(bill.token(), url, PublicSide.reachable(url), bill.concept(),
                Money.display(bill.totalCentavos()), Money.display(bill.tipCentavos()),
                Money.display(bill.mineCentavos()), paidCount, parts, demo());
    }

    /**
     * El cobro vigente de una parte: reutiliza el pendiente si sirve y, si no, genera uno. Un código QR
     * dura minutos y se genera cuando la persona ya va a pagar; un link de pago dura un día.
     */
    private Charge chargeFor(Bills.Bill bill, int index, boolean link) {
        if (index < 0 || index >= bill.parts().size()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Esa parte de la cuenta no existe.");
        }
        Bills.Part part = bill.parts().get(index);
        Charge current = latest(part);
        if (current != null && (current.status() == ChargeStatus.PAID
                || (current.status() == ChargeStatus.PENDING && current.link() == link))) {
            return current;
        }
        String concept = bill.concept().isBlank() ? "cuenta" : bill.concept();
        if (concept.length() + 3 + part.name().length() <= MAX_CONCEPT) {
            concept = concept + " · " + part.name(); // así el aviso dice quién pagó
        }
        Charge created = link ? gateway.createLinkCharge(bill.accountId(), part.amountCentavos(), concept)
                : gateway.createCharge(bill.accountId(), part.amountCentavos(), concept);
        bills.attach(bill.token(), index, created.id());
        audit.record(new AuditEvent(clock.instant(), bill.accountId(), "CHARGE_CREATED", created.id(), "OK",
                "cuenta por link, parte " + (index + 1) + " monto=" + created.amountCentavos()));
        return created;
    }

    // ------------------------------------------------------------------ quien arma la cuenta

    @PostMapping("/sessions/{sessionId}/bills")
    public BillDto create(@PathVariable String sessionId, @RequestBody BillRequest request) {
        DialogSession session = sessions.require(sessionId);
        if (request == null || request.billCentavos() == null || request.people() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Faltan el total de la cuenta y cuántas personas son.");
        }
        long amount = request.billCentavos();
        int tip = request.tipPercent() == null ? 0 : request.tipPercent();
        boolean mine = Boolean.TRUE.equals(request.includesMe());
        if (amount > settings.maxTransferCentavos()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "La cuenta pasa del monto máximo por cobro.");
        }
        List<Long> shares = request.shares() == null || request.shares().isEmpty()
                ? BillSplit.equalShares(amount, tip, request.people(), mine) : request.shares();
        BillSplit.Plan plan = BillSplit.plan(amount, tip, request.people(), mine, shares);
        String concept = request.concept() == null ? ""
                : request.concept().replaceAll("[\\p{Cntrl}<>]", " ").replaceAll("\\s+", " ").strip();
        if (concept.length() > MAX_CONCEPT) {
            concept = concept.substring(0, MAX_CONCEPT);
        }
        Bills.Bill bill = bills.create(session.userId(), concept, plan, shares, request.names());
        audit.record(new AuditEvent(clock.instant(), session.userId(), "BILL_CREATED", bill.token().substring(0, 6),
                "OK", "total=" + plan.totalCentavos() + " partes=" + shares.size()));
        return dto(bill);
    }

    private Bills.Bill own(DialogSession session, String token) {
        Bills.Bill bill = bills.find(token);
        if (bill == null || !bill.accountId().equals(session.userId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No encontré esa cuenta.");
        }
        return bill;
    }

    @GetMapping("/sessions/{sessionId}/bills/{token}")
    public BillDto status(@PathVariable String sessionId, @PathVariable String token) {
        return dto(own(sessions.require(sessionId), token));
    }

    /** «Cobrar aquí»: el código de una parte, para quien paga escaneando la pantalla de quien cobra. */
    @PostMapping("/sessions/{sessionId}/bills/{token}/parts/{index}/charge")
    public ChargeDto chargePart(@PathVariable String sessionId, @PathVariable String token,
                                @PathVariable int index) {
        return ChargeDto.from(chargeFor(own(sessions.require(sessionId), token), index, false), null);
    }

    /** El link de la cuenta como código QR: en la mesa, todos escanean el mismo. */
    @GetMapping(value = "/sessions/{sessionId}/bills/{token}/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> billQr(@PathVariable String sessionId, @PathVariable String token) {
        Bills.Bill bill = own(sessions.require(sessionId), token);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(QrImage.png(side.base() + "/cuenta.html?c=" + bill.token()));
    }

    // ------------------------------------------------------------------ quien paga su parte (público)

    private Bills.Bill shared(String token) {
        Bills.Bill bill = bills.find(token);
        if (bill == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Esta cuenta no existe o su link ya caducó.");
        }
        return bill;
    }

    private PaymentDto payment(Bills.Bill bill, int index, Charge c) {
        return new PaymentDto(bill.parts().get(index).name(), Money.display(c.amountCentavos()), c.status().name(),
                c.expiresAt().toString(), c.link() ? c.linkUrl() : null, !c.link() && !c.payload().isBlank(), demo());
    }

    @GetMapping("/bill/{token}")
    public BillDto shared(@PathVariable String token, HttpServletRequest http) {
        return dto(shared(token));
    }

    /** Genera (o recupera) el cobro de una parte. El monto lo fijó quien armó la cuenta. */
    @PostMapping("/bill/{token}/parts/{index}/pay")
    public PaymentDto pay(@PathVariable String token, @PathVariable int index,
                          @RequestBody(required = false) PayRequest request, HttpServletRequest http) {
        Bills.Bill bill = shared(token);
        boolean link = request != null && "link".equals(request.mode()) && gateway.payLinks();
        if (index >= 0 && index < bill.parts().size()) {
            Charge current = latest(bill.parts().get(index));
            boolean reuse = current != null && (current.status() == ChargeStatus.PAID
                    || (current.status() == ChargeStatus.PENDING && current.link() == link));
            if (!reuse) {
                side.throttle(http.getRemoteAddr()); // solo cuenta cuando de verdad se genera un cobro
            }
        }
        return payment(bill, index, chargeFor(bill, index, link));
    }

    private Charge current(Bills.Bill bill, int index) {
        Charge c = index < 0 || index >= bill.parts().size() ? null : latest(bill.parts().get(index));
        if (c == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Esa parte todavía no tiene un cobro.");
        }
        return c;
    }

    @GetMapping("/bill/{token}/parts/{index}")
    public PaymentDto partStatus(@PathVariable String token, @PathVariable int index) {
        Bills.Bill bill = shared(token);
        return payment(bill, index, current(bill, index));
    }

    @GetMapping(value = "/bill/{token}/parts/{index}/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> partQr(@PathVariable String token, @PathVariable int index) {
        Charge c = current(shared(token), index);
        if (c.link() || c.payload().isBlank()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Este cobro no tiene código.");
        }
        byte[] png = gateway instanceof mx.vozpagos.payments.PeyGateway pey ? pey.qrImage(c.id()) : null;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(png != null ? png : QrImage.png(c.payload()));
    }

    /** Comprobante para quien pagó su parte. */
    @GetMapping("/bill/{token}/parts/{index}/receipt")
    public Dtos.ReceiptDto partReceipt(@PathVariable String token, @PathVariable int index) {
        return Receipts.of(current(shared(token), index), demo(), clock);
    }

    /** Solo en demostración: «pagar» una parte sin dinero real. */
    @PostMapping("/bill/{token}/parts/{index}/simulate-payment")
    public PaymentDto simulate(@PathVariable String token, @PathVariable int index) {
        if (!(gateway instanceof InMemoryPaymentGateway mock)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No disponible con cobros reales.");
        }
        Bills.Bill bill = shared(token);
        Charge c = current(bill, index);
        return payment(bill, index, c.status() == ChargeStatus.PENDING ? mock.simulateChargePaid(c.id()) : c);
    }
}
