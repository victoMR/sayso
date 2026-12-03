package mx.vozpagos.dialog;

import static mx.vozpagos.TestSupport.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import mx.vozpagos.TestSupport.Fixture;
import mx.vozpagos.dialog.AiInterpretationTest.ScriptedInterpreter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Cobro que llega al celular de quien paga: el número lo leen las reglas y no sale de ellas. */
class PushChargeTest {

    private Fixture f;
    private ScriptedInterpreter ai;
    private DialogEngine engine;
    private DialogSession session;

    @BeforeEach
    void setUp() {
        f = new Fixture();
        ai = new ScriptedInterpreter();
        engine = new DialogEngine(f.gateway, f.confirmations, f.settings, ai);
        session = new DialogSession("s1", USER, f.clock.instant());
    }

    private DialogReply say(String text) {
        return engine.handle(session, text);
    }

    @Test
    void thePhoneIsNotMistakenForTheAmountAndIsReadBackBeforeCharging() {
        DialogReply r = say("cóbrale 300 pesos al 55 1234 5678 por clases");
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, r.state());
        assertTrue(r.say().contains("300 pesos"), r.say());
        assertTrue(r.say().contains("55 12 34 56 78"), r.say());

        DialogReply done = say("sí");
        assertNotNull(done.charge());
        assertTrue(done.charge().push());
        assertEquals("5678", done.charge().phoneTail());
        assertEquals(30_000L, done.charge().amountCentavos());
        assertEquals("clases", done.charge().concept());
        assertTrue(done.say().contains("5 6 7 8"), done.say());
    }

    @Test
    void theInterpreterAndTheHistoryNeverSeeTheNumber() {
        say("cóbrale 300 pesos al celular 55-1234-5678");
        say("que sean 350");
        assertFalse(ai.seen.isEmpty());
        for (IntentInterpreter.Context c : ai.seen) {
            String all = c.utterance() + " " + c.conversation() + " " + c.inProgress();
            assertFalse(all.replaceAll("[^0-9]", "").contains("5512345678"), all);
            assertFalse(all.contains("55 12 34 56 78"), all);
        }
    }

    @Test
    void thePhoneCanBeAddedWhileTheChargeIsBeingConfirmed() {
        say("cobra 200 pesos por café");
        DialogReply r = say("al 5512345678");
        assertEquals(DialogState.AWAITING_CHARGE_CONFIRMATION, r.state());
        assertTrue(r.say().contains("55 12 34 56 78"), r.say());
        assertTrue(say("sí").charge().push());
    }

    @Test
    void aChargeWithoutPhoneStillComesWithACode() {
        say("cobra 200 pesos por café");
        DialogReply done = say("sí");
        assertFalse(done.charge().push());
    }

    @Test
    void tenDigitsOfMoneyAreNotAPhone() {
        DialogReply r = say("cobra 5512345678 pesos");
        assertFalse(r.say().contains("celular"), r.say());
        assertEquals(DialogState.AWAITING_CHARGE_AMOUNT, r.state());
    }

    @Test
    void aRecurringChargeDropsThePhoneAndSaysSo() {
        DialogReply r = say("cobra 300 pesos cada semana al 5512345678 por clases");
        assertTrue(r.say().contains("salen con código"), r.say());
        DialogReply done = say("sí");
        assertFalse(done.charge().push());
    }

    @Test
    void aNumberAloneOutsideAChargeAsksWhatToDo() {
        DialogReply r = say("5512345678");
        assertEquals(DialogState.IDLE, r.state());
        assertTrue(r.say().contains("número"), r.say());
    }
}
