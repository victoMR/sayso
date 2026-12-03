package mx.vozpagos.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class AmountParserTest {

    private static long centavos(String text) {
        OptionalLong value = AmountParser.parseCentavos(text, false);
        assertTrue(value.isPresent(), "debería encontrar un monto en: " + text);
        return value.getAsLong();
    }

    @Test
    void numberWords() {
        assertEquals(25_000L, centavos("doscientos cincuenta pesos"));
        assertEquals(150_000L, centavos("mil quinientos"));
        assertEquals(2_100L, centavos("veintiún pesos"));
        assertEquals(4_500L, centavos("cuarenta y cinco pesos"));
        assertEquals(10_000L, centavos("cien pesos"));
        assertEquals(12_000L, centavos("ciento veinte pesos"));
        assertEquals(99_900L, centavos("novecientos noventa y nueve pesos"));
        assertEquals(120_000_000L, centavos("un millón doscientos mil pesos"));
    }

    @Test
    void wordsWithCentavos() {
        assertEquals(200_050L, centavos("dos mil pesos con cincuenta centavos"));
    }

    @Test
    void digits() {
        assertEquals(25_000L, centavos("250 pesos"));
        assertEquals(125_050L, centavos("$1,250.50"));
        assertEquals(250_000L, centavos("2 mil 500"));
        assertEquals(1_050L, centavos("10.5 pesos"));
    }

    @Test
    void amountInsideSentence() {
        assertEquals(25_000L, centavos("haz una transferencia a Juan de doscientos cincuenta pesos"));
        assertEquals(100L, centavos("mándale un peso a Luis"));
    }

    @Test
    void articlesAreNotAmounts() {
        assertTrue(AmountParser.parseCentavos("haz una transferencia", false).isEmpty());
        assertTrue(AmountParser.parseCentavos("quiero cobrar", false).isEmpty());
        assertEquals(100L, AmountParser.parseCentavos("uno", true).orElse(-1));
    }

    @Test
    void absurdNumbersAreRejectedNotOverflowed() {
        assertTrue(AmountParser.parseCentavos("99999999999999999999999 pesos", false).isEmpty());
    }

    @Test
    void spanishNumbersRejectsNonNumbers() {
        assertTrue(SpanishNumbers.parse(List.of("hola")).isEmpty());
        assertEquals(2_500_000L, SpanishNumbers.parse(List.of("dos", "millones", "quinientos", "mil")).orElse(-1));
    }

    @Test
    void moneyFormatting() {
        assertEquals("1,250 pesos con 50 centavos", Money.spoken(125_050L));
        assertEquals("1 peso", Money.spoken(100L));
        assertEquals("$12,500.00", Money.display(1_250_000L));
    }
}
