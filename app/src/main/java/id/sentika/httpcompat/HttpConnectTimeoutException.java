package id.sentika.httpcompat;

/** Pengganti java.net.http.HttpConnectTimeoutException. */
public class HttpConnectTimeoutException extends HttpTimeoutException {
    public HttpConnectTimeoutException(String message) {
        super(message);
    }
}
