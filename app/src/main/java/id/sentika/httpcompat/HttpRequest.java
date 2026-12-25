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

/**
 * Pengganti java.net.http.HttpRequest (subset yang dipakai library).
 *
 * PENTING: jenis tipe harus sama persis dengan JDK asli. Di JDK,
 * HttpRequest adalah abstract class dan HttpRequest.Builder adalah
 * INTERFACE. Shim v1.1.0 membuat Builder sebagai class dan aplikasi
 * crash di HP user dengan IncompatibleClassChangeError saat bytecode
 * library memanggilnya dengan invokeinterface. Verifikasi otomatis:
 * tools/verify_shim_refs.py jalan di CI.
 */
public abstract class HttpRequest {
    protected HttpRequest() {}

    public abstract URI uri();
    public abstract String method();
    public abstract HttpHeaders headers();
    public abstract Optional<BodyPublisher> bodyPublisher();
    public abstract Optional<Duration> timeout();
    public abstract boolean expectContinue();
    public abstract Optional<HttpClient.Version> version();

    public static Builder newBuilder() { return new BuilderImpl(); }
    public static Builder newBuilder(URI uri) { return new BuilderImpl().uri(uri); }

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

    /** Interface, sama seperti java.net.http.HttpRequest.Builder di JDK. */
    public interface Builder {
        Builder uri(URI uri);
        Builder header(String name, String value);
        Builder headers(String... headers);
        Builder timeout(Duration duration);
        Builder expectContinue(boolean enable);
        Builder version(HttpClient.Version version);
        Builder setHeader(String name, String value);
        Builder GET();
        Builder DELETE();
        Builder POST(BodyPublisher bodyPublisher);
        Builder PUT(BodyPublisher bodyPublisher);
        Builder method(String method, BodyPublisher bodyPublisher);
        HttpRequest build();
    }

    private static final class BuilderImpl implements Builder {
        private URI uri;
        private String method = "GET";
        private final Map<String, List<String>> headers = new LinkedHashMap<>();
        private BodyPublisher bodyPublisher;
        private Duration timeout;
        private boolean expectContinue;
        private HttpClient.Version version;

        @Override public Builder uri(URI uri) { this.uri = uri; return this; }
        @Override public Builder timeout(Duration timeout) {
            this.timeout = timeout; return this;
        }
        @Override public Builder expectContinue(boolean enable) {
            this.expectContinue = enable; return this;
        }
        @Override public Builder version(HttpClient.Version version) {
            this.version = version; return this;
        }
        @Override public Builder setHeader(String name, String value) {
            headers.put(name, new ArrayList<>(List.of(value)));
            return this;
        }
        @Override public Builder header(String name, String value) {
            headers.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
            return this;
        }
        @Override public Builder headers(String... headers) {
            if (headers.length % 2 != 0) {
                throw new IllegalArgumentException("jumlah header harus genap");
            }
            for (int i = 0; i < headers.length; i += 2) {
                header(headers[i], headers[i + 1]);
            }
            return this;
        }
        @Override public Builder GET() {
            this.method = "GET"; this.bodyPublisher = null; return this;
        }
        @Override public Builder DELETE() {
            this.method = "DELETE"; this.bodyPublisher = null; return this;
        }
        @Override public Builder POST(BodyPublisher publisher) {
            this.method = "POST"; this.bodyPublisher = publisher; return this;
        }
        @Override public Builder PUT(BodyPublisher publisher) {
            this.method = "PUT"; this.bodyPublisher = publisher; return this;
        }
        @Override public Builder method(String method, BodyPublisher publisher) {
            this.method = method; this.bodyPublisher = publisher; return this;
        }
        @Override public HttpRequest build() { return new Impl(this); }
    }

    private static final class Impl extends HttpRequest {
        private final URI uri;
        private final String method;
        private final Map<String, List<String>> headers;
        private final BodyPublisher bodyPublisher;
        private final Duration timeout;
        private final boolean expectContinue;
        private final HttpClient.Version version;

        Impl(BuilderImpl b) {
            this.uri = b.uri;
            this.method = b.method;
            this.headers = b.headers;
            this.bodyPublisher = b.bodyPublisher;
            this.timeout = b.timeout;
            this.expectContinue = b.expectContinue;
            this.version = b.version;
        }

        @Override public URI uri() { return uri; }
        @Override public String method() { return method; }
        @Override public HttpHeaders headers() {
            return HttpHeaders.of(headers, (k, v) -> true);
        }
        @Override public Optional<BodyPublisher> bodyPublisher() {
            return Optional.ofNullable(bodyPublisher);
        }
        @Override public Optional<Duration> timeout() {
            return Optional.ofNullable(timeout);
        }
        @Override public boolean expectContinue() { return expectContinue; }
        @Override public Optional<HttpClient.Version> version() {
            return Optional.ofNullable(version);
        }
    }
}
