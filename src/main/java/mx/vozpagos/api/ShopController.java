package mx.vozpagos.api;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import mx.vozpagos.api.Dtos.ChargeDto;
import mx.vozpagos.config.Settings;
import mx.vozpagos.dialog.DialogSession;
import mx.vozpagos.payments.BillSplit;
import mx.vozpagos.payments.Catalog;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.ChargeStatus;
import mx.vozpagos.payments.DaySales;
import mx.vozpagos.payments.InMemoryPaymentGateway;
import mx.vozpagos.payments.Loyalty;
import mx.vozpagos.payments.Orders;
import mx.vozpagos.payments.PaymentException;
import mx.vozpagos.payments.PaymentGateway;
import mx.vozpagos.payments.Sellers;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Todo lo que gira alrededor de un código: el catálogo del negocio, el carrito, la cuenta dividida con
 * propina y la «tienda» pública, que es una página a la que se llega por link, QR o etiqueta NFC.
 *
 * <p>La tienda pública no pide el código de acceso de la demo, y por eso solo puede hacer una cosa:
 * generar un cobro a favor del negocio, con los precios guardados aquí. No ve saldo, ventas ni contactos.
 */
@RestController
@RequestMapping("/api")
public class ShopController {

    private static final int MAX_NOTE = 40;
    private static final int MAX_STOCK = 9_999;
    private static final DateTimeFormatter REDEEMED = DateTimeFormatter
            .ofPattern("d 'de' MMMM, HH:mm", new Locale("es", "MX"));

    /** @param stock piezas que quedan, o null si el negocio no lleva la cuenta de ese producto */
    public record ProductDto(String id, String name, long priceCentavos, String priceDisplay, Integer stock) {
        static ProductDto from(Catalog.Product p) {
            return new ProductDto(p.id(), p.name(), p.priceCentavos(), Money.display(p.priceCentavos()), p.stock());
        }
    }

    /** @param storeUrl dirección de la tienda pública: la que va en el link, el QR y la etiqueta NFC */
    public record ShopDto(String storeUrl, boolean reachable, List<ProductDto> products, boolean open) {
    }

    public record OpenRequest(Boolean open) {
    }

    public record ProductRequest(String name, Long priceCentavos, Integer stock) {
        public ProductRequest {
            name = Text.clean(name, Text.SHORT);
        }
    }

    public record StockRequest(Integer stock) {
    }

    public record Item(String id, Integer quantity) {
    }

    public record CartRequest(List<Item> items) {
    }

    public record LoyaltyInfo(int goal, String reward) {
    }

    /**
     * @param demo    true si los pagos son simulados
     * @param seller  nombre del vendedor dueño del código por el que se entró, o null
     * @param loyalty la tarjeta de sellos del negocio, o null si no tiene
     * @param closed  true si el negocio cerró la tienda: se ve el menú, pero no se puede pedir
     */
    public record StoreDto(List<ProductDto> products, boolean demo, boolean payLinks, long maxCentavos,
                           String seller, LoyaltyInfo loyalty, boolean closed) {
    }

    /**
     * @param place   mesa o punto de entrega del código por el que se entró
     * @param comment lo que el cliente quiere avisar («sin cebolla»); no va en el concepto del cobro
     */
    public record OrderRequest(List<Item> items, Long customCentavos, String note, Integer tipPercent, String mode,
                               String name, String seller, String card, String place, String comment) {
        public OrderRequest {
            note = Text.clean(note, Text.LONG);
            name = Text.clean(name, Text.SHORT);
            place = Text.clean(place, Text.SHORT);
            comment = Text.clean(comment, Text.LONG);
            mode = Text.capped(mode, 40);
            seller = Text.capped(seller, 200);
            card = Text.capped(card, 200);
            if (items != null && items.size() > 200) {
                throw new IllegalArgumentException("Demasiados productos.");
            }
        }
    }

    /**
     * @param number número de pedido del día: el que se dice al recoger
     * @param ready  true si el negocio ya avisó que está listo para recoger
     */
    public record OrderDto(String id, String amountDisplay, String concept, String status, String expiresAt,
                           String payUrl, boolean demo, int number, String name, boolean delivered, boolean ready,
                           String place) {
    }

    /** @param ready true si ya junta los sellos del premio; @param redeemedAt cuándo canjeó el último */
    public record CardDto(String token, int stamps, int goal, String reward, boolean ready, int redeemed,
                          String redeemedAt) {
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

    public ShopController(SessionStore sessions, PaymentGateway gateway, Catalog catalog, Orders orders,
                          Sellers sellers, Loyalty loyalty, Settings settings, AuditLog audit, Clock clock,
                          PublicSide side) {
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

    private boolean demo() {
        return gateway instanceof InMemoryPaymentGateway;
    }

    // ------------------------------------------------------------------ el negocio: catálogo y carrito

    private String storeUrl(String accountId, String productId) {
        return side.base() + "/tienda.html?t=" + catalog.token(accountId) + (productId == null ? "" : "&p=" + productId);
    }

    private ShopDto shopOf(String accountId) {
        orders.settle(accountId); // las ventas ya pagadas descuentan existencias antes de mostrarlas
        String url = storeUrl(accountId, null);
        return new ShopDto(url, PublicSide.reachable(url), catalog.list(accountId).stream().map(ProductDto::from).toList(),
                catalog.open(accountId));
    }

    @GetMapping("/sessions/{sessionId}/shop")
    public ShopDto shop(@PathVariable String sessionId) {
        return shopOf(sessions.require(sessionId).userId());
    }

    @PostMapping("/sessions/{sessionId}/products")
    public ShopDto addProduct(@PathVariable String sessionId, @RequestBody ProductRequest request) {
        DialogSession session = sessions.require(sessionId);
        if (request == null || request.priceCentavos() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Faltan el nombre y el precio del producto.");
        }
        Catalog.Product p = catalog.add(session.userId(), request.name(), request.priceCentavos());
        if (request.stock() != null) {
            catalog.setStock(session.userId(), p.id(), checkedStock(request.stock()));
        }
        audit.record(new AuditEvent(clock.instant(), session.userId(), "PRODUCT_SAVED", p.id(), "OK",
                "precio=" + p.priceCentavos()));
        return shopOf(session.userId());
    }

    private static Integer checkedStock(Integer stock) {
        if (stock != null && (stock < 0 || stock > MAX_STOCK)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Las existencias van de 0 a " + MAX_STOCK + ".");
        }
        return stock;
    }

    /** Cuántas piezas quedan de un producto; con {@code null} se deja de llevar la cuenta. */
    @PutMapping("/sessions/{sessionId}/products/{productId}/stock")
    public ShopDto setStock(@PathVariable String sessionId, @PathVariable String productId,
                            @RequestBody StockRequest request) {
        DialogSession session = sessions.require(sessionId);
        orders.settle(session.userId());
        if (!catalog.setStock(session.userId(), productId, checkedStock(request == null ? null : request.stock()))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Ese producto no está en el catálogo.");
        }
        return shopOf(session.userId());
    }

    @DeleteMapping("/sessions/{sessionId}/products/{productId}")
    public ShopDto removeProduct(@PathVariable String sessionId, @PathVariable String productId) {
        DialogSession session = sessions.require(sessionId);
        if (catalog.remove(session.userId(), productId)) {
            audit.record(new AuditEvent(clock.instant(), session.userId(), "PRODUCT_REMOVED", productId, "OK", null));
        }
        return shopOf(session.userId());
    }

    /** Abre o cierra la tienda pública. Cerrada, la página se ve pero no genera cobros. */
    @PostMapping("/sessions/{sessionId}/shop/open")
    public ShopDto setOpen(@PathVariable String sessionId, @RequestBody OpenRequest request) {
        DialogSession session = sessions.require(sessionId);
        boolean open = request == null || !Boolean.FALSE.equals(request.open());
        catalog.setOpen(session.userId(), open);
        audit.record(new AuditEvent(clock.instant(), session.userId(), open ? "STORE_OPENED" : "STORE_CLOSED", null,
                "OK", null));
        return shopOf(session.userId());
    }

    /** Un cobro por varios productos: llegan ids y cantidades; el total se calcula con el catálogo. */
    @PostMapping("/sessions/{sessionId}/cart")
    public ChargeDto cart(@PathVariable String sessionId, @RequestBody CartRequest request) {
        DialogSession session = sessions.require(sessionId);
        Map<String, Integer> items = quantities(request == null ? null : request.items());
        Catalog.Order order = catalog.order(session.userId(), items);
        Charge charge = gateway.createCharge(session.userId(), order.totalCentavos(), order.concept());
        orders.record(charge, false, null, null, null, items);
        audit.record(new AuditEvent(clock.instant(), session.userId(), "CHARGE_CREATED", charge.id(), "OK",
                "carrito monto=" + charge.amountCentavos()));
        return ChargeDto.from(charge, null);
    }

    /**
     * El código que se imprime o se pega en el mostrador. No es un cobro: es la dirección de la tienda
     * (o de un producto), así que no vence. Al escanearlo, el cliente arma su pedido y ahí sale el cobro.
     */
    @GetMapping(value = "/sessions/{sessionId}/shop/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> shopQr(@PathVariable String sessionId,
                                         @RequestParam(value = "product", required = false) String productId,
                                         @RequestParam(value = "place", required = false) String place) {
        DialogSession session = sessions.require(sessionId);
        // El código de una mesa es la tienda con el nombre de la mesa: el pedido llega marcado con ella.
        String table = mx.vozpagos.payments.Pools.clean(place, Orders.MAX_PLACE);
        if (!table.isEmpty()) {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(QrImage.png(storeUrl(session.userId(), null) + "&m="
                            + java.net.URLEncoder.encode(table, java.nio.charset.StandardCharsets.UTF_8)));
        }
        if (productId != null && catalog.list(session.userId()).stream().noneMatch(p -> p.id().equals(productId))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Ese producto no está en el catálogo.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(QrImage.png(storeUrl(session.userId(), productId)));
    }

    private static Map<String, Integer> quantities(List<Item> items) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (items != null) {
            for (Item i : items) {
                if (i != null && i.id() != null && i.quantity() != null) {
                    out.merge(i.id(), i.quantity(), Integer::sum);
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ tienda pública

    private String account(String token) {
        String accountId = catalog.accountFor(token);
        if (accountId == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Esta tienda no existe o su link cambió.");
        }
        return accountId;
    }

    /** @param sellerId clave del vendedor, si se entró por su código */
    @GetMapping("/store/{token}")
    public StoreDto store(@PathVariable String token,
                          @RequestParam(value = "v", required = false) String sellerId) {
        String accountId = account(token);
        orders.settle(accountId);
        Sellers.Seller seller = sellers.get(accountId, sellerId);
        Loyalty.Program program = loyalty.program(accountId);
        return new StoreDto(catalog.list(accountId).stream().map(ProductDto::from).toList(), demo(),
                gateway.payLinks(), settings.maxTransferCentavos(), seller == null ? null : seller.name(),
                program == null ? null : new LoyaltyInfo(program.goal(), program.reward()), !catalog.open(accountId));
    }

    /** El cliente arma su pedido y de aquí sale el cobro. Los precios nunca vienen de la página. */
    @PostMapping("/store/{token}/orders")
    public OrderDto order(@PathVariable String token, @RequestBody OrderRequest request,
                          HttpServletRequest http) {
        String accountId = account(token);
        if (request == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "El pedido está vacío.");
        }
        if (!catalog.open(accountId)) {
            throw new ApiException(HttpStatus.CONFLICT, "La tienda está cerrada en este momento. Vuelve más tarde.");
        }
        Map<String, Integer> items = quantities(request.items());
        long custom = request.customCentavos() == null ? 0 : request.customCentavos();
        int tip = request.tipPercent() == null ? 0 : request.tipPercent();
        if (custom < 0 || tip < 0 || tip > BillSplit.MAX_TIP_PERCENT || (items.isEmpty() && custom == 0)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Elige al menos un producto o escribe un monto.");
        }
        String note = request.note() == null ? ""
                : request.note().replaceAll("[\\p{Cntrl}<>]", " ").replaceAll("\\s+", " ").strip();
        if (note.length() > MAX_NOTE) {
            note = note.substring(0, MAX_NOTE);
        }
        long subtotal = custom;
        String concept = note;
        if (!items.isEmpty()) {
            orders.settle(accountId); // para no vender lo que ya se acabó
            Catalog.Order order = catalog.order(accountId, items);
            subtotal += order.totalCentavos();
            concept = custom > 0 || order.concept().length() + 3 + note.length() > MAX_NOTE || note.isEmpty()
                    ? order.concept() : order.concept() + " · " + note;
        }
        long total = BillSplit.withTip(subtotal, tip);
        if (total <= 0 || total > settings.maxTransferCentavos()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "El monto debe estar entre $0.01 y "
                    + Money.display(settings.maxTransferCentavos()) + ".");
        }
        side.throttle(http.getRemoteAddr());
        // Vendedor y tarjeta solo cuentan si existen en este negocio; una clave inventada se ignora.
        Sellers.Seller seller = sellers.get(accountId, request.seller());
        Loyalty.Card card = loyalty.find(accountId, request.card());
        boolean link = "link".equals(request.mode()) && gateway.payLinks();
        Charge charge = link ? gateway.createLinkCharge(accountId, total, concept)
                : gateway.createCharge(accountId, total, concept);
        orders.record(charge, true, request.name(), seller == null ? null : seller.id(),
                card == null ? null : card.token(), items, request.place(), request.comment());
        audit.record(new AuditEvent(clock.instant(), accountId, "STORE_ORDER", charge.id(), "OK",
                "monto=" + total + " propina=" + tip + (link ? " link" : " codigo")
                        + (seller == null ? "" : " vendedor=" + seller.id())));
        return orderDto(charge);
    }

    /** Solo se consultan con la clave de la tienda los pedidos que nacieron en ella. */
    private Charge storeOrder(String token, String orderId) {
        String accountId = account(token);
        Orders.Entry entry = orders.find(orderId);
        if (entry == null || !entry.store() || !entry.accountId().equals(accountId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No encontré ese pedido.");
        }
        Charge charge = gateway.chargeStatus(orderId);
        if (charge.status() != ChargeStatus.PENDING && entry.paid() == null) {
            orders.settle(accountId);
        }
        return charge;
    }

    @GetMapping("/store/{token}/orders/{orderId}")
    public OrderDto orderStatus(@PathVariable String token, @PathVariable String orderId) {
        return orderDto(storeOrder(token, orderId));
    }

    @GetMapping(value = "/store/{token}/orders/{orderId}/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> orderQr(@PathVariable String token, @PathVariable String orderId) {
        Charge charge = storeOrder(token, orderId);
        if (charge.link() || charge.push() || charge.payload().isBlank()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Este pedido no tiene código.");
        }
        byte[] png = gateway instanceof mx.vozpagos.payments.PeyGateway pey ? pey.qrImage(orderId) : null;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(png != null ? png : QrImage.png(charge.payload()));
    }

    public record SayRequest(String text) {
        public SayRequest {
            text = Text.clean(text, Text.LONG);
        }
    }

    public record Heard(String id, String name, int quantity) {
    }

    /**
     * Pedido dictado: «dos cafés y una torta». Devuelve qué productos del catálogo se entendieron; no
     * genera ningún cobro. Lo leen reglas fijas, sin modelo de lenguaje.
     */
    @PostMapping("/store/{token}/say")
    public List<Heard> say(@PathVariable String token, @RequestBody SayRequest request) {
        String accountId = account(token);
        String text = request == null || request.text() == null ? "" : request.text();
        if (text.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Eso fue muy largo. Dilo en una frase corta.");
        }
        Catalog.Order order;
        try {
            // Aquí no se revisan existencias: la página avisa cuánto queda al sumar al pedido.
            order = catalog.fromSpeech(accountId, mx.vozpagos.text.TextNormalizer.normalize(text), false);
        } catch (PaymentException e) {
            order = null; // un pedido dictado que pasa de los topes se trata como no entendido
        }
        return order == null ? List.of() : order.lines().stream()
                .map(l -> new Heard(l.product().id(), l.product().name(), l.quantity())).toList();
    }

    /** Comprobante para quien pagó, en la misma página donde pagó. */
    @GetMapping("/store/{token}/orders/{orderId}/receipt")
    public Dtos.ReceiptDto orderReceipt(@PathVariable String token, @PathVariable String orderId) {
        return Receipts.of(storeOrder(token, orderId), demo(), clock);
    }

    /** Solo en demostración: el cliente «paga» sin dinero real, para poder enseñar el recorrido completo. */
    @PostMapping("/store/{token}/orders/{orderId}/simulate-payment")
    public OrderDto simulate(@PathVariable String token, @PathVariable String orderId) {
        if (!(gateway instanceof InMemoryPaymentGateway mock)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No disponible con cobros reales.");
        }
        Charge charge = storeOrder(token, orderId);
        if (charge.status() == ChargeStatus.PENDING) {
            mock.simulateChargePaid(orderId);
        }
        return orderDto(storeOrder(token, orderId));
    }

    private OrderDto orderDto(Charge c) {
        Orders.Entry entry = orders.find(c.id());
        return new OrderDto(c.id(), Money.display(c.amountCentavos()), c.concept(), c.status().name(),
                c.expiresAt().toString(), c.link() ? c.linkUrl() : null, demo(), entry == null ? 0 : entry.number(),
                entry == null ? null : entry.name(), entry != null && entry.deliveredAt() != null,
                entry != null && entry.readyAt() != null, entry == null ? null : entry.place());
    }

    // ------------------------------------------------------------------ tarjeta de sellos (pública)

    private CardDto cardDto(String accountId, Loyalty.Card card) {
        Loyalty.Program program = loyalty.program(accountId);
        if (card == null || program == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "No encontré esa tarjeta de sellos.");
        }
        return new CardDto(card.token(), card.stamps(), program.goal(), program.reward(),
                card.stamps() >= program.goal(), card.redeemed(), card.lastRedeemedAt() == null ? null
                        : card.lastRedeemedAt().atZone(DaySales.MEXICO).format(REDEEMED));
    }

    /** Una tarjeta nueva, sin sellos. La clave la guarda el teléfono del cliente; no se pide ningún dato. */
    @PostMapping("/store/{token}/cards")
    public CardDto newCard(@PathVariable String token, HttpServletRequest http) {
        String accountId = account(token);
        side.throttle(http.getRemoteAddr());
        return cardDto(accountId, loyalty.create(accountId));
    }

    @GetMapping("/store/{token}/cards/{card}")
    public CardDto card(@PathVariable String token, @PathVariable String card) {
        String accountId = account(token);
        orders.settle(accountId);
        return cardDto(accountId, loyalty.find(accountId, card));
    }

    /** Canjea el premio. Se hace frente al negocio: la pantalla del cliente muestra la hora del canje. */
    @PostMapping("/store/{token}/cards/{card}/redeem")
    public CardDto redeem(@PathVariable String token, @PathVariable String card) {
        String accountId = account(token);
        orders.settle(accountId);
        Loyalty.Card redeemed = loyalty.redeem(accountId, card);
        audit.record(new AuditEvent(clock.instant(), accountId, "REWARD_REDEEMED", card.substring(0, Math.min(6, card.length())),
                "OK", "canjes=" + redeemed.redeemed()));
        return cardDto(accountId, redeemed);
    }

    /** Para las pruebas y para que un error de la pasarela no deje la página sin respuesta clara. */
    @org.springframework.web.bind.annotation.ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, String>> broken(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "No se pudo completar. Inténtalo de nuevo."));
    }
}
