package mx.vozpagos.dialog;

import java.util.List;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.Pools;
import mx.vozpagos.payments.Tabs;
import mx.vozpagos.text.AmountParser;
import mx.vozpagos.text.Money;
import mx.vozpagos.text.TextNormalizer;

/**
 * Frases de la libreta de fiado y de las cooperachas. Las leen solo las reglas: ningún modelo de lenguaje
 * decide cuánto debe alguien ni cuánto se cobra.
 *
 * <p>Apuntar una deuda no mueve dinero y no pide confirmación. Cobrarla sí: devuelve el monto para que el
 * motor del diálogo lo lea y lo confirme como cualquier cobro.
 */
public class SideBooks {

    /**
     * @param say            lo que se responde, o null si lo que sigue es confirmar un cobro
     * @param chargeCentavos cobro que hay que leer y confirmar, o null
     * @param tabId          cuenta de fiado que ese cobro salda, o null
     */
    public record Outcome(String say, Long chargeCentavos, String chargeConcept, String tabId) {
        static Outcome say(String text) {
            return new Outcome(text, null, null, null);
        }
    }

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;
    /** «Apúntale 50 pesos a doña Mari por refrescos», «fíale 80 a Luis». Se lee de la frase original. */
    private static final Pattern ADD = Pattern.compile(
            "^\\W*(?:ap[uú]nta(?:le|me|selo|selos)?|anota(?:le)?|f[ií]a(?:le)?|c[aá]rga(?:le)?)\\s+(.+?)\\s+"
                    + "(?:a|en)\\s+(?:la\\s+cuenta\\s+de\\s+)?(.+?)(?:\\s+por\\s+.+)?$", FLAGS);
    private static final Pattern CHARGE = Pattern.compile(
            "^cobr\\w*\\s+(?:(?:lo\\s+que\\s+(?:me\\s+)?debe|el\\s+fiado|la\\s+cuenta|su\\s+cuenta|todo)\\s+)?"
                    + "(?:a|al|de)\\s+(.+)$");
    /** «Cóbrale 50 a doña Mari de su cuenta»: un abono con código; el resto sigue apuntado. */
    private static final Pattern PARTIAL = Pattern.compile(
            "^cobr\\w*\\s+(.+?)\\s+(?:a|al)\\s+(.+?)\\s+(?:de\\s+su\\s+cuenta|de\\s+lo\\s+que\\s+(?:me\\s+)?debe"
                    + "|del?\\s+(?:su\\s+)?fiado|a\\s+cuenta|de\\s+abono)$");
    /** «Doña Mari me abonó 50», «abónale 50 a doña Mari»: lo dio en efectivo. */
    private static final Pattern ABONO_BY = Pattern.compile("^(.+?)\\s+(?:ya\\s+)?(?:me\\s+)?abono\\s+(.+)$");
    private static final Pattern ABONO_TO = Pattern.compile(
            "^abon\\w*\\s+(.+?)\\s+(?:a|al|en)\\s+(?:la\\s+cuenta\\s+de\\s+)?(.+)$");
    /** «Mándale su cuenta a doña Mari»: deja listo el link donde ella ve lo que debe y paga. */
    private static final Pattern SHARE = Pattern.compile(
            "^(?:manda|envia|comparte|pasa)\\w*\\s+(?:su|la)\\s+cuenta\\s+(?:a|al|de|con)\\s+(.+)$");
    private static final Pattern OWES = Pattern.compile("\\b(?:cuanto|que)\\s+(?:me\\s+)?debe\\s+(.+)$");
    private static final Pattern LIST = Pattern.compile(
            "\\b(?:quien(?:es)?\\s+me\\s+deben?|cuanto\\s+me\\s+deben|mi\\s+libreta|la\\s+libreta|los\\s+fiados"
                    + "|lista\\s+de\\s+fiados?|que\\s+tengo\\s+fiado)\\b");
    private static final Pattern PAID_CASH = Pattern.compile(
            "^(?:(.+?)\\s+ya\\s+(?:me\\s+)?pago(?:\\s+.*)?|(?:borra|salda|liquida|cierra)\\w*\\s+"
                    + "(?:la\\s+cuenta\\s+de\\s+|el\\s+fiado\\s+de\\s+|a\\s+)(.+))$");
    /** «Junta 1,500 para el regalo de Ana», «abre una cooperacha de 800 para la carne asada». */
    private static final Pattern POOL_WORD = Pattern.compile(
            "\\b(?:junta\\w*|juntemos|reun\\w*|cooperacha|coperacha|colecta|vaquita)\\b");
    private static final Pattern POOL = Pattern.compile("^(.*?)\\s+para\\s+(.+)$", FLAGS);
    /** La frase es solo un monto: cifras o números con letra, con o sin «pesos». */
    private static final String NUMBER =
            "(?:un|uno|una|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez|once|doce|trece|catorce|quince"
                    + "|dieci\\w+|veinte|veinti\\w+|treinta|cuarenta|cincuenta|sesenta|setenta|ochenta|noventa"
                    + "|cien|ciento|\\w+cientos|quinientos|mil|medio|y|[0-9][0-9.,]*)";
    static final Pattern ONLY_AMOUNT = Pattern.compile(
            NUMBER + "(?:\\s+" + NUMBER + ")*(?:\\s+(?:pesos?|varos?|mxn))?(?:\\s+con\\s+.+)?");
    private static final Pattern MONEY = Pattern.compile("\\b(?:pesos?|varos|mxn)\\b|[0-9]");

    private final Tabs tabs;
    private final Pools pools;
    /** Existencias, pedidos, vendedores y anticipos; null si no están. */
    private volatile ShopVoice shop;

    public void setShop(ShopVoice shop) {
        this.shop = shop;
    }

    /** Cualquiera de los dos puede ser null: sus frases dejan de reconocerse. */
    public SideBooks(Tabs tabs, Pools pools) {
        this.tabs = tabs;
        this.pools = pools;
    }

    /**
     * @param utterance la frase como se dijo (con acentos, para conservar los nombres)
     * @param text      la misma frase normalizada
     * @return qué responder, o null si la frase no es de la libreta ni de una cooperacha
     */
    public Outcome handle(String accountId, String utterance, String text) {
        ShopVoice desk = shop;
        // Efectivo va primero: «anota 80 en efectivo» no es fiado.
        Outcome out = desk == null ? null : desk.cash(accountId, utterance, text);
        if (out == null && tabs != null) {
            out = fiado(accountId, utterance.strip(), text);
        }
        if (out == null && pools != null) {
            out = pool(accountId, utterance.strip(), text);
        }
        return out != null || desk == null ? out : desk.handle(accountId, utterance, text);
    }

    private Outcome fiado(String accountId, String utterance, String text) {
        Matcher add = ADD.matcher(utterance);
        if (add.matches()) {
            // Solo un monto en pesos: «apúntale dos refrescos» no debe apuntarse como dos pesos.
            String said = TextNormalizer.normalize(add.group(1));
            boolean money = ONLY_AMOUNT.matcher(said).matches();
            OptionalLong amount = money ? AmountParser.parseCentavos(add.group(1), true) : OptionalLong.empty();
            if (amount.isEmpty()) {
                return Outcome.say("¿Cuánto le apunto? Dímelo en pesos, por ejemplo: apúntale 50 pesos a doña Mari.");
            }
            if (amount.isPresent()) {
                Tabs.Tab tab = tabs.add(accountId, add.group(2), amount.getAsLong());
                return Outcome.say(tab.balanceCentavos() == amount.getAsLong()
                        ? "Listo. " + tab.name() + " te debe " + Money.spoken(tab.balanceCentavos()) + "."
                        : "Listo. Con esto, " + tab.name() + " ya te debe " + Money.spoken(tab.balanceCentavos()) + ".");
            }
        }
        Matcher share = SHARE.matcher(text);
        if (share.matches()) {
            Tabs.Tab tab = tabs.find(accountId, share.group(1));
            if (tab == null) {
                return Outcome.say("No tengo una cuenta a ese nombre en la libreta.");
            }
            tabs.share(accountId, tab.id());
            return Outcome.say("Listo. El link de la cuenta de " + tab.name() + " está en Cobrar, en Fiado: toca "
                    + "«Mandar su cuenta» y compártelo. Ahí ve lo que debe y paga o abona. Yo no envío mensajes.");
        }
        if (LIST.matcher(text).find()) {
            List<Tabs.Tab> all = tabs.list(accountId);
            if (all.isEmpty()) {
                return Outcome.say("Nadie te debe. Para apuntar algo di, por ejemplo: apúntale 50 pesos a doña Mari.");
            }
            long total = all.stream().mapToLong(Tabs.Tab::balanceCentavos).sum();
            return Outcome.say("Te deben " + Money.spoken(total) + " entre " + all.size()
                    + (all.size() == 1 ? " persona: " : " personas: ")
                    + all.stream().limit(6).map(t -> t.name() + ", " + Money.spoken(t.balanceCentavos()))
                            .collect(Collectors.joining("; "))
                    + (all.size() > 6 ? "; y " + (all.size() - 6) + " más." : "."));
        }
        Matcher owes = OWES.matcher(text);
        if (owes.find()) {
            Tabs.Tab tab = tabs.find(accountId, owes.group(1));
            return tab == null ? null
                    : Outcome.say(tab.name() + " te debe " + Money.spoken(tab.balanceCentavos()) + ".");
        }
        Matcher partial = PARTIAL.matcher(text);
        if (partial.find() && ONLY_AMOUNT.matcher(partial.group(1)).matches()) {
            Tabs.Tab tab = tabs.find(accountId, partial.group(2));
            OptionalLong amount = AmountParser.parseCentavos(partial.group(1), true);
            if (tab != null && amount.isPresent()) {
                if (amount.getAsLong() > tab.balanceCentavos()) {
                    return Outcome.say(tab.name() + " solo te debe " + Money.spoken(tab.balanceCentavos()) + ".");
                }
                return new Outcome(null, amount.getAsLong(), partialConceptFor(tab), tab.id());
            }
        }
        Matcher by = ABONO_BY.matcher(text);
        Matcher to = ABONO_TO.matcher(text);
        String who = to.matches() ? to.group(2) : by.matches() ? by.group(1) : null;
        String howMuch = who == null ? null : to.matches() ? to.group(1) : by.group(2);
        if (who != null && ONLY_AMOUNT.matcher(howMuch).matches()) {
            Tabs.Tab tab = tabs.find(accountId, who);
            OptionalLong amount = AmountParser.parseCentavos(howMuch, true);
            if (tab != null && amount.isPresent()) {
                if (amount.getAsLong() > tab.balanceCentavos()) {
                    return Outcome.say(tab.name() + " solo te debe " + Money.spoken(tab.balanceCentavos()) + ".");
                }
                Tabs.Tab left = tabs.pay(accountId, tab.id(), amount.getAsLong());
                return Outcome.say("Listo. " + tab.name() + " abonó " + Money.spoken(amount.getAsLong())
                        + (left == null ? "; con eso ya no te debe nada."
                                : "; todavía te debe " + Money.spoken(left.balanceCentavos()) + "."));
            }
        }
        Matcher charge = CHARGE.matcher(text);
        if (charge.find() && !MONEY.matcher(text).find()) {
            Tabs.Tab tab = tabs.find(accountId, charge.group(1));
            if (tab != null) {
                return new Outcome(null, tab.balanceCentavos(), conceptFor(tab), tab.id());
            }
        }
        Matcher cash = PAID_CASH.matcher(text);
        if (cash.find()) {
            Tabs.Tab tab = tabs.find(accountId, cash.group(1) != null ? cash.group(1) : cash.group(2));
            if (tab != null) {
                tabs.clear(accountId, tab.id());
                return Outcome.say("Listo. Cerré la cuenta de " + tab.name() + ": ya no te debe nada.");
            }
        }
        return null;
    }

    private Outcome pool(String accountId, String utterance, String text) {
        if (!POOL_WORD.matcher(text).find()) {
            return null;
        }
        Matcher m = POOL.matcher(utterance);
        if (!m.matches()) {
            return null;
        }
        OptionalLong goal = AmountParser.parseCentavos(m.group(1), false);
        if (goal.isEmpty()) {
            return Outcome.say("¿De cuánto es la meta? Dímelo así: junta 1,500 pesos para el regalo de Ana.");
        }
        Pools.Pool pool = pools.create(accountId, m.group(2), goal.getAsLong());
        return Outcome.say("Listo. Abrí la cooperacha para " + pool.title() + ", con meta de "
                + Money.spoken(pool.goalCentavos()) + ". Comparte su link: está en Cobrar, en Cooperacha.");
    }

    public static String conceptFor(Tabs.Tab tab) {
        String concept = "fiado · " + tab.name();
        return concept.length() > 40 ? concept.substring(0, 40) : concept;
    }

    public static String partialConceptFor(Tabs.Tab tab) {
        String concept = "abono · " + tab.name();
        return concept.length() > 40 ? concept.substring(0, 40) : concept;
    }

    /** El cobro confirmado queda ligado a la cuenta: cuando se pague, la deuda baja sola. */
    public void attach(String accountId, String tabId, Charge charge) {
        if (tabs != null && tabId != null) {
            tabs.attach(accountId, tabId, charge);
        }
    }

    /** Para pruebas y para no repetir la normalización fuera. */
    static String normalized(String utterance) {
        return TextNormalizer.normalize(utterance);
    }
}
