package mx.vozpagos.api;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import mx.vozpagos.api.BillController.PaymentDto;
import mx.vozpagos.api.Dtos.ChargeDto;
import mx.vozpagos.api.Dtos.ReceiptDto;
import mx.vozpagos.config.Settings;
import mx.vozpagos.dialog.DialogSession;
import mx.vozpagos.dialog.SideBooks;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.ChargeStatus;
import mx.vozpagos.payments.InMemoryPaymentGateway;
import mx.vozpagos.payments.PaymentException;
import mx.vozpagos.payments.PaymentGateway;
import mx.vozpagos.payments.Pools;
import mx.vozpagos.payments.Tabs;
import mx.vozpagos.security.AuditEvent;
import mx.vozpagos.security.AuditLog;
import mx.vozpagos.text.Money;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * La libreta de fiado (solo del negocio) y las cooperachas (con página pública).
 *
 * <p>Con el link de una cooperacha solo se ve esa cooperacha y se genera una aportación a favor de quien
 * la abrió. La libreta de fiado nunca sale del negocio: no tiene página pública.
 */
@RestController
@RequestMapping("/api")
public class BooksController {

    private static final int MAX_SHOWN_GIFTS = 30;

    public record TabDto(String id, String name, long balanceCentavos, String balanceDisplay, boolean charging) {
    }

    public record TabsDto(String totalDisplay, List<TabDto> tabs) {
    }

    /** @param text mensaje listo para mandarle a esa persona, con el link de su cuenta */
    public record TabLinkDto(String url, boolean reachable, String text) {
    }

    /** Un pago de la cuenta de fiado, visto por quien debe. @param code true si hay código que escanear */
    public record TabPaymentDto(String id, String amountDisplay, String status, String expiresAt, String payUrl,
                                boolean code, boolean demo) {
    }

    /**
     * La cuenta de fiado vista por quien debe.
     *
     * @param settled true si ya no debe nada (la cuenta se cerró)
     * @param payment cobro que está esperando pago, o null
     */
    public record SharedTabDto(String name, long balanceCentavos, String balanceDisplay, boolean settled,
                               boolean demo, TabPaymentDto payment) {
    }

    public record TabPayRequest(Long amountCentavos, String mode) {
    }

    public record TabRequest(String name, Long amountCentavos) {
        public TabRequest {
            name = Text.clean(name, Text.SHORT);
        }
    }

    /** @param fixedCentavos si viene, es un anticipo de monto fijo y no una cooperacha */
    public record PoolRequest(String title, Long goalCentavos, Long fixedCentavos) {
        public PoolRequest {
            title = Text.clean(title, Text.SHORT);
        }
    }

    /** @param note en un anticipo, lo que la persona avisó; solo lo ve quien abrió el link */
    public record GiftDto(String name, String amountDisplay, String note) {
    }

    /** @param gifts aportaciones ya pagadas, la más nueva primero */
    public record PoolDto(String token, String url, boolean reachable, String title, long goalCentavos,
                          String goalDisplay, long raisedCentavos, String raisedDisplay, int percent, int count,
                          List<GiftDto> gifts, boolean demo, long maxCentavos, long fixedCentavos,
                          String fixedDisplay) {
    }

    public record GiftRequest(Long amountCentavos, String name, String mode, String note) {
        public GiftRequest {
            name = Text.clean(name, Text.SHORT);
            note = Text.clean(note, Text.LONG);
            mode = Text.capped(mode, 40);
        }
    }

    public record GiftCreated(int number, PaymentDto payment) {
    }

    private final SessionStore sessions;
    private final PaymentGateway gateway;
    private final Tabs tabs;
    private final Pools pools;
    private final Settings settings;
    private final AuditLog audit;
    private final Clock clock;
    private final PublicSide side;

    public BooksController(SessionStore sessions, PaymentGateway gateway, Tabs tabs, Pools pools, Settings settings,
                           AuditLog audit, Clock clock, PublicSide side) {
        this.sessions = sessions;
        this.gateway = gateway;
        this.tabs = tabs;
        this.pools = pools;
        this.settings = settings;
        this.audit = audit;
        this.clock = clock;
        this.side = side;
    }

    private boolean demo() {
        return gateway instanceof InMemoryPaymentGateway;
    }

    // ------------------------------------------------------------------ libreta de fiado

    private TabsDto tabsOf(String accountId) {
        List<Tabs.Tab> all = tabs.list(accountId);
        return new TabsDto(Money.display(all.stream().mapToLong(Tabs.Tab::balanceCentavos).sum()),
                all.stream().map(t -> new TabDto(t.id(), t.name(), t.balanceCentavos(),
                        Money.display(t.balanceCentavos()), t.pendingChargeId() != null)).toList());
    }

    @GetMapping("/sessions/{sessionId}/tabs")
    public TabsDto tabs(@PathVariable String sessionId) {
        return tabsOf(sessions.require(sessionId).userId());
    }

    @PostMapping("/sessions/{sessionId}/tabs")
    public TabsDto addToTab(@PathVariable String sessionId, @RequestBody TabRequest request) {
        DialogSession session = sessions.require(sessionId);
        if (request == null || request.amountCentavos() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Faltan el nombre y el monto.");
        }
        Tabs.Tab tab = tabs.add(session.userId(), request.name(), request.amountCentavos());
        audit.record(new AuditEvent(clock.instant(), session.userId(), "TAB_ADDED", tab.id(), "OK",
                "monto=" + request.amountCentavos() + " saldo=" + tab.balanceCentavos()));
        return tabsOf(session.userId());
    }

    /**
     * Genera el cobro por lo que debe esa persona: todo, o solo un abono si se manda un monto. Al pagarse,
     * su cuenta baja sola por lo que se cobró.
     */
    @PostMapping("/sessions/{sessionId}/tabs/{tabId}/charge")
    public ChargeDto chargeTab(@PathVariable String sessionId, @PathVariable String tabId,
                               @RequestBody(required = false) TabRequest request) {
        DialogSession session = sessions.require(sessionId);
        Tabs.Tab tab = tabs.get(session.userId(), tabId);
        if (tab.pendingChargeId() != null) {
            return ChargeDto.from(gateway.chargeStatus(tab.pendingChargeId()), null); // el que ya está esperando pago
        }
        Long part = request == null ? null : request.amountCentavos();
        if (part != null && (part <= 0 || part > tab.balanceCentavos())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "El abono debe ser mayor a cero y no pasar de "
                    + Money.display(tab.balanceCentavos()) + ".");
        }
        boolean partial = part != null && part < tab.balanceCentavos();
        Charge charge = gateway.createCharge(session.userId(), partial ? part : tab.balanceCentavos(),
                partial ? SideBooks.partialConceptFor(tab) : SideBooks.conceptFor(tab));
        tabs.attach(session.userId(), tab.id(), charge);
        audit.record(new AuditEvent(clock.instant(), session.userId(), "CHARGE_CREATED", charge.id(), "OK",
                "fiado monto=" + charge.amountCentavos()));
        return ChargeDto.from(charge, null);
    }

    /** Un abono en efectivo: la cuenta baja ese monto, sin generar ningún cobro. */
    @PostMapping("/sessions/{sessionId}/tabs/{tabId}/payments")
    public TabsDto cashPayment(@PathVariable String sessionId, @PathVariable String tabId,
                               @RequestBody TabRequest request) {
        DialogSession session = sessions.require(sessionId);
        if (request == null || request.amountCentavos() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Falta el monto del abono.");
        }
        tabs.pay(session.userId(), tabId, request.amountCentavos());
        audit.record(new AuditEvent(clock.instant(), session.userId(), "TAB_PAYMENT", tabId, "OK",
                "efectivo monto=" + request.amountCentavos()));
        return tabsOf(session.userId());
    }

    /**
     * El link de la cuenta de esa persona, con el mensaje para mandárselo. La app no lo envía: lo comparte
     * quien fía, a quien quiera y por donde quiera.
     */
    @PostMapping("/sessions/{sessionId}/tabs/{tabId}/share")
    public TabLinkDto shareTab(@PathVariable String sessionId, @PathVariable String tabId) {
        DialogSession session = sessions.require(sessionId);
        Tabs.Tab tab = tabs.share(session.userId(), tabId);
        String url = side.base() + "/debe.html?f=" + tab.shareToken();
        audit.record(new AuditEvent(clock.instant(), session.userId(), "TAB_SHARED", tab.id(), "OK", null));
        return new TabLinkDto(url, PublicSide.reachable(url), tab.name() + ", tu cuenta va en "
                + Money.display(tab.balanceCentavos()) + ". Puedes pagarla o abonar con CoDi aquí:");
    }

    // ------------------------------------------------------------------ la cuenta de fiado: quien debe (público)

    private TabPaymentDto tabPayment(Charge c) {
        return new TabPaymentDto(c.id(), Money.display(c.amountCentavos()), c.status().name(), c.expiresAt().toString(),
                c.link() ? c.linkUrl() : null, !c.link() && !c.payload().isBlank(), demo());
    }

    /** El cobro, solo si nació del link de esa cuenta. */
    private Charge tabCharge(String token, String chargeId) {
        if (tabs.issued(token, chargeId) == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No encontré ese pago.");
        }
        return gateway.chargeStatus(chargeId);
    }

    /** Con el link solo se ve esa cuenta: el nombre, lo que debe y el cobro que esté esperando pago. */
    @GetMapping("/tab/{token}")
    public SharedTabDto sharedTab(@PathVariable String token) {
        Tabs.Shared shared = tabs.shared(token);
        if (shared == null) {
            Tabs.Issued last = tabs.lastIssued(token);
            if (last == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Esta cuenta no existe o su link cambió.");
            }
            return new SharedTabDto(last.name(), 0, Money.display(0), true, demo(), null);
        }
        Tabs.Tab tab = shared.tab();
        Charge pending = tab.pendingChargeId() == null ? null : gateway.chargeStatus(tab.pendingChargeId());
        return new SharedTabDto(tab.name(), tab.balanceCentavos(), Money.display(tab.balanceCentavos()), false, demo(),
                pending == null || pending.status() != ChargeStatus.PENDING ? null : tabPayment(pending));
    }

    /** Quien debe paga todo o abona una parte. El cobro es a favor del negocio y nunca por más de lo que debe. */
    @PostMapping("/tab/{token}/payments")
    public TabPaymentDto payTab(@PathVariable String token, @RequestBody(required = false) TabPayRequest request,
                                HttpServletRequest http) {
        Tabs.Shared shared = tabs.shared(token);
        if (shared == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Esta cuenta ya no existe o ya quedó saldada.");
        }
        Tabs.Tab tab = shared.tab();
        if (tab.pendingChargeId() != null) {
            Charge waiting = gateway.chargeStatus(tab.pendingChargeId());
            if (waiting.status() == ChargeStatus.PENDING) {
                return tabPayment(waiting); // ya hay un cobro esperando pago: se paga ese
            }
        }
        Long part = request == null ? null : request.amountCentavos();
        if (part != null && (part <= 0 || part > tab.balanceCentavos())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "El abono debe ser mayor a cero y no pasar de "
                    + Money.display(tab.balanceCentavos()) + ".");
        }
        side.throttle(http.getRemoteAddr());
        boolean partial = part != null && part < tab.balanceCentavos();
        long amount = partial ? part : tab.balanceCentavos();
        String concept = partial ? SideBooks.partialConceptFor(tab) : SideBooks.conceptFor(tab);
        boolean link = request != null && "link".equals(request.mode()) && gateway.payLinks();
        Charge c = link ? gateway.createLinkCharge(shared.accountId(), amount, concept)
                : gateway.createCharge(shared.accountId(), amount, concept);
        tabs.attach(shared.accountId(), tab.id(), c);
        audit.record(new AuditEvent(clock.instant(), shared.accountId(), "TAB_LINK_PAYMENT", c.id(), "OK",
                "fiado monto=" + amount));
        return tabPayment(c);
    }

    @GetMapping("/tab/{token}/payments/{chargeId}")
    public TabPaymentDto tabPaymentStatus(@PathVariable String token, @PathVariable String chargeId) {
        return tabPayment(tabCharge(token, chargeId));
    }

    @GetMapping(value = "/tab/{token}/payments/{chargeId}/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> tabPaymentQr(@PathVariable String token, @PathVariable String chargeId) {
        Charge c = tabCharge(token, chargeId);
        if (c.link() || c.payload().isBlank()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Este pago no tiene código.");
        }
        byte[] png = gateway instanceof mx.vozpagos.payments.PeyGateway pey ? pey.qrImage(c.id()) : null;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(png != null ? png : QrImage.png(c.payload()));
    }

    @GetMapping("/tab/{token}/payments/{chargeId}/receipt")
    public ReceiptDto tabPaymentReceipt(@PathVariable String token, @PathVariable String chargeId) {
        return Receipts.of(tabCharge(token, chargeId), demo(), clock);
    }

    /** Solo en demostración: «pagar» sin dinero real. */
    @PostMapping("/tab/{token}/payments/{chargeId}/simulate-payment")
    public TabPaymentDto simulateTabPayment(@PathVariable String token, @PathVariable String chargeId) {
        if (!(gateway instanceof InMemoryPaymentGateway mock)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No disponible con cobros reales.");
        }
        Charge c = tabCharge(token, chargeId);
        return tabPayment(c.status() == ChargeStatus.PENDING ? mock.simulateChargePaid(c.id()) : c);
    }

    // ------------------------------------------------------------------ libreta: cerrar una cuenta

    /** La persona pagó por fuera (en efectivo): se cierra su cuenta. */
    @DeleteMapping("/sessions/{sessionId}/tabs/{tabId}")
    public TabsDto clearTab(@PathVariable String sessionId, @PathVariable String tabId) {
        DialogSession session = sessions.require(sessionId);
        if (tabs.clear(session.userId(), tabId)) {
            audit.record(new AuditEvent(clock.instant(), session.userId(), "TAB_CLEARED", tabId, "OK", null));
        }
        return tabsOf(session.userId());
    }

    // ------------------------------------------------------------------ cooperachas: quien la abre

    private Charge charge(String chargeId) {
        try {
            return gateway.chargeStatus(chargeId);
        } catch (PaymentException e) {
            return null;
        }
    }

    private String url(Pools.Pool pool) {
        return side.base() + (pool.deposit() ? "/aparta.html?k=" : "/coopera.html?k=") + pool.token();
    }

    /** @param owner true para quien abrió el link: solo esa persona ve quién apartó y qué avisó */
    private PoolDto dto(Pools.Pool pool, boolean owner) {
        long raised = 0;
        int count = 0;
        List<GiftDto> shown = new ArrayList<>();
        for (int i = 0; i < pool.gifts().size(); i++) {
            Pools.Gift g = pool.gifts().get(i);
            boolean paid = g.paid();
            if (!paid) {
                Charge c = charge(g.chargeId());
                paid = c != null && c.status() == ChargeStatus.PAID;
                if (paid) {
                    pools.markPaid(pool.token(), i);
                }
            }
            if (paid) {
                raised += g.amountCentavos();
                count++;
                shown.add(0, new GiftDto(g.name(), Money.display(g.amountCentavos()), owner ? g.note() : null));
            }
        }
        String url = url(pool);
        // En un anticipo, quién apartó es asunto del negocio: la página pública no lo muestra.
        List<GiftDto> visible = pool.deposit() && !owner ? List.of()
                : shown.size() > MAX_SHOWN_GIFTS ? shown.subList(0, MAX_SHOWN_GIFTS) : shown;
        return new PoolDto(pool.token(), url, PublicSide.reachable(url), pool.title(), pool.goalCentavos(),
                Money.display(pool.goalCentavos()), raised, Money.display(raised),
                pool.goalCentavos() <= 0 ? 0 : (int) Math.min(100, raised * 100 / pool.goalCentavos()), count,
                visible, demo(), settings.maxTransferCentavos(), pool.fixedCentavos(),
                Money.display(pool.fixedCentavos()));
    }

    @GetMapping("/sessions/{sessionId}/pools")
    public List<PoolDto> pools(@PathVariable String sessionId) {
        return pools.list(sessions.require(sessionId).userId()).stream().map(p -> dto(p, true)).toList();
    }

    @PostMapping("/sessions/{sessionId}/pools")
    public PoolDto openPool(@PathVariable String sessionId, @RequestBody PoolRequest request) {
        DialogSession session = sessions.require(sessionId);
        boolean deposit = request != null && request.fixedCentavos() != null;
        if (request == null || (!deposit && request.goalCentavos() == null)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Faltan el motivo y el monto.");
        }
        Pools.Pool pool = deposit ? pools.createDeposit(session.userId(), request.title(), request.fixedCentavos())
                : pools.create(session.userId(), request.title(), request.goalCentavos());
        audit.record(new AuditEvent(clock.instant(), session.userId(), deposit ? "DEPOSIT_OPENED" : "POOL_OPENED",
                pool.token().substring(0, 6), "OK", deposit ? "monto=" + pool.fixedCentavos() : "meta=" + pool.goalCentavos()));
        return dto(pool, true);
    }

    @DeleteMapping("/sessions/{sessionId}/pools/{token}")
    public List<PoolDto> closePool(@PathVariable String sessionId, @PathVariable String token) {
        DialogSession session = sessions.require(sessionId);
        pools.close(session.userId(), token);
        return pools(sessionId);
    }

    @GetMapping(value = "/sessions/{sessionId}/pools/{token}/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> poolQr(@PathVariable String sessionId, @PathVariable String token) {
        DialogSession session = sessions.require(sessionId);
        Pools.Pool pool = pools.find(token);
        if (pool == null || !pool.accountId().equals(session.userId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No encontré esa cooperacha.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(QrImage.png(url(pool)));
    }

    // ------------------------------------------------------------------ cooperachas: quien aporta (público)

    private Pools.Pool shared(String token) {
        Pools.Pool pool = pools.find(token);
        if (pool == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Esta cooperacha no existe o ya cerró.");
        }
        return pool;
    }

    private Charge gift(Pools.Pool pool, int number) {
        Charge c = number < 0 || number >= pool.gifts().size() ? null : charge(pool.gifts().get(number).chargeId());
        if (c == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No encontré esa aportación.");
        }
        return c;
    }

    private PaymentDto payment(Pools.Pool pool, int number, Charge c) {
        return new PaymentDto(pool.gifts().get(number).name(), Money.display(c.amountCentavos()), c.status().name(),
                c.expiresAt().toString(), c.link() ? c.linkUrl() : null, !c.link() && !c.payload().isBlank(), demo());
    }

    @GetMapping("/pool/{token}")
    public PoolDto sharedPool(@PathVariable String token) {
        return dto(shared(token), false);
    }

    /** Una aportación: quien aporta elige el monto; el cobro es a favor de quien abrió la cooperacha. */
    @PostMapping("/pool/{token}/gifts")
    public GiftCreated give(@PathVariable String token, @RequestBody GiftRequest request, HttpServletRequest http) {
        Pools.Pool pool = shared(token);
        // En un anticipo el monto lo fijó el negocio: lo que mande la página no cuenta.
        long amount = pool.deposit() ? pool.fixedCentavos()
                : request == null || request.amountCentavos() == null ? 0 : request.amountCentavos();
        if (pool.deposit() && (request == null || Pools.clean(request.name(), Pools.MAX_NAME).isEmpty())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Escribe tu nombre para apartar.");
        }
        if (amount <= 0 || amount > settings.maxTransferCentavos()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "El monto debe estar entre $0.01 y "
                    + Money.display(settings.maxTransferCentavos()) + ".");
        }
        if (pool.gifts().size() >= Pools.MAX_GIFTS) {
            throw new ApiException(HttpStatus.CONFLICT, "Esta cooperacha ya no admite más aportaciones.");
        }
        side.throttle(http.getRemoteAddr());
        String name = Pools.clean(request.name(), Pools.MAX_NAME);
        String concept = name.isEmpty() || pool.title().length() + 3 + name.length() > Pools.MAX_TITLE
                ? pool.title() : pool.title() + " · " + name;
        boolean link = "link".equals(request.mode()) && gateway.payLinks();
        Charge c = link ? gateway.createLinkCharge(pool.accountId(), amount, concept)
                : gateway.createCharge(pool.accountId(), amount, concept);
        int number = pools.attach(token, c.id(), name, amount, pool.deposit() ? request.note() : null);
        audit.record(new AuditEvent(clock.instant(), pool.accountId(), "POOL_GIFT", c.id(), "OK", "monto=" + amount));
        return new GiftCreated(number, payment(pools.find(token), number, c));
    }

    @GetMapping("/pool/{token}/gifts/{number}")
    public PaymentDto giftStatus(@PathVariable String token, @PathVariable int number) {
        Pools.Pool pool = shared(token);
        return payment(pool, number, gift(pool, number));
    }

    @GetMapping(value = "/pool/{token}/gifts/{number}/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> giftQr(@PathVariable String token, @PathVariable int number) {
        Charge c = gift(shared(token), number);
        if (c.link() || c.payload().isBlank()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Esta aportación no tiene código.");
        }
        byte[] png = gateway instanceof mx.vozpagos.payments.PeyGateway pey ? pey.qrImage(c.id()) : null;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(png != null ? png : QrImage.png(c.payload()));
    }

    @GetMapping("/pool/{token}/gifts/{number}/receipt")
    public ReceiptDto giftReceipt(@PathVariable String token, @PathVariable int number) {
        return Receipts.of(gift(shared(token), number), demo(), clock);
    }

    /** Solo en demostración: «aportar» sin dinero real. */
    @PostMapping("/pool/{token}/gifts/{number}/simulate-payment")
    public PaymentDto simulateGift(@PathVariable String token, @PathVariable int number) {
        if (!(gateway instanceof InMemoryPaymentGateway mock)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No disponible con cobros reales.");
        }
        Pools.Pool pool = shared(token);
        Charge c = gift(pool, number);
        return payment(pool, number, c.status() == ChargeStatus.PENDING ? mock.simulateChargePaid(c.id()) : c);
    }
}
