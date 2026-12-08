package mx.vozpagos.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/** La limpieza del texto libre que llega a la API. */
class TextTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void quitaEtiquetasControlesYMarcasDeDireccionYJuntaEspacios() {
        assertThat(Text.clean("  <script>alert(1)</script>  hola\tmundo\n", 120)).isEqualTo("scriptalert(1)/script hola mundo");
        assertThat(Text.clean("pan\u0000 con\u0007 queso", 120)).isEqualTo("pan con queso");
        // Marcas que cambian el sentido de lectura (RLO) y espacios de ancho cero.
        assertThat(Text.clean("ana‮abc​xyz", 120)).isEqualTo("anaabcxyz");
    }

    @Test
    void noTocaLoQueEsTextoNormalEnEspanol() {
        assertThat(Text.clean("Tacos de canasta · 3 x $12.50 ¿ñandú? Ünico — «ok» 🌮", 120))
                .isEqualTo("Tacos de canasta · 3 x $12.50 ¿ñandú? Ünico — «ok» 🌮");
        // Las comillas y el apóstrofo no se tocan: no hay SQL, y el texto nunca se interpreta como HTML.
        assertThat(Text.clean("O'Brien \"el güero\"", 120)).isEqualTo("O'Brien \"el güero\"");
        assertThat(Text.clean((String) null, 120)).isNull();
        assertThat(Text.clean("   ", 120)).isEmpty();
    }

    @Test
    void unTextoDemasiadoLargoSeRechaza() {
        assertThat(Text.clean("a".repeat(120), 120)).hasSize(120);
        assertThatThrownBy(() -> Text.clean("a".repeat(121), 120)).isInstanceOf(IllegalArgumentException.class);
        // Mucho antes de normalizar: un texto de megas ni se recorre.
        assertThatThrownBy(() -> Text.clean("a".repeat(5_000_000), 120)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Text.capped("x".repeat(201), 200)).isInstanceOf(IllegalArgumentException.class);
        assertThat(Text.capped("clave1234", 200)).isEqualTo("clave1234");
        assertThatThrownBy(() -> Text.clean(java.util.Collections.nCopies(101, "x"), 10)).isInstanceOf(IllegalArgumentException.class);
        assertThat(Text.clean(List.of("<b>Ana", "Luis"), 10)).containsExactly("bAna", "Luis");
    }

    @Test
    void lasSolicitudesLlegaLimpiasDesdeElJson() throws Exception {
        var tab = JSON.readValue("{\"name\":\"<img src=x onerror=alert(1)>  Ana\\u202E\",\"amountCentavos\":1000}",
                BooksController.TabRequest.class);
        assertThat(tab.name()).isEqualTo("img src=x onerror=alert(1) Ana");
        assertThat(tab.amountCentavos()).isEqualTo(1000L);

        var said = JSON.readValue("{\"text\":\"cobra 150 pesos \\u0000 por tacos\"}", Dtos.UtteranceRequest.class);
        assertThat(said.text()).isEqualTo("cobra 150 pesos por tacos");
    }

    @Test
    void unaSolicitudConTextoEnormeNiSeConstruye() {
        String huge = "{\"name\":\"" + "a".repeat(300) + "\"}";
        assertThatThrownBy(() -> JSON.readValue(huge, DeskController.SellerRequest.class))
                .isInstanceOf(JsonMappingException.class);
        String longEmail = "{\"email\":\"" + "a".repeat(201) + "@x.com\",\"password\":\"x\"}";
        assertThatThrownBy(() -> JSON.readValue(longEmail, AuthController.LoginRequest.class))
                .isInstanceOf(JsonMappingException.class);
    }
}
