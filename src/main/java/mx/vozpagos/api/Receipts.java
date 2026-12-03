package mx.vozpagos.api;

import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import mx.vozpagos.api.Dtos.ReceiptDto;
import mx.vozpagos.payments.Charge;
import mx.vozpagos.payments.ChargeStatus;
import mx.vozpagos.payments.DaySales;
import mx.vozpagos.text.Money;
import org.springframework.http.HttpStatus;

/** El comprobante de un cobro pagado, igual para quien cobra y para quien paga. No es una factura. */
final class Receipts {

    private static final DateTimeFormatter TIME = DateTimeFormatter
            .ofPattern("d 'de' MMMM 'de' yyyy, HH:mm", new Locale("es", "MX"));

    private Receipts() {
    }

    /** @param demo true si el pago fue simulado: el texto lo dice */
    static ReceiptDto of(Charge charge, boolean demo, Clock clock) {
        if (charge.status() != ChargeStatus.PAID) {
            throw new ApiException(HttpStatus.CONFLICT, "Ese cobro todavía no está pagado.");
        }
        String folio = charge.id().replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
        folio = folio.substring(Math.max(0, folio.length() - 10));
        String when = clock.instant().atZone(DaySales.MEXICO).format(TIME);
        String amount = Money.display(charge.amountCentavos());
        String text = "Comprobante de pago · SaySo\n"
                + amount + " MXN" + (charge.concept().isBlank() ? "" : " por " + charge.concept()) + "\n"
                + (demo ? "DEMOSTRACIÓN: pago simulado, no se movió dinero.\n" : "Pagado con CoDi.\n")
                + "Folio " + folio + " · emitido el " + when + " (hora de la Ciudad de México)\n"
                + "Comprobante informativo; no es una factura.";
        return new ReceiptDto(folio, amount, charge.concept(), when, demo, text);
    }
}
