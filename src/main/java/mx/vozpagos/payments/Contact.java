package mx.vozpagos.payments;

import java.util.List;

/** Contacto (beneficiario) de una cuenta. */
public record Contact(String id, String displayName, List<String> aliases) {

    public Contact {
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
    }
}
