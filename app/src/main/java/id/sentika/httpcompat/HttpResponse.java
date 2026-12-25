package id.sentika.httpcompat;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import javax.net.ssl.SSLSession;

/** Pengganti java.net.http.HttpResponse (subset yang dipakai library). */
public interface HttpResponse<T> {
    int statusCode();
    HttpRequest request();
    Optional<HttpResponse<T>> previousResponse();
    HttpHeaders headers();
    T body();
    Optional<SSLSession> sslSession();
    URI uri();
    HttpClient.Version version();

    interface ResponseInfo {
        int statusCode();
        HttpHeaders headers();
        HttpClient.Version version();
    }

    interface BodyHandler<T> {
        BodySubscriber<T> apply(ResponseInfo responseInfo);
    }

    interface BodySubscriber<T> extends Flow.Subscriber<List<ByteBuffer>> {
        CompletionStage<T> getBody();
    }

    final class BodyHandlers {
        private BodyHandlers() {}

        public static BodyHandler<String> ofString() {
            return ofString(StandardCharsets.UTF_8);
        }

        public static BodyHandler<String> ofString(Charset charset) {
            return info -> new BytesSubscriber<>(
                    bytes -> new String(bytes, charset));
        }

        public static BodyHandler<byte[]> ofByteArray() {
            return info -> new BytesSubscriber<>(bytes -> bytes);
        }
    }

    final class BytesSubscriber<T> implements BodySubscriber<T> {
        interface Converter<T> { T convert(byte[] bytes); }

        private final Converter<T> converter;
        private final CompletableFuture<T> future = new CompletableFuture<>();
        private java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();

        BytesSubscriber(Converter<T> converter) { this.converter = converter; }

        @Override public void onSubscribe(Flow.Subscription subscription) {
            subscription.request(Long.MAX_VALUE);
        }
        @Override public void onNext(List<ByteBuffer> item) {
            for (ByteBuffer buf : item) {
                byte[] chunk = new byte[buf.remaining()];
                buf.get(chunk);
                buffer.write(chunk, 0, chunk.length);
            }
        }
        @Override public void onError(Throwable throwable) {
            future.completeExceptionally(throwable);
        }
        @Override public void onComplete() {
            future.complete(converter.convert(buffer.toByteArray()));
        }
        @Override public CompletionStage<T> getBody() { return future; }
    }
}
