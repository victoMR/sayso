package mx.vozpagos.dialog;

import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.dialog.AiInterpretationTest.ScriptedInterpreter;
import mx.vozpagos.payments.CashSales;
import mx.vozpagos.payments.Catalog;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.Loyalty;
import mx.vozpagos.payments.Orders;
import mx.vozpagos.payments.Pools;
import mx.vozpagos.payments.Sellers;
import mx.vozpagos.payments.Tabs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Existencias, pedidos por entregar, vendedores, anticipos y abonos, dichos en voz alta. */
class ShopVoiceTest {

    private Fixture f;
    private Catalog catalog;
    private Orders orders;
    private Sellers sellers;
    private Loyalty loyalty;
    private Pools pools;
    private Tabs tabs;
    private CashSales cash;
    private DialogEngine engine;
    private DialogSession session;
    private String torta;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        long max = f.settings.maxTransferCentavos();
        catalog = new Catalog(null, max);
        loyalty = new Loyalty(null, f.clock);
        orders = new Orders(null, f.clock, f.gateway, catalog, loyalty);
        sellers = new Sellers(null);
        pools = new Pools(null, f.clock, max);
        tabs = new Tabs(null, f.clock, f.gateway, max);
        // Con el mismo reloj que la libreta de efectivo: el corte y lo anotado deben caer en el mismo día.
        engine = new DialogEngine(f.gateway, f.confirmations, f.settings, java.util.List.of(new ScriptedInterpreter()),
                mx.vozpagos.security.FraudShield.DISABLED, f.clock);
        engine.setCatalog(catalog);
        SideBooks books = new SideBooks(tabs, pools);
        cash = new CashSales(null, f.clock);
        ShopVoice shop = new ShopVoice(catalog, orders, sellers, pools, f.clock);
        shop.setCash(cash);
        books.setShop(shop);
        engine.setBooks(books);
        engine.setCash(cash);
        engine.setCartListener((charge, lines) -> orders.record(charge, false, null, null, null, lines));
        session = new DialogSession("s1", USER, f.clock.instant());
        torta = catalog.add(USER, "Torta", 6_500L).id();
        catalog.add(USER, "Café", 3_500L);
    }

    private DialogReply say(String text) {
        return engine.handle(session, text);
    }

    private Integer stock() {
        return catalog.list(USER).stream().filter(p -> p.id().equals(torta)).findFirst().orElseThrow().stock();
    }

    @Test
    void stockIsSetByVoiceAndOnlyAPaidSaleLowersIt() {
        assertTrue(say("¿cuántas tortas me quedan?").say().contains("No llevo la cuenta"));
        assertTrue(say("me quedan doce tortas").say().contains("Quedan 12 de Torta"));
        assertEquals(12, stock());

        say("cobra dos tortas y un café");
        Charge charge = say("sí").charge();
        assertEquals(16_500L, charge.amountCentavos());
        // Generar el cobro no descuenta: descuenta el pago.
        assertTrue(say("cuántas tortas quedan").say().contains("Te quedan 12"));
        f.gateway.simulateChargePaid(charge.id());
        assertTrue(say("cuántas tortas quedan").say().contains("Te quedan 10"));
        // Contar dos veces no descuenta dos veces.
        orders.settle(USER);
        assertEquals(10, stock());

        assertTrue(say("ya no hay tortas").say().contains("agotado"));
        assertEquals(0, stock());
        // Lo agotado no se cobra, ni dictado.
        assertTrue(say("cobra una torta").say().contains("agotado"));
        assertTrue(say("ya no cuentes las tortas").say().contains("Ya no llevo la cuenta"));
        assertNull(stock());
    }

    @Test
    void anOrderWaitsInTheQueueUntilItIsDelivered() {
        assertTrue(say("¿qué pedidos tengo?").say().contains("No tienes pedidos"));
        Charge first = f.gateway.createCharge(USER, 6_500L, "Torta");
        Charge second = f.gateway.createCharge(USER, 3_500L, "Café");
        orders.record(first, true, "Ana <b>", null, null, Map.of(torta, 1));
        orders.record(second, true, null, null, null, Map.of());
        // Sin pagar no hay nada que entregar.
        assertTrue(orders.queue(USER).isEmpty());

        f.gateway.simulateChargePaid(first.id());
        f.gateway.simulateChargePaid(second.id());
        String list = say("pedidos por entregar").say();
        assertTrue(list.contains("2 pedidos") && list.contains("el 1, de Ana b: Torta"), list);
        assertTrue(say("ya entregué el pedido de Ana b").say().contains("Entregado el pedido 1"));
        assertTrue(say("pedido 2 entregado").say().contains("Entregado el pedido 2"));
        assertTrue(orders.queue(USER).isEmpty());
        assertTrue(say("entregué el pedido 9").say().contains("No encontré ese pedido"));
    }

    @Test
    void theCustomerIsToldWhenTheOrderIsReady() {
        Charge first = f.gateway.createCharge(USER, 6_500L, "Torta");
        orders.record(first, true, "Ana", null, null, Map.of(torta, 1), "Mesa 4", "sin cebolla <b>");
        // Sin pagar no hay a quién avisar.
        assertTrue(say("el pedido 1 está listo").say().contains("No encontré ese pedido"));
        f.gateway.simulateChargePaid(first.id());
        String list = say("¿qué pedidos tengo?").say();
        assertTrue(list.contains("el 1, de Ana, Mesa 4: Torta (sin cebolla b)"), list);
        assertTrue(say("El pedido 1 ya está listo").say().contains("Le avisé en su pantalla que pase por el pedido 1, de Ana"));
        assertTrue(orders.find(first.id()).readyAt() != null);
        // Avisar no es entregar: sigue en la fila.
        assertEquals(1, orders.queue(USER).size());
        assertTrue(say("ya está listo el pedido de Ana").say().contains("Ya le había avisado"));
        assertTrue(say("pedido 1 entregado").say().contains("Entregado el pedido 1"));
        assertTrue(orders.queue(USER).isEmpty());
    }

    @Test
    void theStoreIsClosedAndOpenedByVoice() {
        assertTrue(say("¿está abierta la tienda?").say().contains("está abierta"));
        assertTrue(say("Cierra la tienda").say().contains("quedó cerrada"));
        assertTrue(!catalog.open(USER));
        // «Cierra el día» sigue siendo el corte, no la tienda.
        assertTrue(say("cierra el día").say().contains("Corte del día"));
        assertTrue(!catalog.open(USER));
        assertTrue(say("abre la tienda").say().contains("está abierta"));
        assertTrue(catalog.open(USER));
    }

    @Test
    void cashSalesAreWrittenDownAndNeverBecomeACharge() {
        int before = f.gateway.charges(USER).size();
        String r = say("Vendí 80 pesos en efectivo por tacos").say();
        assertTrue(r.contains("Anotado: 80 pesos en efectivo por tacos") && r.contains("No generé ningún cobro"), r);
        // No es fiado: nadie llamado «efectivo» debe nada.
        say("anota 20 en efectivo");
        assertTrue(tabs.list(USER).isEmpty());
        assertEquals(10_000L, cash.total(USER, f.clock.instant().atZone(mx.vozpagos.payments.DaySales.MEXICO).toLocalDate()).centavos());

        // Productos en efectivo: el total sale del catálogo y bajan de existencias al momento.
        say("me quedan 5 tortas");
        String sold = say("vendí dos tortas en efectivo").say();
        assertTrue(sold.contains("130 pesos en efectivo"), sold);
        assertEquals(3, stock());
        assertTrue(say("¿cuánto llevo en efectivo?").say().contains("230 pesos en efectivo, en 3 ventas"));
        assertEquals(before, f.gateway.charges(USER).size());

        // El corte lo dice aparte de lo cobrado con CoDi.
        String close = say("cierra el día").say();
        assertTrue(close.contains("Aparte anotaste 3 ventas en efectivo por 230 pesos"), close);

        assertTrue(say("borra la última venta en efectivo").say().contains("Borré la venta en efectivo de 130 pesos"));
        assertEquals(5, stock());
        assertTrue(say("vendí unas cosas en efectivo").say().contains("¿Cuánto fue en efectivo?"));
    }

    @Test
    void aDebtGetsItsOwnLink() {
        say("apúntale 80 pesos a doña Mari");
        assertNull(tabs.list(USER).get(0).shareToken());
        assertTrue(say("mándale su cuenta a doña Mari").say().contains("El link de la cuenta de doña Mari está en Cobrar"));
        String token = tabs.list(USER).get(0).shareToken();
        assertEquals(24, token.length());
        assertEquals("doña Mari", tabs.shared(token).tab().name());
        assertNull(tabs.shared("otro"));
        assertTrue(say("mándale su cuenta a Pedro").say().contains("No tengo una cuenta a ese nombre"));
    }

    @Test
    void salesAreCountedPerSeller() {
        // Sin vendedores, «¿cuánto vendió…?» no es asunto de estas reglas.
        assertNull(new ShopVoice(catalog, orders, sellers, pools, f.clock).handle(USER, "cuánto vendió Luis", "cuanto vendio luis"));
        assertTrue(say("Agrega al vendedor Luis Pérez").say().contains("Luis Pérez ya tiene su propio código"));
        say("agrega a la vendedora Ana");
        Sellers.Seller luis = sellers.find(USER, "luis");
        assertEquals("Luis Pérez", luis.name());

        Charge sale = f.gateway.createCharge(USER, 13_000L, "2 Torta");
        orders.record(sale, true, null, luis.id(), null, Map.of(torta, 2));
        assertTrue(say("¿cuánto vendió Luis hoy?").say().contains("todavía no tiene ventas"));
        f.gateway.simulateChargePaid(sale.id());
        String sold = say("¿cuánto vendió Luis hoy?").say();
        assertTrue(sold.contains("Luis Pérez vendió 130 pesos en 1 venta hoy"), sold);
        String team = say("ventas por vendedor").say();
        assertTrue(team.contains("Luis Pérez, 130 pesos en 1 venta") && team.contains("Ana, sin ventas"), team);
        assertTrue(say("cuánto vendió Pedro").say().contains("No tengo a nadie con ese nombre"));
        assertTrue(say("quita al vendedor Luis").say().contains("Quité a Luis Pérez"));
        assertEquals(1, sellers.list(USER).size());
    }

    @Test
    void aDepositLinkIsOpenedByVoice() {
        String r = say("Abre un anticipo de 100 pesos para corte de cabello").say();
        assertTrue(r.contains("anticipo de 100 pesos para corte de cabello"), r);
        Pools.Pool deposit = pools.list(USER).get(0);
        assertTrue(deposit.deposit());
        assertEquals(10_000L, deposit.fixedCentavos());
        // «Cobra 200 de anticipo» sigue siendo un cobro normal.
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, say("cobra 200 pesos por anticipo").state());
        assertEquals(1, pools.list(USER).size());
    }

    @Test
    void aDebtCanBePaidInParts() {
        say("apúntale 80 pesos a doña Mari");
        // Abono con código: se confirma como cualquier cobro y, al pagarse, baja solo ese monto.
        DialogReply r = say("cóbrale 50 pesos a doña Mari de su cuenta");
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, r.state());
        assertTrue(r.say().contains("50 pesos"), r.say());
        Charge charge = say("sí").charge();
        assertEquals("abono · doña Mari", charge.concept());
        f.gateway.simulateChargePaid(charge.id());
        assertEquals(3_000L, tabs.list(USER).get(0).balanceCentavos());

        // Abono en efectivo: baja al momento, sin cobro.
        String cash = say("doña Mari me abonó 10 pesos").say();
        assertTrue(cash.contains("abonó 10 pesos") && cash.contains("todavía te debe 20 pesos"), cash);
        assertTrue(say("cóbrale 500 pesos a doña Mari de su cuenta").say().contains("solo te debe 20 pesos"));
        assertTrue(say("abónale 20 a doña Mari").say().contains("ya no te debe nada"));
        assertTrue(tabs.list(USER).isEmpty());
    }
}
