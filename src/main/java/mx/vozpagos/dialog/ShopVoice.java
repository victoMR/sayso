package mx.vozpagos.dialog;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import mx.vozpagos.dialog.SideBooks.Outcome;
import mx.vozpagos.payments.CashSales;
import mx.vozpagos.payments.Catalog;
import mx.vozpagos.payments.DaySales;
import mx.vozpagos.payments.Orders;
import mx.vozpagos.payments.Pools;
import mx.vozpagos.payments.Sellers;
import mx.vozpagos.text.AmountParser;
import mx.vozpagos.text.Money;
import mx.vozpagos.text.TextNormalizer;

/**
 * Frases del día a día del negocio: existencias («me quedan 12 tortas»), pedidos por entregar, ventas por
 * vendedor y anticipos. Las leen solo las reglas, y ninguna mueve dinero.
 */
public class ShopVoice {

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;
    private static final int MAX_STOCK = 9_999;

    private static final Pattern STOCK_STOP = Pattern.compile("^(?:ya\\s+no\\s+cuentes|deja\\s+de\\s+contar|no\\s+cuentes)\\s+(.+)$");
    private static final Pattern STOCK_OUT = Pattern.compile(
            "^(?:ya\\s+)?(?:no\\s+(?:hay|tengo|quedan?)|se\\s+(?:me\\s+)?(?:acabo|acabaron|termino|terminaron|agoto|agotaron))"
                    + "\\s+(.+)$");
    private static final Pattern STOCK_ASK = Pattern.compile(
            "\\bcuant[oa]s?\\s+(.+?)\\s+(?:me\\s+)?(?:quedan?|hay|tengo)\\b");
    private static final Pattern STOCK_SET = Pattern.compile(
            "^(?:ya\\s+)?(?:solo\\s+|nada\\s+mas\\s+)?(?:me\\s+)?(?:quedan?|tengo|hay)\\s+(?:solo\\s+|nada\\s+mas\\s+)?"
                    + "(\\S+(?:\\s+y\\s+\\S+)?)\\s+(.+)$");

    private static final Pattern ORDERS = Pattern.compile(
            "\\b(?:que|cuantos|cuales)\\s+pedidos\\b|\\bpedidos\\s+(?:por\\s+entregar|pendientes|tengo|faltan)\\b");
    private static final Pattern DELIVERED = Pattern.compile(
            "^(?:ya\\s+)?(?:entregue|entrega|entregado|marca\\s+(?:como\\s+)?entregado)\\s+(?:el\\s+)?(?:pedido\\s+)?"
                    + "(?:numero\\s+)?(?:(\\d{1,3})|(?:de\\s+|a\\s+)?(.+))$");
    private static final Pattern DELIVERED_AFTER = Pattern.compile(
            "^(?:el\\s+)?pedido\\s+(?:numero\\s+)?(\\d{1,3})\\s+(?:ya\\s+)?(?:entregado|se\\s+entrego|esta\\s+entregado)$");
    /** «El pedido 3 está listo», «ya está listo el pedido de Ana»: avisa al cliente que pase por él. */
    private static final Pattern READY_AFTER = Pattern.compile(
            "^(?:avisa\\w*\\s+que\\s+)?(?:el\\s+)?pedido\\s+(?:numero\\s+)?(?:(\\d{1,3})|de\\s+(.+?))\\s+"
                    + "(?:ya\\s+)?(?:esta\\s+|quedo\\s+)?listo$");
    private static final Pattern READY = Pattern.compile(
            "^(?:avisa\\w*\\s+que\\s+)?(?:ya\\s+)?(?:esta\\s+|quedo\\s+)?listo\\s+(?:el\\s+)?pedido\\s+"
                    + "(?:numero\\s+)?(?:(\\d{1,3})|de\\s+(.+))$");

    private static final Pattern STORE_CLOSE = Pattern.compile("^(?:ya\\s+)?(?:cierra|cerrar|cierrame)\\s+(?:la|mi)\\s+tienda\\b.*$");
    private static final Pattern STORE_OPEN = Pattern.compile("^(?:ya\\s+)?(?:abre|abrir|abreme|reabre)\\s+(?:la|mi)\\s+tienda\\b.*$");
    private static final Pattern STORE_ASK = Pattern.compile(
            "\\besta\\s+(?:abierta|cerrada)\\s+(?:la|mi)\\s+tienda\\b|\\b(?:la|mi)\\s+tienda\\s+esta\\s+(?:abierta|cerrada)\\b");

    /** «Vendí 80 pesos en efectivo por tacos», «anota dos tortas en efectivo». Se lee de la frase original. */
    private static final Pattern CASH_ADD = Pattern.compile(
            "^\\W*(?:ya\\s+)?(?:vend[ií]|cobr[eé]|anota(?:me)?|ap[uú]nta(?:me)?|registra(?:me)?|me\\s+pagaron|me\\s+dieron"
                    + "|recib[ií])\\s+(.+?)\\s+en\\s+efectivo(?:\\s+(?:por|de)\\s+(.+?))?\\W*$", FLAGS);
    private static final Pattern CASH_UNDO = Pattern.compile(
            "^(?:borra|quita|deshaz|cancela|elimina)\\w*\\s+(?:la\\s+)?(?:ultima\\s+)?venta\\s+en\\s+efectivo$");
    private static final Pattern CASH_ASK = Pattern.compile(
            "\\bcuanto\\s+(?:llevo|vendi|tengo|hay|cobre|junte|entro)\\s+en\\s+efectivo\\b");

    private static final Pattern SELLER_ADD = Pattern.compile(
            "^\\W*(?:agrega|registra|anota|da\\s+de\\s+alta)\\w*\\s+(?:a\\s+|al\\s+)?(?:(?:el|la|un|una|mi)\\s+)?"
                    + "vendedora?\\s+(.+?)\\W*$", FLAGS);
    private static final Pattern SELLER_REMOVE = Pattern.compile(
            "^(?:quita|borra|elimina|da\\s+de\\s+baja)\\w*\\s+(?:a\\s+|al\\s+)?(?:(?:el|la|mi)\\s+)?vendedora?\\s+(.+)$");
    private static final Pattern TEAM = Pattern.compile(
            "\\bcuanto\\s+vendieron\\b|\\bventas?\\s+por\\s+vendedor|\\bmis\\s+vendedores\\b"
                    + "|\\bcuanto\\s+(?:vendio|lleva)\\s+cada\\s+(?:uno|quien|vendedor)");
    private static final Pattern SOLD = Pattern.compile(
            "\\bcuanto\\s+(vendio|ha\\s+vendido|lleva(?:\\s+vendido)?)\\s+(.+?)(?:\\s+(?:hoy|el\\s+dia\\s+de\\s+hoy))?$");

    /** «Abre un apartado de 100 pesos para corte de cabello». Se lee de la frase original. */
    private static final Pattern DEPOSIT = Pattern.compile(
            "^\\W*(?:abre|crea|haz|hazme|genera|arma|pon|nuevo)\\w*\\s+(?:un\\s+)?(?:link\\s+(?:de|para)\\s+)?"
                    + "(?:apartado|anticipo)\\s+(?:de\\s+)?(.+?)\\s+(?:para|por)\\s+(.+?)\\W*$", FLAGS);

    private final Catalog catalog;
    private final Orders orders;
    private final Sellers sellers;
    private final Pools pools;
    private final Clock clock;
    /** Ventas en efectivo; null si no se llevan: sus frases dejan de reconocerse. */
    private volatile CashSales cash;

    public void setCash(CashSales cash) {
        this.cash = cash;
    }

    public ShopVoice(Catalog catalog, Orders orders, Sellers sellers, Pools pools, Clock clock) {
        this.catalog = catalog;
        this.orders = orders;
        this.sellers = sellers;
        this.pools = pools;
        this.clock = clock;
    }

    /** @return qué responder, o null si la frase no es de estas */
    public Outcome handle(String accountId, String utterance, String text) {
        Outcome out = stock(accountId, text);
        if (out == null) {
            out = store(accountId, text);
        }
        if (out == null) {
            out = queue(accountId, text);
        }
        if (out == null) {
            out = team(accountId, utterance.strip(), text);
        }
        return out != null ? out : deposit(accountId, utterance.strip());
    }

    // ------------------------------------------------------------------ ventas en efectivo

    private LocalDate today() {
        return clock.instant().atZone(DaySales.MEXICO).toLocalDate();
    }

    private String cashToday(String accountId) {
        CashSales.Total t = cash.total(accountId, today());
        return t.count() == 0 ? "Hoy no llevas ventas en efectivo anotadas."
                : "Hoy llevas " + Money.spoken(t.centavos()) + " en efectivo, en " + t.count()
                        + (t.count() == 1 ? " venta." : " ventas.");
    }

    /**
     * Lo que se cobró en efectivo. Va antes que la libreta de fiado: «anota 80 en efectivo» no es una
     * deuda de alguien llamado «efectivo». No genera cobro ni pide confirmación: solo se anota.
     *
     * @return qué responder, o null si la frase no es de efectivo
     */
    public Outcome cash(String accountId, String utterance, String text) {
        CashSales ledger = cash;
        if (ledger == null) {
            return null;
        }
        if (CASH_ASK.matcher(text).find()) {
            return Outcome.say(cashToday(accountId));
        }
        if (CASH_UNDO.matcher(text).matches()) {
            CashSales.Sale last = ledger.last(accountId, today());
            if (last == null) {
                return Outcome.say("Hoy no tienes ventas en efectivo anotadas.");
            }
            ledger.remove(accountId, last.id());
            if (!last.lines().isEmpty()) {
                catalog.restock(accountId, last.lines());
            }
            return Outcome.say("Listo. Borré la venta en efectivo de " + Money.spoken(last.amountCentavos())
                    + (last.concept().isEmpty() ? "." : " por " + last.concept() + "."));
        }
        Matcher add = CASH_ADD.matcher(utterance.strip());
        if (!add.matches()) {
            return null;
        }
        String what = TextNormalizer.normalize(add.group(1));
        if (SideBooks.ONLY_AMOUNT.matcher(what).matches()) {
            OptionalLong amount = AmountParser.parseCentavos(add.group(1), true);
            if (amount.isPresent()) {
                CashSales.Sale sale = ledger.add(accountId, amount.getAsLong(), add.group(2), null);
                return Outcome.say("Anotado: " + Money.spoken(sale.amountCentavos()) + " en efectivo"
                        + (sale.concept().isEmpty() ? "" : " por " + sale.concept())
                        + ". No generé ningún cobro. " + cashToday(accountId));
            }
        }
        // «Vendí dos tortas en efectivo»: el total sale del catálogo y las tortas bajan de existencias.
        orders.settle(accountId);
        Catalog.Order order = catalog.fromSpeech(accountId, what);
        if (order == null) {
            return Outcome.say("¿Cuánto fue en efectivo? Dímelo así: vendí 80 pesos en efectivo.");
        }
        java.util.Map<String, Integer> lines = new java.util.LinkedHashMap<>();
        order.lines().forEach(l -> lines.put(l.product().id(), l.quantity()));
        CashSales.Sale sale = ledger.add(accountId, order.totalCentavos(), order.concept(), lines);
        catalog.sold(accountId, lines);
        return Outcome.say("Anotado: " + order.concept() + ", " + Money.spoken(sale.amountCentavos())
                + " en efectivo. No generé ningún cobro. " + cashToday(accountId));
    }

    // ------------------------------------------------------------------ abrir y cerrar la tienda

    private Outcome store(String accountId, String text) {
        if (STORE_CLOSE.matcher(text).matches()) {
            catalog.setOpen(accountId, false);
            return Outcome.say("Listo. Tu tienda quedó cerrada: quien la abra ve el menú, pero no puede pedir ni pagar. "
                    + "Para volver a vender di: abre la tienda.");
        }
        if (STORE_OPEN.matcher(text).matches()) {
            catalog.setOpen(accountId, true);
            return Outcome.say("Listo. Tu tienda está abierta y ya recibe pedidos.");
        }
        if (STORE_ASK.matcher(text).find()) {
            return Outcome.say(catalog.open(accountId) ? "Tu tienda está abierta." : "Tu tienda está cerrada.");
        }
        return null;
    }

    // ------------------------------------------------------------------ existencias

    private Outcome stock(String accountId, String text) {
        Matcher stop = STOCK_STOP.matcher(text);
        if (stop.find()) {
            Catalog.Product p = catalog.findByName(accountId, stop.group(1));
            if (p != null) {
                catalog.setStock(accountId, p.id(), null);
                return Outcome.say("Listo. Ya no llevo la cuenta de " + p.name() + ".");
            }
        }
        Matcher gone = STOCK_OUT.matcher(text);
        if (gone.find()) {
            Catalog.Product p = catalog.findByName(accountId, gone.group(1));
            if (p != null) {
                catalog.setStock(accountId, p.id(), 0);
                return Outcome.say("Listo. " + p.name() + " queda como agotado en tu tienda.");
            }
        }
        Matcher ask = STOCK_ASK.matcher(text);
        if (ask.find()) {
            Catalog.Product p = catalog.findByName(accountId, ask.group(1));
            if (p != null) {
                orders.settle(accountId);
                Integer left = catalog.list(accountId).stream().filter(x -> x.id().equals(p.id()))
                        .findFirst().map(Catalog.Product::stock).orElse(null);
                return Outcome.say(left == null ? "No llevo la cuenta de " + p.name()
                        + ". Dime cuántos te quedan y la empiezo."
                        : left == 0 ? p.name() + " está agotado." : "Te quedan " + left + " de " + p.name() + ".");
            }
        }
        Matcher set = STOCK_SET.matcher(text);
        if (set.find()) {
            Catalog.Product p = catalog.findByName(accountId, set.group(2));
            Integer count = count(set.group(1));
            if (p != null && count != null) {
                catalog.setStock(accountId, p.id(), count);
                return Outcome.say("Listo. Quedan " + count + " de " + p.name()
                        + ". Cada venta pagada los descuenta y, al llegar a cero, sale como agotado.");
            }
        }
        return null;
    }

    /** Un número entero de piezas: «12», «doce». Nada con centavos. */
    private static Integer count(String word) {
        if (word.matches("[0-9]{1,4}")) {
            return Integer.valueOf(word);
        }
        OptionalLong cents = AmountParser.parseCentavos(word, true);
        if (cents.isEmpty() || cents.getAsLong() % 100 != 0 || cents.getAsLong() / 100 > MAX_STOCK) {
            return null;
        }
        return (int) (cents.getAsLong() / 100);
    }

    // ------------------------------------------------------------------ pedidos por entregar

    private static String spoken(Orders.Entry e) {
        return "el " + e.number() + (e.name() == null ? "" : ", de " + e.name())
                + (e.place() == null ? "" : ", " + e.place()) + ": " + e.concept()
                + (e.note() == null ? "" : " (" + e.note() + ")");
    }

    private Outcome queue(String accountId, String text) {
        if (ORDERS.matcher(text).find()) {
            List<Orders.Entry> queue = orders.queue(accountId);
            if (queue.isEmpty()) {
                return Outcome.say("No tienes pedidos por entregar.");
            }
            return Outcome.say("Tienes " + queue.size() + (queue.size() == 1 ? " pedido" : " pedidos")
                    + " por entregar: " + queue.stream().limit(5).map(ShopVoice::spoken).collect(Collectors.joining("; "))
                    + (queue.size() > 5 ? "; y " + (queue.size() - 5) + " más." : "."));
        }
        Matcher readyAfter = READY_AFTER.matcher(text);
        Matcher readyBefore = READY.matcher(text);
        if (readyAfter.matches() || readyBefore.matches()) {
            Matcher m = readyAfter.matches() ? readyAfter : readyBefore;
            String n = m.group(1);
            String whose = m.group(2);
            List<Orders.Entry> found = orders.queue(accountId).stream().filter(e -> n != null
                    ? e.number() == Integer.parseInt(n)
                    : e.name() != null && TextNormalizer.normalize(e.name()).equals(whose)).toList();
            if (found.size() != 1) {
                return Outcome.say(found.isEmpty() ? "No encontré ese pedido entre los que faltan por entregar."
                        : "Hay más de un pedido a ese nombre. Dime su número.");
            }
            Orders.Entry e = found.get(0);
            boolean told = orders.ready(accountId, e.chargeId());
            return Outcome.say((told ? "Listo. Le avisé en su pantalla que pase por el pedido " : "Ya le había avisado del pedido ")
                    + e.number() + (e.name() == null ? "." : ", de " + e.name() + "."));
        }
        Matcher after = DELIVERED_AFTER.matcher(text);
        Matcher done = DELIVERED.matcher(text);
        String number;
        String name = null;
        if (after.matches()) {
            number = after.group(1);
        } else if (done.matches()) {
            number = done.group(1);
            name = done.group(2);
        } else {
            return null;
        }
        final String who = name;
        List<Orders.Entry> queue = orders.queue(accountId);
        List<Orders.Entry> match = queue.stream().filter(e -> number != null ? e.number() == Integer.parseInt(number)
                : e.name() != null && mx.vozpagos.text.TextNormalizer.normalize(e.name()).equals(who)).toList();
        if (match.size() == 1) {
            orders.deliver(accountId, match.get(0).chargeId());
            return Outcome.say("Listo. Entregado el pedido " + match.get(0).number()
                    + (match.get(0).name() == null ? "." : ", de " + match.get(0).name() + "."));
        }
        // Solo se contesta si la frase hablaba de un pedido; «entrega» puede querer decir otra cosa.
        if (text.contains("pedido")) {
            return Outcome.say(match.isEmpty() ? "No encontré ese pedido entre los que faltan por entregar."
                    : "Hay más de un pedido a ese nombre. Dime su número.");
        }
        return null;
    }

    // ------------------------------------------------------------------ vendedores

    private String sales(String accountId, Sellers.Seller seller, LocalDate today) {
        List<Orders.Entry> sold = orders.soldBy(accountId, seller.id(), today);
        long total = sold.stream().mapToLong(Orders.Entry::amountCentavos).sum();
        return sold.isEmpty() ? "sin ventas" : Money.spoken(total) + " en " + sold.size()
                + (sold.size() == 1 ? " venta" : " ventas");
    }

    private Outcome team(String accountId, String utterance, String text) {
        Matcher add = SELLER_ADD.matcher(utterance);
        if (add.matches()) {
            Sellers.Seller seller = sellers.add(accountId, add.group(1));
            return Outcome.say("Listo. " + seller.name() + " ya tiene su propio código: está en Cobrar, en Productos. "
                    + "Lo que le paguen ahí queda a su nombre.");
        }
        List<Sellers.Seller> all = sellers.list(accountId);
        if (all.isEmpty()) {
            return null;
        }
        Matcher remove = SELLER_REMOVE.matcher(text);
        if (remove.find()) {
            Sellers.Seller seller = sellers.find(accountId, remove.group(1));
            if (seller == null) {
                return Outcome.say("No tengo a nadie con ese nombre entre tus vendedores.");
            }
            sellers.remove(accountId, seller.id());
            return Outcome.say("Listo. Quité a " + seller.name() + ". Su código ya no suma ventas a su nombre.");
        }
        LocalDate today = clock.instant().atZone(DaySales.MEXICO).toLocalDate();
        if (TEAM.matcher(text).find()) {
            return Outcome.say("Hoy: " + all.stream().map(s -> s.name() + ", " + sales(accountId, s, today))
                    .collect(Collectors.joining("; ")) + ".");
        }
        Matcher sold = SOLD.matcher(text);
        if (sold.find()) {
            Sellers.Seller seller = sellers.find(accountId, sold.group(2));
            if (seller != null) {
                String s = sales(accountId, seller, today);
                return Outcome.say(s.equals("sin ventas") ? seller.name() + " todavía no tiene ventas hoy."
                        : seller.name() + " vendió " + s + " hoy.");
            }
            if (sold.group(1).equals("vendio")) {
                return Outcome.say("No tengo a nadie con ese nombre entre tus vendedores.");
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ anticipos

    private Outcome deposit(String accountId, String utterance) {
        Matcher m = DEPOSIT.matcher(utterance);
        if (!m.matches()) {
            return null;
        }
        OptionalLong amount = AmountParser.parseCentavos(m.group(1), true);
        if (amount.isEmpty()) {
            return Outcome.say("¿De cuánto es el anticipo? Dímelo así: abre un anticipo de 100 pesos para corte de cabello.");
        }
        Pools.Pool deposit = pools.createDeposit(accountId, m.group(2), amount.getAsLong());
        return Outcome.say("Listo. Abrí el anticipo de " + Money.spoken(deposit.fixedCentavos()) + " para "
                + deposit.title() + ". Comparte su link: está en Cobrar, en Anticipo.");
    }
}
