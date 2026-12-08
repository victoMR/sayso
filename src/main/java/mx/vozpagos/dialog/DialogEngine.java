package mx.vozpagos.dialog;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import mx.vozpagos.payments.RecurringCharges;
import mx.vozpagos.payments.RecurringCharges.Recurring;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.stream.Collectors;
import mx.vozpagos.config.Settings;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.Contact;
import mx.vozpagos.payments.DaySales;
import mx.vozpagos.payments.PaymentException;
import mx.vozpagos.payments.PaymentGateway;
import mx.vozpagos.payments.TransferReceipt;
import mx.vozpagos.security.ConfirmationResult;
import mx.vozpagos.security.ConfirmationService;
import mx.vozpagos.security.FraudShield;
import mx.vozpagos.security.PendingOperation;
import mx.vozpagos.text.AmountParser;
import mx.vozpagos.text.Money;
import mx.vozpagos.text.TextNormalizer;

/**
 * Motor de diálogo determinista (máquina de estados) sobre texto en español.
 *
 * <p>Este motor NUNCA mueve dinero: solo consulta saldo y contactos, crea cobros (que no mueven
 * dinero) y, para transferencias, pide a {@link ConfirmationService} una operación pendiente.
 * La transferencia la ejecuta {@link ConfirmationService} cuando la voz del titular se verifica.
 *
 * <p>Para entender la frase puede usar un {@link IntentInterpreter} (un modelo de lenguaje): la IA propone,
 * estas reglas deciden y la voz autoriza. Si el intérprete falla o no está seguro, se usan las reglas.
 * «Cancelar» nunca depende de la IA.
 */
public class DialogEngine {

    public static final int MAX_UTTERANCE_CHARS = 300;

    private static final String HELP_TEXT = "Puedes decir: cobra 150 pesos por tacos, ¿cuánto vendí hoy?, "
            + "apúntale 80 a doña Mari, ¿cuál es mi saldo? o transfiere 200 pesos a Juan. "
            + "Para detener cualquier operación di: cancelar.";
    private static final String ABOUT_TEXT = "Soy SaySo, tu asistente para cobrar con CoDi. Me dices cuánto y te "
            + "muestro el código QR para que tu cliente pague desde su banco. También llevo tu fiado, las "
            + "cooperachas y las ventas del día. Pregúntame, por ejemplo: ¿cuánto vendí hoy?";
    // Charla básica, ya normalizada (sin acentos ni mayúsculas): quién es el asistente, saludos y gracias.
    private static final Pattern ABOUT = Pattern.compile("^(hola )?(quien|que) (eres|es)( tu)?( eres)?$|"
            + "^(hola )?como te llamas$|^cual es tu nombre$|^(para )?que sirves$|^que haces$|^que eres( tu)?$|"
            + "^quien te (hizo|creo)$|^presentate$|^de que se trata( esto)?$|^que es (esto|saysoo?)$");
    private static final Pattern GREETING = Pattern.compile(
            "^(hola|hey|buenas|buenos dias|buenas tardes|buenas noches|que tal)( (asistente|saysoo?))?$");
    private static final Pattern THANKS = Pattern.compile("^(muchas )?gracias( asistente)?$|^ok gracias$");
    private static final Set<Intent> DESK = EnumSet.of(Intent.SALES, Intent.PENDING_CHARGES, Intent.CLOSE_DAY);
    private static final int MAX_SPOKEN_ITEMS = 4;
    private static final Set<String> CHOICE_FILLERS = Set.of("a", "al", "el", "la", "de", "es", "para", "con");
    private static final int MAX_CANDIDATES = 4;

    private final PaymentGateway gateway;
    private final ConfirmationService confirmations;
    private final Settings settings;
    /** Intérpretes en orden de preferencia; si ninguno responde, deciden las reglas. */
    private final List<IntentInterpreter> interpreters;

    private static final Set<DialogState> TRANSFER_STEPS = EnumSet.of(DialogState.AWAITING_CONTACT,
            DialogState.AWAITING_CONTACT_CHOICE, DialogState.AWAITING_AMOUNT);
    private static final Set<DialogState> CHARGE_STEPS = EnumSet.of(DialogState.AWAITING_CHARGE_AMOUNT,
            DialogState.AWAITING_CHARGE_CONFIRMATION);
    private static final int HISTORY_LOOKUP = 20;
    private static final int RISK_HISTORY = 200;
    private final FraudShield shield;
    private final Clock clock;
    private final Insights insights;
    private final RecurringCharges recurring;
    private static final Set<Intent> RECURRING = EnumSet.of(Intent.RECURRING_LIST, Intent.RECURRING_CANCEL,
            Intent.RECURRING_RUN);
    /** Órdenes que las reglas reconocen sin duda y no necesitan a la IA. */
    private static final Set<Intent> RULES_FIRST = EnumSet.of(Intent.CANCEL, Intent.RECURRING_LIST,
            Intent.RECURRING_CANCEL, Intent.RECURRING_RUN);
    private static final Pattern WANTS_RECURRING = Pattern.compile("\\b(recurrentes?|programa\\w*|automatic\\w*)\\b");
    private static final Pattern NO_SPECIFICS = Pattern.compile("(recurrentes?|programad[oa]s?|automatic[oa]s?"
            + "|semanal(es)?|mensual(es)?|quincenal(es)?|diari[oa]s?)$");
    private static final String[] MONTHS = {"enero", "febrero", "marzo", "abril", "mayo", "junio", "julio",
            "agosto", "septiembre", "octubre", "noviembre", "diciembre"};
    /**
     * Un celular: diez dígitos seguidos o separados por espacios, puntos o guiones, que no sean una
     * cantidad («5512345678 pesos» es dinero, no un número).
     */
    private static final Pattern PHONE = Pattern.compile(
            "(?<![0-9])(?:[0-9][ .-]?){9}[0-9](?![0-9])(?!\\s*(?:pesos|varos|mxn)\\b)", Pattern.CASE_INSENSITIVE);
    private static final String PHONE_MARK = "zzcelzz";
    private static final Pattern PHONE_PHRASE = Pattern.compile(
            "(?:\\bal?\\s+)?(?:(?:el\\s+|su\\s+)?(?:celular|cel|telefono|numero|whatsapp)\\s+)*" + PHONE_MARK);
    /** «Mándale un link de 300», «cobra 300 con link», «mejor por liga». Se retira de la frase. */
    private static final Pattern LINK_PHRASE = Pattern.compile(
            "(?:\\b(?:mejor|que sea|por|con|en|manda\\w*|envia\\w*|genera\\w*|haz\\w*|crea\\w*|dame|saca\\w*"
                    + "|quiero)\\s+)*(?:(?:un|una|el|la)\\s+)?\\b(?:link|liga|enlace)\\b(?:\\s+de\\s+(?:cobro|pago))?"
                    + "(?:\\s+(?:de|por)(?=\\s+[0-9]))?");
    /** «Divide 600 entre 3», «reparte la cuenta de 900 entre cuatro». */
    private static final Pattern SPLIT = Pattern.compile(
            "\\b(?:divid\\w*|reparte\\w*|repart\\w*)\\b(.*?)\\bentre\\s+(?:los\\s+|las\\s+)?([a-z0-9]+)(.*)");
    private static final Map<String, Integer> PEOPLE = Map.ofEntries(Map.entry("dos", 2), Map.entry("tres", 3),
            Map.entry("cuatro", 4), Map.entry("cinco", 5), Map.entry("seis", 6), Map.entry("siete", 7),
            Map.entry("ocho", 8), Map.entry("nueve", 9), Map.entry("diez", 10));
    /** «con 10 por ciento de propina», «más propina del 15», «con propina» (10 si no dice cuánto). */
    private static final Pattern TIP = Pattern.compile(
            "\\b(?:(?:con|mas|y)\\s+)?(?:(?:el|un|una)\\s+)?(?:([a-z0-9]+)\\s+(?:por\\s+ciento\\s+)?(?:de\\s+)?propina"
                    + "|propina(?:\\s+(?:de|del)\\s+(?:el\\s+)?([a-z0-9]+)(?:\\s+por\\s+ciento)?)?)");
    private static final Map<String, Integer> TIPS = Map.of("cinco", 5, "diez", 10, "doce", 12, "quince", 15,
            "dieciocho", 18, "veinte", 20, "veinticinco", 25, "treinta", 30);
    /** «entre 4 contándome», «yo ya pagué»: quien cobra es parte de la cuenta. */
    private static final Pattern MINE = Pattern.compile(
            "\\b(?:contandome|conmigo|incluyendome|incluido yo|(?:yo\\s+)?ya\\s+pague(?:\\s+(?:todo|la cuenta|mi parte))?)\\b");
    /** «Agrega el producto café de olla a 35 pesos». Se lee de la frase original para conservar acentos. */
    private static final Pattern ADD_PRODUCT = Pattern.compile(
            "^\\W*(?:agrega\\w*|añade\\w*|anade\\w*|nuevo|crea\\w*|registra\\w*|guarda\\w*|pon\\w*)\\s+"
                    + "(?:(?:un|el|al|como)\\s+)?(?:nuevo\\s+)?producto\\s+(.+)\\s+(?:a|de|en|por)\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern REMOVE_PRODUCT = Pattern.compile(
            "^(?:quita\\w*|borra\\w*|elimina\\w*)\\s+(?:el\\s+|la\\s+|al\\s+)?producto\\s+(.+)$");
    private static final Pattern LIST_PRODUCTS = Pattern.compile(
            "\\b(?:que productos (?:tengo|vendo|hay)|(?:mis|los) productos|mi catalogo|el catalogo)\\b");
    /** Un carrito dictado: «cobra dos cafés y un pan». Con «pesos» o «por» ya es un cobro normal. */
    private static final Pattern CART = Pattern.compile("^(?:cobr\\w*|vend\\w*|son|llevan?|se llevan?)\\b");
    private static final Pattern NOT_CART = Pattern.compile("\\b(?:pesos?|varos|mxn|por)\\b");
    /** Cuánto dura la propuesta de un aviso: pasado ese tiempo, un «sí» suelto ya no la acepta. */
    private static final Duration OFFER_TTL = Duration.ofMinutes(2);

    /** Catálogo de productos del negocio; sin él, las frases de productos no se reconocen. */
    private volatile mx.vozpagos.payments.Catalog catalog;

    public void setCatalog(mx.vozpagos.payments.Catalog catalog) {
        this.catalog = catalog;
    }

    /** A quién avisar de un carrito dictado ya cobrado (para descontar existencias cuando se pague). */
    private volatile java.util.function.BiConsumer<Charge, java.util.Map<String, Integer>> cartListener;

    public void setCartListener(java.util.function.BiConsumer<Charge, java.util.Map<String, Integer>> listener) {
        this.cartListener = listener;
    }

    /** Ventas anotadas en efectivo; se dicen aparte de lo cobrado con CoDi. */
    private volatile mx.vozpagos.payments.CashSales cash;

    public void setCash(mx.vozpagos.payments.CashSales cash) {
        this.cash = cash;
    }

    /** Libreta de fiado y cooperachas; sin ellas, sus frases no se reconocen. */
    private volatile SideBooks books;

    public void setBooks(SideBooks books) {
        this.books = books;
    }

    /** «Apúntale 50 a doña Mari», «cóbrale a doña Mari», «junta 1,500 para el regalo». */
    private DialogReply tryBooks(DialogSession session, String text, String utterance) {
        SideBooks side = books;
        if (side == null || session.state != DialogState.IDLE) {
            return null;
        }
        SideBooks.Outcome out = side.handle(session.userId(), utterance, text);
        if (out == null) {
            return null;
        }
        session.understoodBy = "reglas";
        if (out.chargeCentavos() == null) {
            return reply(session, out.say());
        }
        // Cobrar lo fiado es un cobro: se lee completo y se confirma como cualquier otro.
        session.reset();
        session.amountCentavos = out.chargeCentavos();
        session.concept = out.chargeConcept();
        session.tabId = out.tabId();
        return advanceCharge(session);
    }

    public DialogEngine(PaymentGateway gateway, ConfirmationService confirmations, Settings settings) {
        this(gateway, confirmations, settings, List.of());
    }

    public DialogEngine(PaymentGateway gateway, ConfirmationService confirmations, Settings settings,
                        IntentInterpreter interpreter) {
        this(gateway, confirmations, settings,
                interpreter == null || interpreter == IntentInterpreter.NONE ? List.of() : List.of(interpreter));
    }

    public DialogEngine(PaymentGateway gateway, ConfirmationService confirmations, Settings settings,
                        List<IntentInterpreter> interpreters) {
        this(gateway, confirmations, settings, interpreters, FraudShield.DISABLED);
    }

    public DialogEngine(PaymentGateway gateway, ConfirmationService confirmations, Settings settings,
                        List<IntentInterpreter> interpreters, FraudShield shield) {
        this(gateway, confirmations, settings, interpreters, shield, Clock.systemUTC());
    }

    public DialogEngine(PaymentGateway gateway, ConfirmationService confirmations, Settings settings,
                        List<IntentInterpreter> interpreters, FraudShield shield, Clock clock) {
        this(gateway, confirmations, settings, interpreters, shield, clock, null);
    }

    public DialogEngine(PaymentGateway gateway, ConfirmationService confirmations, Settings settings,
                        List<IntentInterpreter> interpreters, FraudShield shield, Clock clock,
                        Insights insights) {
        this(gateway, confirmations, settings, interpreters, shield, clock, insights,
                new RecurringCharges(gateway, clock));
    }

    /** @param insights avisos que se adelantan, o null para no dar ninguno */
    public DialogEngine(PaymentGateway gateway, ConfirmationService confirmations, Settings settings,
                        List<IntentInterpreter> interpreters, FraudShield shield, Clock clock,
                        Insights insights, RecurringCharges recurring) {
        this.recurring = recurring;
        this.insights = insights;
        this.clock = clock;
        this.gateway = gateway;
        this.confirmations = confirmations;
        this.settings = settings;
        this.interpreters = List.copyOf(interpreters);
        this.shield = shield;
    }

    /** Cadena de intérpretes, por ejemplo «groq, claude, reglas». */
    public String interpreterName() {
        List<String> names = new ArrayList<>();
        interpreters.forEach(i -> names.add(i.name()));
        names.add("reglas");
        return String.join(", ", names);
    }

    /**
     * Apertura de la conversación. La persona habla primero: no hay saludo ni texto de relleno (el saldo ya está
     * a la vista). El asistente solo abre si tiene algo concreto de esta persona que avisar, como una costumbre o
     * un pago; si no, la respuesta va sin texto.
     */
    public DialogReply start(DialogSession session) {
        synchronized (session) {
            try {
                gateway.balanceCentavos(session.userId()); // si la pasarela no responde, se dice aquí y no después
                // Los cobros que ya estaban pagados al abrir no son noticia.
                for (Insights.Insight i : currentInsights(session)) {
                    if (i.kind() == Insights.Kind.PAYMENT_RECEIVED) {
                        session.deliveredInsights.add(i.key());
                    }
                }
                Insights.Insight first = deliver(session);
                return reply(session, first == null ? "" : first.text());
            } catch (PaymentException e) {
                return reply(session, "Por ahora no pude consultar tu saldo. " + e.getMessage());
            }
        }
    }

    /**
     * Siguiente aviso que la persona todavía no ha escuchado en esta sesión, si hay alguno. Solo se da
     * cuando no hay nada en curso: un aviso nunca interrumpe un envío ni un cobro.
     */
    public Optional<Insights.Insight> nextInsight(DialogSession session) {
        synchronized (session) {
            if (session.state != DialogState.IDLE) {
                return Optional.empty();
            }
            return Optional.ofNullable(deliver(session));
        }
    }

    private List<Insights.Insight> currentInsights(DialogSession session) {
        if (insights == null) {
            return List.of();
        }
        try {
            return insights.current(session.userId());
        } catch (RuntimeException e) {
            return List.of(); // sin datos (por ejemplo, pasarela sin historial): no hay avisos
        }
    }

    private Insights.Insight deliver(DialogSession session) {
        session.insight = null;
        for (Insights.Insight i : currentInsights(session)) {
            if (session.deliveredInsights.add(i.key())) {
                session.insight = i;
                session.offer = i.offer();
                session.offerAt = clock.instant();
                return i;
            }
        }
        return null;
    }

    /** Procesa una frase del usuario (ya transcrita a texto). */
    public DialogReply handle(DialogSession session, String utterance) {
        synchronized (session) {
            if (utterance == null || utterance.isBlank()) {
                return reply(session, "No te escuché. ¿Me lo repites?");
            }
            if (utterance.length() > MAX_UTTERANCE_CHARS) {
                return reply(session, "Eso fue muy largo. Dímelo en una frase corta, por favor.");
            }
            // Un celular dicho en la frase lo leen las reglas y se retira antes de todo lo demás: no se
            // confunde con el monto, y ni el intérprete ni el historial llegan a verlo.
            Matcher phone = PHONE.matcher(utterance);
            session.turnPhone = null;
            String spoken = utterance.strip();
            String text;
            if (phone.find()) {
                session.turnPhone = phone.group().replaceAll("[^0-9]", "");
                spoken = phone.replaceFirst("(celular)").strip();
                text = PHONE_PHRASE.matcher(TextNormalizer.normalize(phone.replaceFirst(" " + PHONE_MARK + " ")))
                        .replaceAll(" ").replace(PHONE_MARK, " ").replaceAll("\\s+", " ").strip();
            } else {
                text = TextNormalizer.normalize(utterance);
            }
            // Lo mismo con «link»: lo leen las reglas, porque «mándale un link» suena a envío y es un cobro.
            Matcher link = LINK_PHRASE.matcher(text);
            session.turnLink = link.find();
            boolean onlyLink = false;
            if (session.turnLink) {
                String rest = (text.substring(0, link.start()) + " " + text.substring(link.end()))
                        .replaceAll("\\s+", " ").strip();
                onlyLink = rest.isEmpty();
                text = onlyLink || CHARGE_STEPS.contains(session.state) || rest.startsWith("cobr") ? rest
                        : "cobra " + rest;
                spoken = text;
            }
            if (text.isEmpty() && session.turnPhone == null && !onlyLink) {
                return reply(session, "No te entendí. " + HELP_TEXT);
            }
            DialogReply result;
            try {
                DialogReply book = text.isEmpty() ? null : tryBooks(session, text, utterance);
                DialogReply split = book != null || text.isEmpty() ? null : trySplit(session, text);
                DialogReply shop = book != null || split != null || text.isEmpty() ? null
                        : tryCatalog(session, text, utterance);
                if (book != null) {
                    result = book;
                } else if (split != null) {
                    result = split;
                } else if (shop != null) {
                    result = shop;
                } else if (onlyLink && session.turnPhone == null) {
                    if (CHARGE_STEPS.contains(session.state)) {
                        session.link = true;
                        session.phone = null;
                        result = advanceCharge(session);
                    } else {
                        result = reply(session, "¿De cuánto es el link? Di, por ejemplo: un link de 200 pesos "
                                + "por clases.");
                    }
                } else if (text.isEmpty()) {
                    // Solo dijo el número.
                    if (CHARGE_STEPS.contains(session.state)) {
                        session.phone = session.turnPhone;
                        result = advanceCharge(session);
                    } else {
                        result = reply(session, "¿Qué hago con ese número? Para cobrarle, di cuánto: por "
                                + "ejemplo, cóbrale 200 pesos y el celular.");
                    }
                } else {
                    result = dispatch(session, text, spoken);
                }
            } catch (PaymentException e) {
                abandon(session);
                result = reply(session, "No pude completar eso. " + e.getMessage());
            }
            session.remember("Persona: " + spoken);
            if (session.report != null || session.recurringList != null) {
                return result; // las cifras de ventas tampoco se mandan al intérprete
            }
            // Al intérprete nunca le llegan el saldo ni el código de confirmación.
            String said = result.say();
            if (result.pending() != null) {
                said = said.replace(result.pending().challengePhrase(), "(código de confirmación)");
            }
            if (session.phone != null) {
                said = said.replace(spokenPhone(session.phone), "(celular)");
            }
            if (!said.toLowerCase().contains("saldo")) {
                session.remember("Asistente: " + said);
            }
            return result;
        }
    }

    /**
     * Procesa el audio de confirmación de la operación pendiente. Es el único camino por el que
     * una transferencia llega a ejecutarse (dentro de {@link ConfirmationService}).
     */
    public DialogReply confirmWithVoice(DialogSession session, String operationId, String transcript,
                                        byte[] wavAudio, String secondFactorProof) {
        synchronized (session) {
            if (session.state != DialogState.AWAITING_VOICE_CONFIRMATION || session.pendingOperationId == null
                    || !session.pendingOperationId.equals(operationId)) {
                return reply(session, "No hay ninguna operación esperando confirmación.");
            }
            // Si en vez del código la persona dice "cancelar", se cancela sin gastar un intento.
            String normalized = TextNormalizer.normalize(transcript);
            if (IntentParser.parse(normalized) == Intent.CANCEL) {
                abandon(session);
                return reply(session, "Listo, cancelé el envío. No se movió dinero.");
            }
            ConfirmationResult result = confirmations.confirm(session.userId(), operationId, transcript, wavAudio,
                    secondFactorProof);
            PendingOperation op = confirmations.find(operationId).orElse(null);
            String phrase = op == null ? "" : op.challengePhrase();
            String say;
            switch (result.outcome()) {
                case APPROVED -> say = "Listo. Envié " + Money.spoken(result.receipt().amountCentavos()) + " a "
                        + result.receipt().toDisplayName() + ". Tu nuevo saldo es de "
                        + Money.spoken(result.receipt().balanceAfterCentavos()) + ".";
                case CHALLENGE_MISMATCH -> say = "No escuché bien el código. Intenta de nuevo, di: " + phrase
                        + ". " + attemptsText(result.attemptsLeft());
                case VOICE_MISMATCH -> say = "No pude reconocer tu voz. Intenta de nuevo, di: " + phrase + ". "
                        + attemptsText(result.attemptsLeft());
                case INVALID_AUDIO -> say = (result.detail() == null ? "No pude usar ese audio." : result.detail())
                        + " Intenta de nuevo, di: " + phrase + ". " + attemptsText(result.attemptsLeft());
                case SECOND_FACTOR_REQUIRED -> say = "Este monto necesita un segundo factor de seguridad. "
                        + attemptsText(result.attemptsLeft());
                case TOO_MANY_ATTEMPTS -> say = "Se agotaron los intentos y cancelé el envío por seguridad. "
                        + "No se movió dinero.";
                case EXPIRED -> say = "Se acabó el tiempo para confirmar y cancelé el envío. No se movió dinero.";
                case NOT_ENROLLED -> say = "Todavía no registras tu voz, así que cancelé el envío. "
                        + "Registra tu voz e inténtalo de nuevo.";
                case LOCKED -> say = "Por seguridad, las confirmaciones por voz están bloqueadas temporalmente. "
                        + "Cancelé el envío.";
                case PAYMENT_FAILED -> say = "Tu voz se verificó, pero el pago fue rechazado: "
                        + (result.detail() == null ? "error de la pasarela." : result.detail())
                        + " No se movió dinero.";
                default -> say = "Esa operación ya no está disponible.";
            }
            if (result.retryable()) {
                return new DialogReply(say, session.state, op, null, result);
            }
            session.reset();
            return new DialogReply(say, session.state, null, null, result);
        }
    }

    // ---------------------------------------------------------------------------------------

    private DialogReply dispatch(DialogSession session, String text, String utterance) {
        return dispatch(session, text, utterance, true);
    }

    /** Quién es el asistente, un saludo o un gracias; null si la frase es otra cosa. */
    private DialogReply smallTalk(DialogSession session, String text) {
        String t = text.strip();
        if (ABOUT.matcher(t).matches()) {
            return reply(session, ABOUT_TEXT);
        }
        if (GREETING.matcher(t).matches()) {
            return reply(session, "Hola. ¿Qué necesitas? Puedes cobrar, apuntar un fiado o preguntarme cuánto "
                    + "vendiste hoy.");
        }
        if (THANKS.matcher(t).matches()) {
            return reply(session, "A la orden.");
        }
        return null;
    }

    private DialogReply dispatch(DialogSession session, String text, String utterance, boolean useAi) {
        Intent intent = IntentParser.parse(text);
        session.understoodBy = "reglas";
        session.report = null;
        session.recurringList = null;
        session.frequencyChanged = false;
        session.insight = null;
        // Respuesta a la propuesta de un aviso («¿Se los envío?»). Aceptar solo dicta la orden: el envío
        // sigue el camino de siempre y no sale sin la confirmación con voz.
        String offer = session.offer;
        session.offer = null;
        if (offer != null && session.state == DialogState.IDLE
                && Duration.between(session.offerAt, clock.instant()).compareTo(OFFER_TTL) <= 0) {
            // «Sí» o «sí, envíaselos». Si la frase trae una cifra es una orden distinta y se atiende como tal.
            boolean yes = intent == Intent.CONFIRM
                    || ((text.equals("si") || text.startsWith("si ")) && !text.matches(".*[0-9].*"));
            if (yes) {
                return dispatch(session, TextNormalizer.normalize(offer), offer, false);
            }
            if (IntentParser.isDenial(text)) {
                return reply(session, offer.startsWith("Genera") ? "De acuerdo, no genero el cobro."
                        : "De acuerdo, no lo envío.");
            }
        }
        // Charla básica: no depende de la IA, y «quién eres» ya no cae en «no te entendí».
        if (session.state == DialogState.IDLE) {
            DialogReply chat = smallTalk(session, text);
            if (chat != null) {
                return chat;
            }
        }
        // «Que sea cada semana», dicho mientras se arma un cobro.
        if (CHARGE_STEPS.contains(session.state) && RecurringCharges.Frequency.in(text) != null) {
            session.frequency = RecurringCharges.Frequency.in(text);
            session.frequencyChanged = true;
            text = RecurringCharges.Frequency.strip(text);
        }
        // «Mejor mándaselo al 55…», dicho mientras se arma un cobro.
        boolean phoneChanged = CHARGE_STEPS.contains(session.state) && session.turnPhone != null;
        if (phoneChanged) {
            session.phone = session.turnPhone;
            session.link = false;
            session.frequencyChanged = true; // mismo efecto: el cobro se vuelve a leer completo
        } else if (CHARGE_STEPS.contains(session.state) && session.turnLink) {
            session.link = true;
            session.phone = null;
            session.frequencyChanged = true;
        }
        session.turnPressure = FraudShield.pressureIn(text);
        // Durante la pausa del escudo, decir que alguien más lo pide detiene el envío sin más preguntas.
        if (session.state == DialogState.AWAITING_RISK_CONFIRMATION
                && session.turnPressure == FraudShield.Pressure.THIRD_PARTY) {
            return stopForFraud(session);
        }

        // «Cancelar» es inmediato y no depende de la IA.
        if (useAi && !RULES_FIRST.contains(intent) && !interpreters.isEmpty()) {
            IntentInterpreter.Context context = contextFor(session, utterance);
            for (IntentInterpreter interpreter : interpreters) {
                Optional<Interpretation> ai;
                try {
                    ai = interpreter.interpret(context);
                } catch (RuntimeException e) {
                    ai = Optional.empty(); // un intérprete roto nunca tumba la conversación
                }
                if (ai.isEmpty()) {
                    continue; // no respondió: se prueba el siguiente
                }
                DialogReply r = applyInterpretation(session, text, ai.get());
                if (r != null) {
                    session.understoodBy = interpreter.name();
                    return r;
                }
                break; // respondió pero sin nada claro: deciden las reglas
            }
        }

        if (session.state == DialogState.AWAITING_VOICE_CONFIRMATION) {
            if (!confirmations.isActive(session.userId(), session.pendingOperationId)) {
                // Venció o ya terminó: se olvida y la frase se atiende como una orden nueva.
                session.reset();
            } else if (intent == Intent.CANCEL) {
                abandon(session);
                return reply(session, "Listo, cancelé el envío. No se movió dinero.");
            } else {
                PendingOperation op = confirmations.find(session.pendingOperationId).orElseThrow();
                return new DialogReply("Tienes un envío pendiente de " + Money.spoken(op.amountCentavos()) + " a "
                        + op.recipient().displayName() + ". Para confirmarlo di: " + op.challengePhrase()
                        + ". Para detenerlo di: cancelar.", session.state, op, null, null);
            }
        }

        if (intent == Intent.CANCEL) {
            return cancelCurrent(session);
        }
        if (intent == Intent.HELP) {
            return reply(session, HELP_TEXT);
        }
        if (intent == Intent.BALANCE) {
            long balance = gateway.balanceCentavos(session.userId());
            return reply(session, "Tu saldo es de " + Money.spoken(balance) + ".");
        }
        if (DESK.contains(intent)) {
            return desk(session, intent);
        }
        if (RECURRING.contains(intent)) {
            return recurringCommand(session, intent, text);
        }

        switch (session.state) {
            case AWAITING_CONTACT -> {
                String query = intent == Intent.TRANSFER ? IntentParser.contactInCommand(text) : null;
                session.contactQuery = query != null ? query : IntentParser.contactInAnswer(text);
                fillAmount(session, text, false);
                if (session.contactQuery == null) {
                    return reply(session, "No entendí el nombre. ¿A quién quieres enviarle dinero?");
                }
                return advanceTransfer(session);
            }
            case AWAITING_CONTACT_CHOICE -> {
                return chooseContact(session, text);
            }
            case AWAITING_AMOUNT -> {
                session.amountCentavos = null;
                fillAmount(session, text, true);
                if (session.amountCentavos == null) {
                    return reply(session, "No entendí la cantidad. Dime cuántos pesos, por ejemplo: doscientos pesos.");
                }
                return advanceTransfer(session);
            }
            case AWAITING_CHARGE_AMOUNT -> {
                session.amountCentavos = null;
                fillAmount(session, text, true);
                if (session.amountCentavos == null) {
                    return reply(session, "No entendí la cantidad. ¿Cuánto quieres cobrar?");
                }
                return advanceCharge(session);
            }
            case AWAITING_CHARGE_CONFIRMATION -> {
                return confirmCharge(session, text, intent);
            }
            case AWAITING_RISK_CONFIRMATION -> {
                if (IntentParser.isDenial(text)) {
                    return cancelCurrent(session);
                }
                return intent == Intent.CONFIRM ? continueAfterWarning(session)
                        : reply(session, riskQuestion(session));
            }
            default -> {
                // IDLE
            }
        }

        if (intent == Intent.TRANSFER) {
            session.reset();
            session.contactQuery = IntentParser.contactInCommand(text);
            fillAmount(session, text, false);
            return advanceTransfer(session);
        }
        if (intent == Intent.CHARGE) {
            session.reset();
            session.phone = session.turnPhone;
            session.link = session.turnLink && session.phone == null; // con celular, gana la notificación
            session.frequency = RecurringCharges.Frequency.in(text);
            if (session.frequency == null && WANTS_RECURRING.matcher(text).find()) {
                return reply(session, "¿Cada cuánto? Dímelo completo, por ejemplo: cobra 200 pesos cada semana "
                        + "por clases.");
            }
            String plain = RecurringCharges.Frequency.strip(text);
            session.concept = IntentParser.conceptInCommand(plain);
            fillAmount(session, plain, false);
            return advanceCharge(session);
        }
        return reply(session, "No te entendí. " + HELP_TEXT);
    }

    private void fillAmount(DialogSession session, String text, boolean allowBareArticle) {
        OptionalLong amount = AmountParser.parseCentavos(text, allowBareArticle);
        if (amount.isPresent()) {
            session.amountCentavos = amount.getAsLong();
        }
    }

    /** Pide lo que falte de la transferencia; cuando está completa crea la operación pendiente. */
    private DialogReply advanceTransfer(DialogSession session) {
        DialogReply r = advanceTransferSteps(session);
        String note = session.note;
        session.note = null;
        return note == null ? r : new DialogReply(note + r.say(), r.state(), r.pending(), r.charge(),
                r.confirmation());
    }

    private DialogReply advanceTransferSteps(DialogSession session) {
        String user = session.userId();
        session.pressure = FraudShield.stronger(session.pressure, session.turnPressure);
        if (session.contact == null && session.contactQuery == null && session.repeatLastAmount) {
            // «Repite el último envío»: el contacto sale del historial.
            List<TransferReceipt> last = gateway.recentTransfers(user, 1);
            if (!last.isEmpty()) {
                session.contactQuery = last.get(0).toDisplayName();
            }
        }
        if (session.contact == null) {
            if (session.contactQuery == null) {
                session.state = DialogState.AWAITING_CONTACT;
                return reply(session, "¿A quién quieres enviarle dinero?");
            }
            String query = session.contactQuery;
            session.contactQuery = null;
            List<Contact> matches = gateway.findContacts(user, query);
            if (matches.isEmpty()) {
                session.state = DialogState.AWAITING_CONTACT;
                return reply(session, "No encontré a " + query + " en tus contactos. ¿A quién quieres enviarle?");
            }
            if (matches.size() > 1) {
                session.candidates = matches.size() > MAX_CANDIDATES
                        ? List.copyOf(matches.subList(0, MAX_CANDIDATES)) : List.copyOf(matches);
                session.state = DialogState.AWAITING_CONTACT_CHOICE;
                return reply(session, "Encontré varios contactos: " + names(session.candidates) + ". ¿A cuál?");
            }
            session.contact = matches.get(0);
        }
        if (session.amountCentavos == null && session.repeatLastAmount) {
            session.repeatLastAmount = false;
            String contactId = session.contact.id();
            Optional<TransferReceipt> previous = gateway.recentTransfers(user, HISTORY_LOOKUP).stream()
                    .filter(t -> t.toContactId().equals(contactId)).findFirst();
            if (previous.isEmpty()) {
                session.state = DialogState.AWAITING_AMOUNT;
                return reply(session, "No encontré envíos anteriores a " + session.contact.displayName()
                        + ". ¿Cuánto quieres enviarle?");
            }
            // El monto lo pone el sistema desde el historial, nunca el modelo.
            session.amountCentavos = previous.get().amountCentavos();
            session.note = "La última vez le enviaste " + Money.spoken(session.amountCentavos) + ". ";
        }
        if (session.amountCentavos == null) {
            session.state = DialogState.AWAITING_AMOUNT;
            return reply(session, "¿Cuánto quieres enviarle a " + session.contact.displayName() + "?");
        }
        long amount = session.amountCentavos;
        String problem = null;
        if (amount <= 0) {
            problem = "La cantidad debe ser mayor a cero.";
        } else if (amount > settings.maxTransferCentavos()) {
            problem = "El máximo por envío es de " + Money.spoken(settings.maxTransferCentavos()) + ".";
        } else if (!confirmations.canAuthorize(amount)) {
            problem = "Los envíos mayores a " + Money.spoken(settings.secondFactorThresholdCentavos())
                    + " necesitan un segundo factor de seguridad que todavía no está disponible.";
        } else {
            long balance = gateway.balanceCentavos(user);
            long remainingToday = gateway.remainingDailyCentavos(user);
            if (balance < amount) {
                problem = "No te alcanza: tu saldo es de " + Money.spoken(balance) + ".";
            } else if (amount > remainingToday) {
                problem = remainingToday == 0
                        ? "Ya llegaste a tu límite de envíos de hoy."
                        : "Hoy solo puedes enviar " + Money.spoken(remainingToday) + " más por tu límite diario.";
            }
        }
        if (problem != null) {
            session.amountCentavos = null;
            session.state = DialogState.AWAITING_AMOUNT;
            return reply(session, problem + " ¿Qué cantidad quieres enviarle a " + session.contact.displayName()
                    + "? También puedes decir cancelar.");
        }
        // El aviso va antes de todo lo demás: primero se protege a la persona.
        if (!session.riskAcknowledged) {
            FraudShield.Assessment risk = shield.assess(user, session.contact, amount, session.pressure,
                    gateway.recentTransfers(user, RISK_HISTORY));
            if (risk.pause()) {
                session.riskReasons = risk.reasons();
                session.state = DialogState.AWAITING_RISK_CONFIRMATION;
                shield.record(user, "PAUSED", risk.signals() + " monto=" + amount);
                return reply(session, riskQuestion(session));
            }
        }
        session.riskReasons = List.of();
        if (!confirmations.isEnrolled(user)) {
            session.reset();
            return reply(session, "Antes de enviar dinero necesitas registrar tu voz. "
                    + "Usa la opción Registrar mi voz y vuelve a intentarlo.");
        }
        if (confirmations.isLocked(user)) {
            session.reset();
            return reply(session, "Por seguridad, los envíos están bloqueados unos minutos "
                    + "por varios intentos de voz fallidos. Inténtalo más tarde.");
        }
        PendingOperation op = confirmations.create(user, session.contact, amount);
        session.pendingOperationId = op.id();
        session.state = DialogState.AWAITING_VOICE_CONFIRMATION;
        return new DialogReply("Vas a enviar " + Money.spoken(amount) + " a " + session.contact.displayName()
                + ". Para confirmar con tu voz di: " + op.challengePhrase() + ". Para detenerlo di: cancelar.",
                session.state, op, null, null);
    }

    private DialogReply chooseContact(DialogSession session, String text) {
        List<String> words = new ArrayList<>();
        for (String w : TextNormalizer.tokens(text)) {
            if (!CHOICE_FILLERS.contains(w)) {
                words.add(w);
            }
        }
        Contact chosen = null;
        if (words.size() == 1) {
            int index = switch (words.get(0)) {
                case "primero", "primera", "primer", "uno" -> 0;
                case "segundo", "segunda", "dos" -> 1;
                case "tercero", "tercera", "tercer", "tres" -> 2;
                case "cuarto", "cuarta", "cuatro" -> 3;
                default -> -1;
            };
            if (index >= 0 && index < session.candidates.size()) {
                chosen = session.candidates.get(index);
            }
        }
        if (chosen == null && !words.isEmpty()) {
            List<Contact> matching = new ArrayList<>();
            for (Contact c : session.candidates) {
                List<String> nameWords = TextNormalizer.tokens(TextNormalizer.normalize(c.displayName()));
                if (nameWords.containsAll(words)) {
                    matching.add(c);
                }
            }
            if (matching.size() == 1) {
                chosen = matching.get(0);
            }
        }
        if (chosen == null) {
            return reply(session, "No supe cuál. Las opciones son: " + names(session.candidates)
                    + ". Dime el apellido, o di cancelar.");
        }
        session.contact = chosen;
        session.candidates = List.of();
        return advanceTransfer(session);
    }

    /** Pide el monto del cobro si falta y luego lo lee para confirmar. */
    private DialogReply advanceCharge(DialogSession session) {
        if (session.amountCentavos == null) {
            session.state = DialogState.AWAITING_CHARGE_AMOUNT;
            return reply(session, "¿Cuánto quieres cobrar?");
        }
        long amount = session.amountCentavos;
        if (amount <= 0 || amount > settings.maxTransferCentavos()) {
            session.amountCentavos = null;
            session.state = DialogState.AWAITING_CHARGE_AMOUNT;
            return reply(session, "Solo puedo cobrar entre un peso y " + Money.spoken(settings.maxTransferCentavos())
                    + ". ¿Cuánto quieres cobrar?");
        }
        session.state = DialogState.AWAITING_CHARGE_CONFIRMATION;
        String concept = session.concept == null ? "" : " por concepto de " + session.concept;
        if (session.frequency != null) {
            // Un cobro que se repite sale con código cada vez: no se guarda el celular de nadie.
            String note = session.phone != null ? "Los cobros que se repiten salen con código, no por celular. "
                    : session.link ? "Los cobros que se repiten salen con código, no con link. "
                    : session.splitPeople != null ? "Una cuenta dividida no se repite: la programo sin dividir. "
                    : "";
            session.phone = null;
            session.link = false;
            session.splitPeople = null;
            return reply(session, note + "Vas a programar un cobro de " + Money.spoken(amount) + " "
                    + session.frequency.spoken() + concept + ". El primero se genera ahora. ¿Es correcto?");
        }
        if (session.splitPeople != null) {
            // Dividir es un solo código que paga cada persona: ni celular ni link.
            session.phone = null;
            session.link = false;
            int payers = session.splitPeople;
            int people = payers + (session.splitMine ? 1 : 0);
            String tip = session.splitTip > 0 ? ", ya con " + session.splitTip + " por ciento de propina," : "";
            String who = !session.splitMine ? "Todos pagan con el mismo código. "
                    : payers == 1 ? "Tu parte ya está pagada: le cobro la suya a la otra persona. "
                    : "Tu parte ya está pagada: les cobro a los otros " + payers + " con el mismo código. ";
            return reply(session, "Vas a dividir " + Money.spoken(amount * people) + tip + " entre " + people
                    + (session.splitMine ? " contándote" : "") + ": " + Money.spoken(amount) + " cada quien"
                    + concept + ". " + who + "¿Es correcto?");
        }
        if (session.phone != null) {
            return reply(session, "Vas a cobrar " + Money.spoken(amount) + concept + ", con una solicitud al "
                    + "celular " + spokenPhone(session.phone) + ". ¿Es correcto?");
        }
        if (session.link) {
            return reply(session, "Vas a cobrar " + Money.spoken(amount) + concept + ", con un link de pago para "
                    + "compartir. ¿Es correcto?");
        }
        return reply(session, "Vas a cobrar " + Money.spoken(amount) + concept + ". ¿Es correcto?");
    }

    /**
     * «Divide 600 entre 3 por la cena»: arma un cobro por la parte de cada quien. Lo leen solo las reglas.
     * Si la cuenta no sale exacta, cada parte se redondea hacia arriba al centavo.
     */
    private DialogReply trySplit(DialogSession session, String text) {
        Matcher m = SPLIT.matcher(text);
        if (!m.find() || (session.state != DialogState.IDLE && !CHARGE_STEPS.contains(session.state))) {
            return null;
        }
        String word = m.group(2);
        Integer people = word.matches("[0-9]{1,3}") ? Integer.valueOf(word) : PEOPLE.get(word);
        if (people == null) {
            return null;
        }
        session.understoodBy = "reglas";
        if (people < 2 || people > mx.vozpagos.payments.InMemoryPaymentGateway.MAX_SPLIT) {
            return reply(session, "Puedo dividir la cuenta entre 2 y hasta "
                    + mx.vozpagos.payments.InMemoryPaymentGateway.MAX_SPLIT + " personas.");
        }
        // La propina y «contándome» se leen y se retiran antes de buscar el concepto.
        String tail = m.group(3);
        int tip = 0;
        Matcher tipFound = TIP.matcher(tail);
        if (tipFound.find()) {
            String tipWord = tipFound.group(1) != null ? tipFound.group(1) : tipFound.group(2);
            Integer percent = tipWord == null ? Integer.valueOf(10)
                    : tipWord.matches("[0-9]{1,2}") ? Integer.valueOf(tipWord) : TIPS.get(tipWord);
            if (percent == null || percent > mx.vozpagos.payments.BillSplit.MAX_TIP_PERCENT) {
                return reply(session, "La propina va de 0 a " + mx.vozpagos.payments.BillSplit.MAX_TIP_PERCENT
                        + " por ciento. Dímelo así: divide 400 entre 4 con 10 por ciento de propina.");
            }
            tip = percent;
            tail = (tail.substring(0, tipFound.start()) + " " + tail.substring(tipFound.end())).strip();
        }
        boolean mine = MINE.matcher(text).find();
        tail = MINE.matcher(tail).replaceAll(" ").replaceAll("\\s+", " ").strip();
        OptionalLong total = AmountParser.parseCentavos(MINE.matcher(m.group(1)).replaceAll(" "), false);
        Long known = total.isPresent() ? Long.valueOf(total.getAsLong())
                : CHARGE_STEPS.contains(session.state) && session.splitPeople == null ? session.amountCentavos : null;
        String concept = IntentParser.conceptInCommand(tail);
        String keptConcept = concept != null ? concept : CHARGE_STEPS.contains(session.state) ? session.concept : null;
        session.reset();
        session.concept = keptConcept;
        if (known == null) {
            return reply(session, "¿Cuánto es la cuenta? Dímelo completo, por ejemplo: divide 600 pesos entre "
                    + people + ".");
        }
        session.splitPeople = mine ? people - 1 : people;
        session.splitMine = mine;
        session.splitTip = tip;
        session.amountCentavos = (mx.vozpagos.payments.BillSplit.withTip(known, tip) + people - 1) / people;
        return advanceCharge(session);
    }

    /**
     * Frases del catálogo, leídas solo por reglas: agregar o quitar un producto, listar, y el carrito
     * dictado («cobra dos cafés y un pan»), que se cobra con los precios guardados y pasa por la misma
     * lectura y confirmación que cualquier cobro.
     */
    private DialogReply tryCatalog(DialogSession session, String text, String utterance) {
        mx.vozpagos.payments.Catalog shop = catalog;
        if (shop == null || (session.state != DialogState.IDLE && !CHARGE_STEPS.contains(session.state))) {
            return null;
        }
        Matcher add = ADD_PRODUCT.matcher(utterance.strip());
        if (add.matches()) {
            OptionalLong price = AmountParser.parseCentavos(add.group(2), true);
            if (price.isPresent()) {
                session.understoodBy = "reglas";
                var product = shop.add(session.userId(), add.group(1).replaceAll("[.,;:!?]+$", ""), price.getAsLong());
                session.reset();
                return reply(session, "Listo. " + product.name() + " queda en " + Money.spoken(product.priceCentavos())
                        + ". Para cobrarlo di, por ejemplo: cobra dos " + product.name() + ".");
            }
        }
        Matcher remove = REMOVE_PRODUCT.matcher(text);
        if (remove.find()) {
            session.understoodBy = "reglas";
            var product = shop.findByName(session.userId(), remove.group(1));
            if (product == null) {
                return reply(session, "No encontré ese producto en tu catálogo.");
            }
            shop.remove(session.userId(), product.id());
            return reply(session, "Listo. Quité " + product.name() + " de tu catálogo.");
        }
        if (LIST_PRODUCTS.matcher(text).find() && !CART.matcher(text).find()) {
            session.understoodBy = "reglas";
            var products = shop.list(session.userId());
            if (products.isEmpty()) {
                return reply(session, "Tu catálogo está vacío. Di, por ejemplo: agrega el producto café a 35 pesos.");
            }
            return reply(session, "Tienes " + countOf(products.size(), "producto", "productos") + ": "
                    + products.stream().limit(8).map(p -> p.name() + " a " + Money.spoken(p.priceCentavos()))
                            .collect(Collectors.joining(", "))
                    + (products.size() > 8 ? ", y " + (products.size() - 8) + " más." : "."));
        }
        if (!CART.matcher(text).find() || NOT_CART.matcher(text).find()) {
            return null;
        }
        var order = shop.fromSpeech(session.userId(), text);
        if (order == null) {
            return null;
        }
        String phone = session.turnPhone;
        boolean link = session.turnLink;
        session.understoodBy = "reglas";
        session.reset();
        session.amountCentavos = order.totalCentavos();
        session.concept = order.concept();
        session.phone = phone;
        session.link = link;
        java.util.Map<String, Integer> lines = new java.util.LinkedHashMap<>();
        order.lines().forEach(l -> lines.put(l.product().id(), l.quantity()));
        session.cartLines = lines;
        return advanceCharge(session);
    }

    /** El celular como se lee en voz alta: en pares, «55 12 34 56 78». */
    static String spokenPhone(String phone) {
        return phone.replaceAll("(..)(?=.)", "$1 ");
    }

    private DialogReply confirmCharge(DialogSession session, String text, Intent intent) {
        if (IntentParser.isDenial(text)) {
            session.reset();
            return reply(session, "Listo, no generé el cobro.");
        }
        if (intent == Intent.CONFIRM) {
            RecurringCharges.Frequency every = session.frequency;
            // Primero la agenda (puede rechazarse por tope) y luego el cobro del primer periodo.
            Recurring scheduled = every == null ? null : recurring.create(session.userId(),
                    session.amountCentavos, session.concept, every, recurring.today(), null);
            String phone = session.phone;
            boolean link = session.link;
            // Si solo queda una persona por cobrar, es un cobro normal: no hay nada que contar.
            Integer people = session.splitPeople != null && session.splitPeople < 2 ? null : session.splitPeople;
            Charge charge = phone != null
                    ? gateway.createPushCharge(session.userId(), session.amountCentavos, session.concept, phone)
                    : link ? gateway.createLinkCharge(session.userId(), session.amountCentavos, session.concept)
                    : gateway.createCharge(session.userId(), session.amountCentavos, session.concept);
            if (people != null) {
                gateway.registerSplit(charge.id(), people);
            }
            if (session.tabId != null && books != null) {
                books.attach(session.userId(), session.tabId, charge);
            }
            if (session.cartLines != null && cartListener != null) {
                cartListener.accept(charge, session.cartLines);
            }
            session.reset();
            if (people != null) {
                return new DialogReply("Listo. Generé un código de " + Money.spoken(charge.amountCentavos())
                        + " para que lo paguen los " + people + ". Te voy diciendo quién va pagando.",
                        session.state, null, charge, null);
            }
            if (link) {
                return new DialogReply("Listo. Generé el link de cobro por " + Money.spoken(charge.amountCentavos())
                        + ". Compártelo con quien te va a pagar; te aviso cuando pague.", session.state, null,
                        charge, null);
            }
            if (phone != null) {
                return new DialogReply("Listo. Envié la solicitud de cobro por " + Money.spoken(charge.amountCentavos())
                        + " al celular terminado en " + String.join(" ", charge.phoneTail().split(""))
                        + ". Te aviso cuando pague.", session.state, null, charge, null);
            }
            if (scheduled != null) {
                recurring.attach(scheduled.accountId(), scheduled.id(), charge.id());
                return new DialogReply("Listo. Programé el cobro de " + describe(scheduled)
                        + " y generé el primero. Muestra el código a quien te va a pagar. Cuando toque el "
                        + "siguiente, te aviso.", session.state, null, charge, null);
            }
            return new DialogReply("Listo. Generé el cobro por " + Money.spoken(charge.amountCentavos())
                    + ". Muestra el código a quien te va a pagar.", session.state, null, charge, null);
        }
        if (session.frequencyChanged) {
            return advanceCharge(session); // «que sea cada semana»: se vuelve a leer completo
        }
        OptionalLong corrected = AmountParser.parseCentavos(text, false);
        if (corrected.isPresent()) {
            session.amountCentavos = corrected.getAsLong();
            return advanceCharge(session);
        }
        return reply(session, "¿Genero el cobro por " + Money.spoken(session.amountCentavos)
                + "? Di sí para continuar o cancelar para detenerlo.");
    }

    // ------------------------------------------------------------------ cobros recurrentes

    /** «300 pesos cada semana por clases». */
    public static String describe(Recurring r) {
        return Money.spoken(r.amountCentavos()) + " " + r.frequency().spoken()
                + (r.concept() == null ? "" : " por " + r.concept());
    }

    /** «toca hoy», «toca el 10 de diciembre», «ya generado, sin pagar». */
    public static String whenText(Recurring r, LocalDate today) {
        if (r.openChargeId() != null) {
            return "ya generado, sin pagar";
        }
        LocalDate due = r.nextDue();
        if (due.isBefore(today)) {
            return "ya tocaba";
        }
        if (due.equals(today)) {
            return "toca hoy";
        }
        if (due.equals(today.plusDays(1))) {
            return "toca mañana";
        }
        return "toca el " + due.getDayOfMonth() + " de " + MONTHS[due.getMonthValue() - 1];
    }

    /**
     * Listar, quitar o generar un cobro recurrente. Generar solo crea el cobro (el código para que el
     * cliente pague desde su banco): no mueve dinero de nadie.
     */
    private DialogReply recurringCommand(DialogSession session, Intent intent, String text) {
        String user = session.userId();
        List<Recurring> all = recurring.list(user);
        LocalDate today = recurring.today();
        if (intent == Intent.RECURRING_LIST) {
            session.recurringList = all;
            if (all.isEmpty()) {
                return reply(session, "No tienes cobros recurrentes. Para programar uno di, por ejemplo: "
                        + "cobra 200 pesos cada semana por clases.");
            }
            List<String> items = new ArrayList<>();
            all.forEach(r -> items.add(describe(r) + ", " + whenText(r, today)));
            return reply(session, (all.size() == 1 ? "Tienes 1 cobro recurrente: " : "Tienes " + all.size()
                    + " cobros recurrentes: ") + String.join("; ", items) + ".");
        }
        if (all.isEmpty()) {
            return reply(session, "No tienes cobros recurrentes.");
        }
        List<Recurring> hits = matchRecurring(all, text);
        if (hits.size() != 1) {
            List<String> names = new ArrayList<>();
            all.forEach(r -> names.add(describe(r)));
            return reply(session, (hits.isEmpty() ? "No encontré ese cobro recurrente. Tienes: "
                    : "¿Cuál de ellos? Dímelo con su concepto. Tienes: ") + String.join("; ", names) + ".");
        }
        Recurring r = hits.get(0);
        if (intent == Intent.RECURRING_CANCEL) {
            recurring.remove(user, r.id());
            return reply(session, "Listo, quité el cobro recurrente de " + describe(r) + ". Ya no te lo voy a "
                    + "recordar." + (r.openChargeId() == null ? ""
                    : " El cobro que ya generé sigue vigente hasta que venza."));
        }
        if (r.openChargeId() != null) {
            Charge open = gateway.chargeStatus(r.openChargeId());
            return new DialogReply("Ese cobro ya está generado y sigue sin pagarse. Muestra el código a quien te "
                    + "va a pagar.", session.state, null, open, null);
        }
        if (!r.dueOn(today)) {
            return reply(session, "El cobro de " + describe(r) + " " + whenText(r, today)
                    + ". Todavía no lo genero.");
        }
        abandon(session);
        Charge charge = gateway.createCharge(user, r.amountCentavos(), r.concept());
        recurring.attach(user, r.id(), charge.id());
        return new DialogReply("Listo. Generé el cobro de " + describe(r) + ". Muestra el código a quien te va a "
                + "pagar.", session.state, null, charge, null);
    }

    /** A cuál se refiere la frase: por concepto, si no por monto, y si no dice cuál, todos. */
    private static List<Recurring> matchRecurring(List<Recurring> all, String text) {
        Set<String> words = new java.util.HashSet<>(List.of(text.split(" ")));
        int best = 0;
        List<Recurring> byConcept = new ArrayList<>();
        for (Recurring r : all) {
            int score = 0;
            if (r.concept() != null) {
                for (String w : TextNormalizer.normalize(r.concept()).split(" ")) {
                    if (w.length() > 3 && words.contains(w)) {
                        score++;
                    }
                }
            }
            if (score > best) {
                best = score;
                byConcept.clear();
            }
            if (score > 0 && score == best) {
                byConcept.add(r);
            }
        }
        if (!byConcept.isEmpty()) {
            return byConcept;
        }
        OptionalLong amount = AmountParser.parseCentavos(RecurringCharges.Frequency.strip(text), false);
        if (amount.isPresent()) {
            return all.stream().filter(r -> r.amountCentavos() == amount.getAsLong()).toList();
        }
        return NO_SPECIFICS.matcher(text).find() ? all : List.of();
    }

    // ------------------------------------------------------------------ intérprete (IA)

    /**
     * Aplica lo que entendió el intérprete. Devuelve null cuando no aporta nada claro y deben decidir las
     * reglas. Todo pasa por las mismas validaciones que la ruta de reglas (contactos, límites, saldo) y un
     * envío siempre termina en la confirmación por voz.
     */
    private DialogReply applyInterpretation(DialogSession session, String text, Interpretation ai) {
        Intent intent = ai.intent();
        boolean hasData = ai.contact() != null || ai.amountCentavos() != null || ai.repeatLastAmount();
        // La IA solo puede sumar sospecha, nunca quitarla.
        session.turnPressure = FraudShield.stronger(session.turnPressure, ai.pressure());

        if (session.state == DialogState.AWAITING_RISK_CONFIRMATION) {
            if (ai.pressure() == FraudShield.Pressure.THIRD_PARTY) {
                return stopForFraud(session);
            }
            if (intent == Intent.CANCEL) {
                return cancelCurrent(session);
            }
            if (intent == Intent.CONFIRM) {
                return continueAfterWarning(session);
            }
            if ((intent == Intent.CORRECT || intent == Intent.TRANSFER) && hasData) {
                mergeTransfer(session, ai);
                return advanceTransfer(session); // el envío corregido se vuelve a evaluar
            }
            return null;
        }

        if (session.state == DialogState.AWAITING_VOICE_CONFIRMATION) {
            if (!confirmations.isActive(session.userId(), session.pendingOperationId)) {
                session.reset();
            } else if (intent == Intent.CANCEL) {
                return cancelCurrent(session);
            } else if ((intent == Intent.CORRECT || intent == Intent.TRANSFER) && hasData) {
                // «Mejor que sean 300»: se cancela el reto actual y se arma uno nuevo con el dato corregido.
                Contact keepContact = session.contact;
                Long keepAmount = session.amountCentavos;
                confirmations.cancel(session.userId(), session.pendingOperationId);
                session.reset();
                session.contact = keepContact;
                session.amountCentavos = keepAmount;
                mergeTransfer(session, ai);
                DialogReply r = advanceTransfer(session);
                return new DialogReply("Cambié el envío. " + r.say(), r.state(), r.pending(), r.charge(),
                        r.confirmation());
            } else {
                return null;
            }
        }

        switch (intent) {
            case CANCEL -> {
                return cancelCurrent(session);
            }
            case HELP -> {
                return reply(session, HELP_TEXT);
            }
            case BALANCE -> {
                return reply(session, "Tu saldo es de " + Money.spoken(gateway.balanceCentavos(session.userId()))
                        + ".");
            }
            case CONFIRM -> {
                return session.state == DialogState.AWAITING_CHARGE_CONFIRMATION
                        ? confirmCharge(session, text, Intent.CONFIRM) : null;
            }
            case SALES, PENDING_CHARGES, CLOSE_DAY -> {
                return desk(session, intent);
            }
            case RECURRING_LIST, RECURRING_CANCEL, RECURRING_RUN -> {
                return recurringCommand(session, intent, text);
            }
            default -> {
                // sigue abajo
            }
        }

        boolean continuing = intent == Intent.CORRECT || intent == Intent.UNKNOWN;
        if (TRANSFER_STEPS.contains(session.state) && (intent == Intent.TRANSFER || continuing)) {
            if (!hasData) {
                return null;
            }
            if (session.state == DialogState.AWAITING_CONTACT_CHOICE && ai.contact() != null) {
                Contact chosen = exactCandidate(session.candidates, ai.contact());
                if (chosen == null) {
                    return chooseContact(session, TextNormalizer.normalize(ai.contact()));
                }
                session.contact = chosen;
                session.candidates = List.of();
                if (ai.amountCentavos() != null) {
                    session.amountCentavos = ai.amountCentavos();
                }
                session.repeatLastAmount |= ai.repeatLastAmount();
                return advanceTransfer(session);
            }
            mergeTransfer(session, ai);
            return advanceTransfer(session);
        }
        if (CHARGE_STEPS.contains(session.state) && (intent == Intent.CHARGE || continuing)) {
            String aiConcept = conceptWithoutFrequency(ai.concept());
            if (ai.amountCentavos() == null && aiConcept == null) {
                return null;
            }
            if (ai.amountCentavos() != null) {
                session.amountCentavos = ai.amountCentavos();
            }
            if (aiConcept != null) {
                session.concept = aiConcept;
            }
            return advanceCharge(session);
        }
        if (intent == Intent.TRANSFER) {
            abandon(session);
            mergeTransfer(session, ai);
            return advanceTransfer(session);
        }
        if (intent == Intent.CHARGE) {
            abandon(session);
            session.phone = session.turnPhone;
            session.link = session.turnLink && session.phone == null;
            // Cada cuánto se repite lo leen las reglas, no el modelo.
            session.frequency = RecurringCharges.Frequency.in(text);
            if (session.frequency == null && WANTS_RECURRING.matcher(text).find()) {
                return reply(session, "¿Cada cuánto? Dímelo completo, por ejemplo: cobra 200 pesos cada semana "
                        + "por clases.");
            }
            session.amountCentavos = ai.amountCentavos();
            session.concept = conceptWithoutFrequency(ai.concept());
            return advanceCharge(session);
        }
        return null;
    }

    /** Copia a la sesión los datos de un envío que dio el intérprete. */
    private void mergeTransfer(DialogSession session, Interpretation ai) {
        if (ai.contact() != null && (session.contact == null || !sameName(session.contact, ai.contact()))) {
            session.contact = null;
            session.candidates = List.of();
            session.contactQuery = ai.contact();
        }
        if (ai.amountCentavos() != null) {
            session.amountCentavos = ai.amountCentavos();
            session.repeatLastAmount = false;
        } else if (ai.repeatLastAmount()) {
            session.amountCentavos = null;
            session.repeatLastAmount = true;
        }
    }

    private static boolean sameName(Contact c, String name) {
        String n = TextNormalizer.normalize(name);
        if (TextNormalizer.normalize(c.displayName()).equals(n)) {
            return true;
        }
        return c.aliases().stream().anyMatch(a -> TextNormalizer.normalize(a).equals(n));
    }

    private static Contact exactCandidate(List<Contact> candidates, String name) {
        List<Contact> hits = candidates.stream().filter(c -> sameName(c, name)).toList();
        return hits.size() == 1 ? hits.get(0) : null;
    }

    /** Lo que el intérprete puede saber de este turno. Nunca incluye saldos ni códigos. */
    private IntentInterpreter.Context contextFor(DialogSession session, String utterance) {
        String user = session.userId();
        List<String> recent = gateway.recentTransfers(user, 5).stream().map(TransferReceipt::toDisplayName)
                .distinct().toList();
        return new IntentInterpreter.Context(utterance, session.state, inProgress(session),
                gateway.contacts(user), recent, List.copyOf(session.history));
    }

    private String inProgress(DialogSession session) {
        if (session.state == DialogState.IDLE) {
            return null;
        }
        String amount = session.amountCentavos == null ? "monto sin definir" : Money.spoken(session.amountCentavos);
        if (CHARGE_STEPS.contains(session.state)) {
            return "cobro por " + amount + (session.concept == null ? "" : " por " + session.concept);
        }
        String who = session.contact != null ? session.contact.displayName()
                : session.candidates.isEmpty() ? "contacto sin definir" : "uno de: " + names(session.candidates);
        return "envío a " + who + " por " + amount;
    }

    private DialogReply cancelCurrent(DialogSession session) {
        if (session.state == DialogState.IDLE) {
            return reply(session, "No hay ninguna operación en curso.");
        }
        boolean wasTransfer = session.state == DialogState.AWAITING_VOICE_CONFIRMATION
                || session.state == DialogState.AWAITING_RISK_CONFIRMATION;
        if (session.state == DialogState.AWAITING_RISK_CONFIRMATION) {
            shield.record(session.userId(), "STOPPED", "la persona decidió no enviar");
        }
        abandon(session);
        return reply(session, wasTransfer ? "Listo, cancelé el envío. No se movió dinero."
                : "Listo, cancelado. No se movió dinero.");
    }

    // ------------------------------------------------------------------ caja que habla

    /**
     * Responde preguntas del negocio: ventas de hoy, cobros sin pagar y corte del día. Solo lee; no cambia
     * la operación en curso ni los cobros. Todas las cifras las calcula {@link DaySales}.
     */
    private DialogReply desk(DialogSession session, Intent intent) {
        Instant now = clock.instant();
        DaySales sales = DaySales.of(gateway.charges(session.userId()), now.atZone(DaySales.MEXICO).toLocalDate());
        session.report = new DialogSession.SalesReport(intent.name(), sales, now);
        String say = switch (intent) {
            case PENDING_CHARGES -> pendingText(sales, now, true);
            case CLOSE_DAY -> closeText(sales, now);
            default -> salesText(sales, now);
        };
        mx.vozpagos.payments.CashSales ledger = cash;
        if (ledger != null && intent != Intent.PENDING_CHARGES) {
            var inCash = ledger.total(session.userId(), sales.day());
            if (inCash.count() > 0) {
                // Lo de efectivo lo anotó el negocio: se dice aparte de lo que la pasarela dio por pagado.
                say += " Aparte anotaste " + countOf(inCash.count(), "venta", "ventas") + " en efectivo por "
                        + Money.spoken(inCash.centavos()) + "; con eso el día va en "
                        + Money.spoken(Math.addExact(sales.salesCentavos(), inCash.centavos())) + ".";
            }
        }
        return reply(session, say);
    }

    private static String salesText(DaySales s, Instant now) {
        if (s.salesCount() == 0) {
            return "Hoy todavía no tienes ventas cobradas. " + pendingText(s, now, false);
        }
        StringBuilder sb = new StringBuilder("Hoy llevas ").append(countOf(s.salesCount(), "venta", "ventas"))
                .append(" por ").append(Money.spoken(s.salesCentavos())).append(".");
        DaySales.ConceptTotal top = s.byConcept().get(0);
        if (s.byConcept().size() > 1 && !top.concept().equals(DaySales.NO_CONCEPT)) {
            sb.append(" Lo que más vendiste: ").append(top.concept()).append(", con ")
                    .append(Money.spoken(top.centavos())).append(".");
        }
        if (!s.pending().isEmpty()) {
            sb.append(" ").append(pendingText(s, now, false));
        }
        return sb.toString();
    }

    private static String pendingText(DaySales s, Instant now, boolean detail) {
        if (s.pending().isEmpty()) {
            return "No tienes cobros sin pagar.";
        }
        StringBuilder sb = new StringBuilder("Tienes ").append(countOf(s.pending().size(), "cobro", "cobros"))
                .append(" sin pagar por ").append(Money.spoken(s.pendingCentavos()));
        if (!detail) {
            return sb.append(".").toString();
        }
        sb.append(": ");
        List<String> items = new ArrayList<>();
        for (Charge c : s.pending().subList(0, Math.min(MAX_SPOKEN_ITEMS, s.pending().size()))) {
            String concept = c.concept() == null || c.concept().isBlank() ? "" : " por " + c.concept();
            items.add(Money.spoken(c.amountCentavos()) + concept + ", " + ago(c.createdAt(), now));
        }
        sb.append(String.join("; ", items));
        if (s.pending().size() > MAX_SPOKEN_ITEMS) {
            sb.append("; y ").append(s.pending().size() - MAX_SPOKEN_ITEMS).append(" más");
        }
        return sb.append(". El cobro no dice quién es el cliente, solo el concepto.").toString();
    }

    private static String closeText(DaySales s, Instant now) {
        StringBuilder sb = new StringBuilder("Corte del día: ");
        if (s.salesCount() == 0) {
            sb.append("no hubo ventas cobradas.");
        } else {
            sb.append(countOf(s.salesCount(), "venta", "ventas")).append(" por ")
                    .append(Money.spoken(s.salesCentavos())).append(".");
            List<String> items = new ArrayList<>();
            for (DaySales.ConceptTotal c : s.byConcept().subList(0, Math.min(MAX_SPOKEN_ITEMS, s.byConcept().size()))) {
                items.add(c.concept() + ", " + Money.spoken(c.centavos()));
            }
            if (s.byConcept().size() > 1) {
                sb.append(" Por concepto: ").append(String.join("; ", items)).append(".");
            }
        }
        if (!s.pending().isEmpty()) {
            sb.append(s.pending().size() == 1 ? " Queda " : " Quedan ")
                    .append(countOf(s.pending().size(), "cobro", "cobros")).append(" sin pagar por ")
                    .append(Money.spoken(s.pendingCentavos()))
                    .append(s.pending().size() == 1 ? "; no cuenta en el total." : "; no cuentan en el total.");
        }
        if (s.expiredCount() > 0) {
            sb.append(" ").append(countOf(s.expiredCount(), "cobro venció", "cobros vencieron"))
                    .append(" sin pagarse.");
        }
        return sb.toString();
    }

    private static String countOf(int n, String one, String many) {
        return n == 1 ? "1 " + one : n + " " + many;
    }

    private static String ago(Instant then, Instant now) {
        long minutes = Math.max(0, Duration.between(then, now).toMinutes());
        if (minutes < 1) {
            return "de hace un momento";
        }
        if (minutes < 60) {
            return minutes == 1 ? "de hace 1 minuto" : "de hace " + minutes + " minutos";
        }
        long hours = minutes / 60;
        return hours == 1 ? "de hace 1 hora" : "de hace " + hours + " horas";
    }

    // ------------------------------------------------------------------ escudo anti-fraude

    private String riskQuestion(DialogSession session) {
        return "Un momento. Este envío de " + Money.spoken(session.amountCentavos) + " a "
                + session.contact.displayName() + " se ve inusual: " + joinReasons(session.riskReasons)
                + ". Los estafadores suelen meter prisa y hacerse pasar por el banco o por un familiar. "
                + "Si alguien te lo está pidiendo por teléfono o mensaje, no lo hagas. "
                + "¿Quieres continuar? Di: sí, continuar, o di: mejor no.";
    }

    private static String joinReasons(List<String> reasons) {
        if (reasons.size() <= 1) {
            return String.join("", reasons);
        }
        return String.join(", ", reasons.subList(0, reasons.size() - 1)) + " y " + reasons.get(reasons.size() - 1);
    }

    /** La persona vio el aviso y decidió seguir: el envío continúa hacia la confirmación por voz. */
    private DialogReply continueAfterWarning(DialogSession session) {
        session.riskAcknowledged = true;
        shield.record(session.userId(), "CONTINUED", "monto=" + session.amountCentavos);
        return advanceTransfer(session);
    }

    private DialogReply stopForFraud(DialogSession session) {
        shield.record(session.userId(), "STOPPED", "dijo que alguien más se lo pide");
        abandon(session);
        return reply(session, "Cancelé el envío. No se movió dinero. Ningún banco ni autoridad te pide mover "
                + "tu dinero por teléfono o mensaje. Si te siguen presionando, cuelga y llama tú a tu banco.");
    }

    /** Abandona lo que estuviera en curso, cancelando la operación pendiente si la hay. */
    private static String conceptWithoutFrequency(String concept) {
        if (concept == null) {
            return null;
        }
        String clean = RecurringCharges.Frequency.strip(concept);
        return clean.isBlank() ? null : clean;
    }

    private void abandon(DialogSession session) {
        if (session.pendingOperationId != null) {
            confirmations.cancel(session.userId(), session.pendingOperationId);
        }
        session.reset();
    }

    private static String attemptsText(int left) {
        return left == 1 ? "Te queda 1 intento." : "Te quedan " + left + " intentos.";
    }

    private static String names(List<Contact> contacts) {
        return contacts.stream().map(Contact::displayName).collect(Collectors.joining(", "));
    }

    private static DialogReply reply(DialogSession session, String say) {
        return new DialogReply(say, session.state, null, null, null);
    }
}
