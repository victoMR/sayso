package mx.vozpagos.api;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mx.vozpagos.config.Settings;
import mx.vozpagos.dialog.DialogSession;
import mx.vozpagos.payments.CashSales;
import mx.vozpagos.payments.Catalog;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.ChargeStatus;
import mx.vozpagos.payments.DaySales;
import mx.vozpagos.payments.Loyalty;
import mx.vozpagos.payments.Orders;
import mx.vozpagos.payments.PaymentGateway;
import mx.vozpagos.payments.Sellers;
import mx.vozpagos.security.AuditEvent;
import mx.vozpagos.security.AuditLog;
import mx.vozpagos.text.Money;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * El mostrador del negocio: pedidos por entregar, vendedores, tarjeta de sellos y la hoja de ventas.
 * Todo aquí pide sesión; nada de esto se ve desde la tienda pública.
 */
@RestController
@RequestMapping("/api/sessions/{sessionId}")
public class DeskController {

    /** @param ready true si ya se avisó al cliente que pase por él; @param place mesa; @param note lo que pidió avisar */
    public record QueuedDto(String id, int number, String name, String concept, String amountDisplay, long minutes,
                            boolean ready, String place, String note) {
    }

    /** @param deskUrl la pantalla del vendedor: ahí ve lo que le pagan. Solo se le da a él. */
    public record SellerDto(String id, String name, String url, boolean reachable, int todayCount,
                            String todayDisplay, String deskUrl) {
    }

    public record CashRequest(Long amountCentavos, String concept, List<ShopController.Item> items) {
        public CashRequest {
            concept = Text.clean(concept, Text.SHORT);
        }
    }

    /** @param todayDisplay lo anotado en efectivo hoy, ya con esta venta */
    public record CashDto(String id, String amountDisplay, String concept, int todayCount, String todayDisplay) {
    }

    public record SellerRequest(String name) {
        public SellerRequest {
            name = Text.clean(name, Text.SHORT);
        }
    }

    /** @param cards tarjetas con al menos un sello; @param redeemed premios ya canjeados */
    public record LoyaltyDto(boolean active, int goal, String reward, int cards, int redeemed) {
    }

    public record LoyaltyRequest(Integer goal, String reward) {
        public LoyaltyRequest {
            reward = Text.clean(reward, Text.SHORT);
        }
    }

    private final SessionStore sessions;
    private final PaymentGateway gateway;
    private final Catalog catalog;
    private final Orders orders;
    private final Sellers sellers;
    private final Loyalty loyalty;
    private final Settings settings;
    private final AuditLog audit;
    private final Clock clock;
    private final PublicSide side;
    private final CashSales cash;

    public DeskController(SessionStore sessions, PaymentGateway gateway, Catalog catalog, Orders orders,
                          Sellers sellers, Loyalty loyalty, Settings settings, AuditLog audit, Clock clock,
                          PublicSide side, CashSales cash) {
        this.cash = cash;
        this.sessions = sessions;
        this.gateway = gateway;
        this.catalog = catalog;
        this.orders = orders;
        this.sellers = sellers;
        this.loyalty = loyalty;
        this.settings = settings;
        this.audit = audit;
        this.clock = clock;
        this.side = side;
    }

    private LocalDate today() {
        return clock.instant().atZone(DaySales.MEXICO).toLocalDate();
    }

    // ------------------------------------------------------------------ pedidos por entregar

    private List<QueuedDto> queueOf(String accountId) {
        return orders.queue(accountId).stream().map(e -> new QueuedDto(e.chargeId(), e.number(), e.name(),
                e.concept(), Money.display(e.amountCentavos()),
                Math.max(0, Duration.between(e.createdAt(), clock.instant()).toMinutes()), e.readyAt() != null,
                e.place(), e.note())).toList();
    }

    /** Pedidos de la tienda ya pagados que faltan por entregar, del más viejo al más nuevo. */
    @GetMapping("/orders")
    public List<QueuedDto> queue(@PathVariable String sessionId) {
        return queueOf(sessions.require(sessionId).userId());
    }

    /** Avisa a quien pagó que su pedido ya está listo: su pantalla cambia a «Pasa por tu pedido». */
    @PostMapping("/orders/{orderId}/ready")
    public List<QueuedDto> ready(@PathVariable String sessionId, @PathVariable String orderId) {
        DialogSession session = sessions.require(sessionId);
        if (orders.ready(session.userId(), orderId)) {
            audit.record(new AuditEvent(clock.instant(), session.userId(), "ORDER_READY", orderId, "OK", null));
        }
        return queueOf(session.userId());
    }

    @PostMapping("/orders/{orderId}/delivered")
    public List<QueuedDto> delivered(@PathVariable String sessionId, @PathVariable String orderId) {
        DialogSession session = sessions.require(sessionId);
        if (orders.deliver(session.userId(), orderId)) {
            audit.record(new AuditEvent(clock.instant(), session.userId(), "ORDER_DELIVERED", orderId, "OK", null));
        }
        return queueOf(session.userId());
    }

    // ------------------------------------------------------------------ vendedores

    private String sellerUrl(String accountId, String sellerId) {
        return side.base() + "/tienda.html?t=" + catalog.token(accountId) + "&v=" + sellerId;
    }

    private List<SellerDto> team(String accountId) {
        LocalDate today = today();
        return sellers.list(accountId).stream().map(s -> {
            List<Orders.Entry> sold = orders.soldBy(accountId, s.id(), today);
            String url = sellerUrl(accountId, s.id());
            return new SellerDto(s.id(), s.name(), url, PublicSide.reachable(url), sold.size(),
                    Money.display(sold.stream().mapToLong(Orders.Entry::amountCentavos).sum()),
                    side.base() + "/vendedor.html?s=" + s.key());
        }).toList();
    }

    @GetMapping("/sellers")
    public List<SellerDto> sellers(@PathVariable String sessionId) {
        return team(sessions.require(sessionId).userId());
    }

    @PostMapping("/sellers")
    public List<SellerDto> addSeller(@PathVariable String sessionId, @RequestBody SellerRequest request) {
        DialogSession session = sessions.require(sessionId);
        Sellers.Seller seller = sellers.add(session.userId(), request == null ? null : request.name());
        audit.record(new AuditEvent(clock.instant(), session.userId(), "SELLER_ADDED", seller.id(), "OK", null));
        return team(session.userId());
    }

    @DeleteMapping("/sellers/{sellerId}")
    public List<SellerDto> removeSeller(@PathVariable String sessionId, @PathVariable String sellerId) {
        DialogSession session = sessions.require(sessionId);
        if (sellers.remove(session.userId(), sellerId)) {
            audit.record(new AuditEvent(clock.instant(), session.userId(), "SELLER_REMOVED", sellerId, "OK", null));
        }
        return team(session.userId());
    }

    /** El código del vendedor: la dirección de la tienda con su clave. No es un cobro, así que no vence. */
    @GetMapping(value = "/sellers/{sellerId}/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> sellerQr(@PathVariable String sessionId, @PathVariable String sellerId) {
        DialogSession session = sessions.require(sessionId);
        if (sellers.get(session.userId(), sellerId) == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No encontré a ese vendedor.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(QrImage.png(sellerUrl(session.userId(), sellerId)));
    }

    // ------------------------------------------------------------------ ventas en efectivo

    /**
     * Anota una venta que se cobró en efectivo: un monto suelto o productos del catálogo (que bajan de
     * existencias al momento). No genera ningún cobro ni mueve dinero.
     */
    @PostMapping("/cash")
    public CashDto addCash(@PathVariable String sessionId, @RequestBody CashRequest request) {
        DialogSession session = sessions.require(sessionId);
        String accountId = session.userId();
        Map<String, Integer> items = new LinkedHashMap<>();
        if (request != null && request.items() != null) {
            for (ShopController.Item i : request.items()) {
                if (i != null && i.id() != null && i.quantity() != null) {
                    items.merge(i.id(), i.quantity(), Integer::sum);
                }
            }
        }
        CashSales.Sale sale;
        if (!items.isEmpty()) {
            orders.settle(accountId);
            Catalog.Order order = catalog.order(accountId, items);
            sale = cash.add(accountId, order.totalCentavos(), order.concept(), items);
            catalog.sold(accountId, items);
        } else if (request != null && request.amountCentavos() != null) {
            sale = cash.add(accountId, request.amountCentavos(), request.concept(), null);
        } else {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Falta el monto de la venta en efectivo.");
        }
        audit.record(new AuditEvent(clock.instant(), accountId, "CASH_SALE", sale.id(), "OK",
                "monto=" + sale.amountCentavos()));
        CashSales.Total total = cash.total(accountId, today());
        return new CashDto(sale.id(), Money.display(sale.amountCentavos()), sale.concept(), total.count(),
                Money.display(total.centavos()));
    }

    /** Deshace una venta en efectivo anotada por error; lo que llevaba regresa a existencias. */
    @DeleteMapping("/cash/{saleId}")
    public CashDto removeCash(@PathVariable String sessionId, @PathVariable String saleId) {
        DialogSession session = sessions.require(sessionId);
        CashSales.Sale removed = cash.remove(session.userId(), saleId);
        if (removed == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No encontré esa venta en efectivo.");
        }
        if (!removed.lines().isEmpty()) {
            catalog.restock(session.userId(), removed.lines());
        }
        audit.record(new AuditEvent(clock.instant(), session.userId(), "CASH_SALE_REMOVED", saleId, "OK",
                "monto=" + removed.amountCentavos()));
        CashSales.Total total = cash.total(session.userId(), today());
        return new CashDto(null, Money.display(removed.amountCentavos()), removed.concept(), total.count(),
                Money.display(total.centavos()));
    }

    // ------------------------------------------------------------------ tarjeta de sellos

    private LoyaltyDto loyaltyOf(String accountId) {
        Loyalty.Program program = loyalty.program(accountId);
        List<Loyalty.Card> cards = loyalty.active(accountId);
        return new LoyaltyDto(program != null, program == null ? 10 : program.goal(),
                program == null ? "" : program.reward(), cards.size(),
                cards.stream().mapToInt(Loyalty.Card::redeemed).sum());
    }

    @GetMapping("/loyalty")
    public LoyaltyDto loyalty(@PathVariable String sessionId) {
        return loyaltyOf(sessions.require(sessionId).userId());
    }

    @PostMapping("/loyalty")
    public LoyaltyDto setLoyalty(@PathVariable String sessionId, @RequestBody LoyaltyRequest request) {
        DialogSession session = sessions.require(sessionId);
        if (request == null || request.goal() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Faltan los sellos y el premio.");
        }
        Loyalty.Program program = loyalty.setProgram(session.userId(), request.goal(), request.reward());
        audit.record(new AuditEvent(clock.instant(), session.userId(), "LOYALTY_SET", null, "OK",
                "sellos=" + program.goal()));
        return loyaltyOf(session.userId());
    }

    @DeleteMapping("/loyalty")
    public LoyaltyDto stopLoyalty(@PathVariable String sessionId) {
        DialogSession session = sessions.require(sessionId);
        loyalty.disable(session.userId());
        return loyaltyOf(session.userId());
    }

    // ------------------------------------------------------------------ ventas a una hoja de cálculo

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    /**
     * Una celda de CSV. Lo que escribió un cliente (concepto, nombre) nunca debe leerse como fórmula al
     * abrir el archivo: si empieza como una, se le antepone un apóstrofo.
     */
    static String cell(String value) {
        String v = value == null ? "" : value.replaceAll("[\\r\\n\\t]+", " ").strip();
        if (!v.isEmpty() && "=+-@".indexOf(v.charAt(0)) >= 0) {
            v = "'" + v;
        }
        return v.contains(",") || v.contains("\"") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }

    /**
     * Las ventas pagadas de hoy o del mes, en CSV (lo abren Excel y Google Sheets). Una venta por renglón.
     *
     * @param period {@code today} (por defecto) o {@code month}
     */
    @GetMapping(value = "/sales.csv", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> salesCsv(@PathVariable String sessionId,
                                           @RequestParam(value = "period", defaultValue = "today") String period) {
        DialogSession session = sessions.require(sessionId);
        String accountId = session.userId();
        orders.settle(accountId);
        LocalDate today = today();
        boolean month = "month".equals(period);
        StringBuilder csv = new StringBuilder("﻿"); // para que Excel lea bien los acentos
        csv.append("Fecha,Hora,Monto,Concepto,Forma de cobro,Vendedor,Cliente,Pedido,Folio,Lugar,Nota\r\n");
        record Row(java.time.Instant at, String line) {
        }
        List<Row> rows = new ArrayList<>();
        List<Charge> paid = gateway.charges(accountId).stream().filter(c -> c.status() == ChargeStatus.PAID)
                .filter(c -> {
                    LocalDate day = c.createdAt().atZone(DaySales.MEXICO).toLocalDate();
                    return month ? day.getYear() == today.getYear() && day.getMonth() == today.getMonth()
                            : day.equals(today);
                }).sorted(Comparator.comparing(Charge::createdAt)).toList();
        for (Charge c : paid) {
            ZonedDateTime at = c.createdAt().atZone(DaySales.MEXICO);
            Orders.Entry entry = orders.find(c.id());
            Sellers.Seller seller = entry == null ? null : sellers.get(accountId, entry.sellerId());
            String folio = c.id().replaceAll("[^A-Za-z0-9]", "").toUpperCase(java.util.Locale.ROOT);
            rows.add(new Row(c.createdAt(), new StringBuilder()
                    .append(at.format(DAY)).append(',').append(at.format(TIME)).append(',')
                    .append(c.amountCentavos() / 100).append('.').append(String.format("%02d", c.amountCentavos() % 100))
                    .append(',').append(cell(c.concept())).append(',')
                    .append(c.push() ? "Solicitud al celular" : c.link() ? "Link de pago" : "Código QR").append(',')
                    .append(cell(seller == null ? "" : seller.name())).append(',')
                    .append(cell(entry == null ? "" : entry.name())).append(',')
                    .append(entry == null || entry.number() == 0 ? "" : String.valueOf(entry.number())).append(',')
                    .append(folio.substring(Math.max(0, folio.length() - 10))).append(',')
                    .append(cell(entry == null ? "" : entry.place())).append(',')
                    .append(cell(entry == null ? "" : entry.note())).toString()));
        }
        // Lo anotado en efectivo va en la misma hoja, marcado como tal: la app no lo cobró ni lo comprobó.
        List<CashSales.Sale> inCash = cash.of(accountId, month ? today.withDayOfMonth(1) : today, today);
        for (CashSales.Sale s : inCash) {
            ZonedDateTime at = s.at().atZone(DaySales.MEXICO);
            rows.add(new Row(s.at(), at.format(DAY) + ',' + at.format(TIME) + ',' + s.amountCentavos() / 100 + '.'
                    + String.format("%02d", s.amountCentavos() % 100) + ',' + cell(s.concept()) + ",Efectivo,,,,,,"));
        }
        rows.sort(Comparator.comparing(Row::at));
        rows.forEach(r -> csv.append(r.line()).append("\r\n"));
        audit.record(new AuditEvent(clock.instant(), accountId, "SALES_EXPORTED", null, "OK",
                (month ? "mes" : "hoy") + " ventas=" + paid.size() + " efectivo=" + inCash.size()));
        String name = "ventas-sayso-" + (month ? today.format(DateTimeFormatter.ofPattern("yyyy-MM")) : today.format(DAY))
                + ".csv";
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }
}
