package mx.vozpagos.payments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;

/** Servidor local que imita las rutas de la API de Pey que usa la app. No sale a internet. */
public final class FakePey implements AutoCloseable {

    public static final String KEY = "llave-de-prueba";
    private static final ObjectMapper JSON = new ObjectMapper();

    public record Call(String method, String path, String authorization, JsonNode body) {
    }

    public final List<Call> calls = new CopyOnWriteArrayList<>();
    /** Pagos que devuelve la consulta de transacciones de un código: {"id":..,"status":..,"amount":..}. */
    public final List<String> qrPayments = new ArrayList<>();
    public volatile String nextQrId = "35a13c183a";
    public volatile String nextPushId = "01M3QR5E7XHXMNZDEPFH3JAWS0";
    public volatile String pushStatus = "PENDING";
    public volatile String nextLinkId = "01LINK0000000000000000000";
    public volatile String nextBankId = "01BANK0000000000000000000A";
    /** Lo que responde la consulta de una cuenta bancaria. */
    public volatile String bankStatus = "PENDING";
    public volatile String bankError = "";
    /** Verdadero para que el registro de una cuenta se rechace como CLABE inválida. */
    public volatile boolean rejectClabe;
    /** Si no es 0, toda solicitud responde con este estado y un error del estilo de Pey. */
    public volatile int failWith;
    /**
     * Fallas para las siguientes solicitudes, una por solicitud y en orden: un estado HTTP, o
     * {@link #NO_RESPONSE} para cortar la conexión sin contestar. Al vaciarse, todo vuelve a responder bien.
     */
    public final Deque<Integer> failNext = new ConcurrentLinkedDeque<>();
    public static final int NO_RESPONSE = -1;

    private final HttpServer server;

    public FakePey() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] in = exchange.getRequestBody().readAllBytes();
            calls.add(new Call(exchange.getRequestMethod(), path,
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    in.length == 0 ? null : JSON.readTree(in)));
            int status = 200;
            String out;
            Integer once = failNext.poll();
            if (once != null && once == NO_RESPONSE) {
                exchange.close();
                return;
            }
            if (once != null) {
                status = once;
                out = "{\"error\":{\"message\":\"Try later\",\"type\":\"UNAVAILABLE\",\"requestId\":\"r2\"}}";
            } else if (failWith != 0) {
                status = failWith;
                out = "{\"error\":{\"message\":\"Invalid API key\",\"type\":\"UNAUTHORIZED\",\"requestId\":\"r1\"}}";
            } else if (path.equals("/codi/qr")) {
                status = 201;
                out = "{\"id\":\"" + nextQrId + "\",\"qrString\":\"{\\\"TYP\\\":1,\\\"v\\\":\\\"01\\\",\\\"ic\\\":0,"
                        + "\\\"IDC\\\":\\\"" + nextQrId + "\\\"}\",\"qrImage\":null}";
            } else if (path.equals("/codi/pn")) {
                out = "{\"transactionId\":\"" + nextPushId + "\",\"codiId\":\"12345678901234567890\"}";
            } else if (path.equals("/payment-link/create")) {
                out = "{\"id\":\"" + nextLinkId + "\",\"url\":\"https://app.pey.mx/payment-link/" + nextLinkId
                        + "\"}";
            } else if (path.equals("/bank-account") && rejectClabe) {
                status = 400;
                out = "{\"error\":{\"message\":\"clabe is not valid\",\"type\":\"INVALID_CLABE\","
                        + "\"requestId\":\"r3\"}}";
            } else if (path.equals("/bank-account")) {
                out = "{\"id\":\"" + nextBankId + "\",\"codiStatus\":\"PENDING\"}";
            } else if (path.startsWith("/bank-account/")) {
                out = "{\"id\":\"" + path.substring("/bank-account/".length()) + "\",\"alias\":\"SaySo\","
                        + "\"entity\":\"PERSON\",\"codiStatus\":\"" + bankStatus + "\""
                        + (bankError.isEmpty() ? "" : ",\"errorMessage\":\"" + bankError + "\"")
                        + ",\"dateCreated\":1}";
            } else if (path.startsWith("/transaction/codi/qr/")) {
                out = "{\"items\":[" + String.join(",", qrPayments) + "],\"nextToken\":null}";
            } else if (path.startsWith("/transaction/")) {
                out = "{\"id\":\"" + path.substring("/transaction/".length()) + "\",\"status\":\"" + pushStatus
                        + "\",\"amount\":100}";
            } else {
                status = 404;
                out = "{\"error\":{\"message\":\"Not found\",\"type\":\"NOT_FOUND\",\"requestId\":\"r1\"}}";
            }
            byte[] bytes = out.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    /** Una CLABE inventada pero bien formada: 17 dígitos más su verificador. */
    public static String clabe(String first17) {
        return first17 + Clabe.checkDigit(first17);
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public Call last() {
        return calls.get(calls.size() - 1);
    }

    public long count(String pathPrefix) {
        return calls.stream().filter(c -> c.path().startsWith(pathPrefix)).count();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
