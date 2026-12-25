package id.sentika.httpcompat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.CookieHandler;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.net.ssl.SSLSession;

/**
 * Pengganti java.net.http.HttpClient berbasis HttpURLConnection, subset
 * yang dipakai TikTokLiveJava: builder (redirect, cookie, timeout,
 * proxy selector) dan send() sinkron. Android tidak menyediakan
 * java.net.http, jadi jar library di-patch ke paket ini saat build CI
 * (tools/patch_tiktok_jar.py).
 *
 * PENTING: jenis tipe harus sama persis dengan JDK asli: HttpClient
 * abstract class, HttpClient.Builder INTERFACE. Shim v1.1.0 membuat
 * Builder sebagai class; itu kelas crash IncompatibleClassChangeError
 * yang sama dengan HttpRequest.Builder. Lihat tools/verify_shim_refs.py.
 */
public abstract class HttpClient {
    public enum Version { HTTP_1_1, HTTP_2 }
    public enum Redirect { NEVER, ALWAYS, NORMAL }

    protected HttpClient() {}

    public static Builder newBuilder() { return new BuilderImpl(); }
    public static HttpClient newHttpClient() { return new BuilderImpl().build(); }

    public abstract Redirect followRedirects();
    public abstract Optional<Duration> connectTimeout();
    public abstract Optional<CookieHandler> cookieHandler();
    public abstract Optional<ProxySelector> proxy();
    public abstract Version version();

    public abstract <T> HttpResponse<T> send(HttpRequest request,
                                    HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException;

    /** Interface, sama seperti java.net.http.HttpClient.Builder di JDK. */
    public interface Builder {
        Builder cookieHandler(CookieHandler cookieHandler);
        Builder connectTimeout(Duration duration);
        Builder executor(java.util.concurrent.Executor executor);
        Builder followRedirects(Redirect policy);
        Builder version(Version version);
        Builder priority(int priority);
        Builder proxy(ProxySelector proxySelector);
        Builder authenticator(java.net.Authenticator authenticator);
        HttpClient build();
    }

    private static final class BuilderImpl implements Builder {
        private Redirect followRedirects = Redirect.NEVER;
        private Duration connectTimeout;
        private ProxySelector proxySelector;
        private CookieHandler cookieHandler;

        @Override public Builder followRedirects(Redirect redirect) {
            this.followRedirects = redirect; return this;
        }
        @Override public Builder connectTimeout(Duration timeout) {
            this.connectTimeout = timeout; return this;
        }
        @Override public Builder proxy(ProxySelector selector) {
            this.proxySelector = selector; return this;
        }
        @Override public Builder cookieHandler(CookieHandler handler) {
            this.cookieHandler = handler; return this;
        }
        @Override public Builder version(Version version) { return this; }
        @Override public Builder executor(java.util.concurrent.Executor e) {
            return this;
        }
        @Override public Builder priority(int priority) { return this; }
        @Override public Builder authenticator(java.net.Authenticator a) {
            return this;
        }
        @Override public HttpClient build() { return new Impl(this); }
    }

    private static final class Impl extends HttpClient {
    private final Redirect followRedirects;
    private final Duration connectTimeout;
    private final ProxySelector proxySelector;
    private final CookieHandler cookieHandler;

    Impl(BuilderImpl b) {
        this.followRedirects = b.followRedirects;
        this.connectTimeout = b.connectTimeout;
        this.proxySelector = b.proxySelector;
        this.cookieHandler = b.cookieHandler;
        if (b.cookieHandler != null && CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(b.cookieHandler);
        }
    }

    @Override public Redirect followRedirects() { return followRedirects; }
    @Override public Optional<Duration> connectTimeout() {
        return Optional.ofNullable(connectTimeout);
    }
    @Override public Optional<CookieHandler> cookieHandler() {
        return Optional.ofNullable(cookieHandler);
    }
    @Override public Optional<ProxySelector> proxy() {
        return Optional.ofNullable(proxySelector);
    }
    @Override public Version version() { return Version.HTTP_1_1; }

    @Override public <T> HttpResponse<T> send(HttpRequest request,
                                    HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException {
        URI uri = request.uri();
        String method = request.method();
        byte[] body = readBody(request);
        for (int hop = 0; hop <= 5; hop++) {
            HttpURLConnection conn = open(uri);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod(method);
            int timeoutMs = (int) request.timeout().orElse(
                    connectTimeout != null ? connectTimeout : Duration.ofSeconds(10)).toMillis();
            conn.setConnectTimeout(Math.max(timeoutMs, 1));
            conn.setReadTimeout(Math.max(timeoutMs, 1));
            request.headers().map().forEach((name, values) -> {
                for (String value : values) conn.addRequestProperty(name, value);
            });
            if (body != null && body.length > 0) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }
            }
            int code;
            try {
                code = conn.getResponseCode();
            } catch (SocketTimeoutException e) {
                throw new HttpConnectTimeoutException("timeout: " + e.getMessage());
            }
            Map<String, List<String>> headerMap = new LinkedHashMap<>();
            conn.getHeaderFields().forEach((k, v) -> {
                if (k != null) headerMap.put(k, new ArrayList<>(v));
            });
            HttpHeaders headers = HttpHeaders.of(headerMap, (k, v) -> true);

            boolean redirect = code == 301 || code == 302 || code == 303
                    || code == 307 || code == 308;
            String location = headers.firstValue("Location").orElse(null);
            if (redirect && location != null && followRedirects != Redirect.NEVER && hop < 5) {
                drainQuietly(conn);
                uri = uri.resolve(location);
                if (code == 303 || ((code == 301 || code == 302) && "POST".equals(method))) {
                    method = "GET";
                    body = null;
                }
                conn.disconnect();
                continue;
            }

            byte[] responseBytes = readResponse(conn, code);
            HttpResponse.ResponseInfo info = new HttpResponse.ResponseInfo() {
                @Override public int statusCode() { return code; }
                @Override public HttpHeaders headers() { return headers; }
                @Override public Version version() { return Version.HTTP_1_1; }
            };
            HttpResponse.BodySubscriber<T> subscriber = handler.apply(info);
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override public void request(long n) {}
                @Override public void cancel() {}
            });
            if (responseBytes.length > 0) {
                subscriber.onNext(List.of(ByteBuffer.wrap(responseBytes)));
            }
            subscriber.onComplete();
            T resultBody = subscriber.getBody().toCompletableFuture().join();
            URI finalUri = uri;
            return new HttpResponse<T>() {
                @Override public int statusCode() { return code; }
                @Override public HttpRequest request() { return request; }
                @Override public Optional<HttpResponse<T>> previousResponse() {
                    return Optional.empty();
                }
                @Override public HttpHeaders headers() { return headers; }
                @Override public T body() { return resultBody; }
                @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
                @Override public URI uri() { return finalUri; }
                @Override public Version version() { return Version.HTTP_1_1; }
            };
        }
        throw new IOException("terlalu banyak redirect");
    }

    private HttpURLConnection open(URI uri) throws IOException {
        Proxy proxy = null;
        if (proxySelector != null) {
            List<Proxy> proxies = proxySelector.select(uri);
            if (proxies != null) {
                for (Proxy p : proxies) {
                    if (p != null && p.type() != Proxy.Type.DIRECT) { proxy = p; break; }
                }
            }
        }
        return (HttpURLConnection) (proxy != null
                ? uri.toURL().openConnection(proxy)
                : uri.toURL().openConnection());
    }

    private byte[] readBody(HttpRequest request) {
        if (!request.bodyPublisher().isPresent()) return null;
        HttpRequest.BodyPublisher publisher = request.bodyPublisher().get();
        if (publisher instanceof HttpRequest.BytesBodyPublisher) {
            return ((HttpRequest.BytesBodyPublisher) publisher).bytes;
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        publisher.subscribe(new Flow.Subscriber<ByteBuffer>() {
            @Override public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            @Override public void onNext(ByteBuffer item) {
                byte[] chunk = new byte[item.remaining()];
                item.get(chunk);
                buffer.write(chunk, 0, chunk.length);
            }
            @Override public void onError(Throwable t) {}
            @Override public void onComplete() {}
        });
        return buffer.toByteArray();
    }

    private byte[] readResponse(HttpURLConnection conn, int code) throws IOException {
        InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (stream == null) return new byte[0];
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) out.write(chunk, 0, n);
            return out.toByteArray();
        }
    }

    private void drainQuietly(HttpURLConnection conn) {
        try {
            InputStream stream = conn.getInputStream();
            if (stream != null) stream.close();
        } catch (Exception ignored) {
        }
    }

    }
}
