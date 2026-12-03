package mx.vozpagos.api;

import org.springframework.http.HttpStatus;

/** Error de la API con código HTTP y mensaje en español apto para el usuario. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;

    public ApiException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
