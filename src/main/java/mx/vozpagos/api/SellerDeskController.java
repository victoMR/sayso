package mx.vozpagos.api;

import java.time.Clock;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.List;
import mx.vozpagos.payments.Catalog;
import mx.vozpagos.payments.DaySales;
import mx.vozpagos.payments.InMemoryPaymentGateway;
import mx.vozpagos.payments.Orders;
import mx.vozpagos.payments.PaymentGateway;
import mx.vozpagos.payments.Sellers;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * La pantalla del vendedor: lo que se pagó hoy por su código. Así no depende de que el cliente le enseñe
 * su teléfono (una captura de pantalla se falsifica): aquí un pago aparece solo cuando la pasarela lo
 * dio por pagado.
 *
 * <p>Se entra con una clave propia del vendedor, distinta de la que va en su código de la tienda. Con
 * ella solo se ven sus ventas de hoy y se marcan como entregados sus propios pedidos; no se ve el saldo,
 * las ventas de otros ni se genera ningún cobro.
 */
@RestController
@RequestMapping("/api/seller/{key}")
public class SellerDeskController {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    /** Un pedido sin pagar deja de mostrarse pasado este rato: el cliente ya se fue o su código venció. */
    private static final Duration WAITING = Duration.ofMinutes(20);

    /**
     * @param status PAID, PENDING o EXPIRED
     * @param number número de pedido del día
     */
    public record SaleDto(String id, int number, String time, String amountDisplay, String concept, String name,
                          String status, String place, String note, boolean delivered) {
    }

    /** @param storeUrl su código: la tienda con su clave de vendedor */
    public record SellerDeskDto(String name, String storeUrl, boolean reachable, boolean demo, boolean open,
                                int todayCount, String todayDisplay, List<SaleDto> sales) {
    }

    private final Sellers sellers;
    private final Orders orders;
    private final Catalog catalog;
    private final PaymentGateway gateway;
    private final AuditLog audit;
    private final Clock clock;
    private final PublicSide side;

    public SellerDeskController(Sellers sellers, Orders orders, Catalog catalog, PaymentGateway gateway,
                                AuditLog audit, Clock clock, PublicSide side) {
        this.sellers = sellers;
        this.orders = orders;
        this.catalog = catalog;
        this.gateway = gateway;
        this.audit = audit;
        this.clock = clock;
        this.side = side;
    }

    private Sellers.Found seller(String key) {
        Sellers.Found found = sellers.byKey(key);
        if (found == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Esta pantalla de vendedor no existe o ya se dio de baja.");
        }
        return found;
    }

    private String storeUrl(Sellers.Found f) {
        return side.base() + "/tienda.html?t=" + catalog.token(f.accountId()) + "&v=" + f.seller().id();
    }

    private SellerDeskDto desk(Sellers.Found f) {
        var today = clock.instant().atZone(DaySales.MEXICO).toLocalDate();
        var since = clock.instant().minus(WAITING);
        List<Orders.Entry> mine = orders.bySeller(f.accountId(), f.seller().id(), today);
        List<SaleDto> sales = mine.stream()
                .filter(e -> Boolean.TRUE.equals(e.paid()) || (e.paid() == null && e.createdAt().isAfter(since)))
                .map(e -> new SaleDto(e.chargeId(), e.number(), e.createdAt().atZone(DaySales.MEXICO).format(TIME),
                        Money.display(e.amountCentavos()), e.concept(), e.name(),
                        Boolean.TRUE.equals(e.paid()) ? "PAID" : "PENDING", e.place(), e.note(),
                        e.deliveredAt() != null))
                .toList();
        List<Orders.Entry> paid = mine.stream().filter(e -> Boolean.TRUE.equals(e.paid())).toList();
        String url = storeUrl(f);
        return new SellerDeskDto(f.seller().name(), url, PublicSide.reachable(url),
                gateway instanceof InMemoryPaymentGateway, catalog.open(f.accountId()), paid.size(),
                Money.display(paid.stream().mapToLong(Orders.Entry::amountCentavos).sum()), sales);
    }

    @GetMapping
    public SellerDeskDto sales(@PathVariable String key) {
        return desk(seller(key));
    }

    /** Su código de la tienda, para enseñarlo desde su propio teléfono. */
    @GetMapping(value = "/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> qr(@PathVariable String key) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(QrImage.png(storeUrl(seller(key))));
    }

    /** El vendedor entregó en mano uno de sus pedidos ya pagados: sale de la fila del negocio. */
    @PostMapping("/orders/{orderId}/delivered")
    public SellerDeskDto delivered(@PathVariable String key, @PathVariable String orderId) {
        Sellers.Found f = seller(key);
        Orders.Entry entry = orders.find(orderId);
        if (entry == null || !f.accountId().equals(entry.accountId()) || !f.seller().id().equals(entry.sellerId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Ese pedido no es de tus ventas.");
        }
        if (orders.deliver(f.accountId(), orderId)) {
            audit.record(new AuditEvent(clock.instant(), f.accountId(), "ORDER_DELIVERED", orderId, "OK",
                    "vendedor=" + f.seller().id()));
        }
        return desk(f);
    }
}
