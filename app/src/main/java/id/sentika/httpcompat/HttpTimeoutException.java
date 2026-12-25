package id.sentika.httpcompat;

import java.io.IOException;

/** Pengganti java.net.http.HttpTimeoutException. */
public class HttpTimeoutException extends IOException {
    public HttpTimeoutException(String message) {
        super(message);
    }
}
