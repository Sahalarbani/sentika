package id.sentika.httpcompat;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Pengganti java.net.http.HttpRequest (subset yang dipakai library). */
public final class HttpRequest {
    private final URI uri;
    private final String method;
    private final Map<String, List<String>> headers;
    private final BodyPublisher bodyPublisher;
    private final Duration timeout;

    private HttpRequest(Builder b) {
        this.uri = b.uri;
        this.method = b.method;
        this.headers = b.headers;
        this.bodyPublisher = b.bodyPublisher;
        this.timeout = b.timeout;
    }

    public URI uri() { return uri; }
    public String method() { return method; }
    public HttpHeaders headers() { return HttpHeaders.of(headers, (k, v) -> true); }
    public Optional<BodyPublisher> bodyPublisher() { return Optional.ofNullable(bodyPublisher); }
    public Optional<Duration> timeout() { return Optional.ofNullable(timeout); }

    public static Builder newBuilder() { return new Builder(); }
    public static Builder newBuilder(URI uri) { return new Builder().uri(uri); }

    public interface BodyPublisher extends Flow.Publisher<ByteBuffer> {
        default long contentLength() { return -1L; }
    }

    static final class BytesBodyPublisher implements BodyPublisher {
        final byte[] bytes;
        BytesBodyPublisher(byte[] bytes) { this.bytes = bytes; }
        @Override public long contentLength() { return bytes.length; }
        @Override public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override public void request(long n) {
                    if (bytes.length > 0) subscriber.onNext(ByteBuffer.wrap(bytes));
                    subscriber.onComplete();
                }
                @Override public void cancel() {}
            });
        }
    }

    public static final class BodyPublishers {
        private BodyPublishers() {}
        public static BodyPublisher ofString(String body) {
            return new BytesBodyPublisher(body.getBytes(StandardCharsets.UTF_8));
        }
        public static BodyPublisher ofByteArray(byte[] body) {
            return new BytesBodyPublisher(body.clone());
        }
        public static BodyPublisher noBody() {
            return new BytesBodyPublisher(new byte[0]);
        }
    }

    public static final class Builder {
        private URI uri;
        private String method = "GET";
        private final Map<String, List<String>> headers = new LinkedHashMap<>();
        private BodyPublisher bodyPublisher;
        private Duration timeout;

        public Builder uri(URI uri) { this.uri = uri; return this; }
        public Builder timeout(Duration timeout) { this.timeout = timeout; return this; }
        public Builder setHeader(String name, String value) {
            headers.put(name, new ArrayList<>(List.of(value)));
            return this;
        }
        public Builder header(String name, String value) {
            headers.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
            return this;
        }
        public Builder GET() { this.method = "GET"; this.bodyPublisher = null; return this; }
        public Builder POST(BodyPublisher publisher) {
            this.method = "POST"; this.bodyPublisher = publisher; return this;
        }
        public Builder method(String method, BodyPublisher publisher) {
            this.method = method; this.bodyPublisher = publisher; return this;
        }
        public HttpRequest build() { return new HttpRequest(this); }
    }
}
