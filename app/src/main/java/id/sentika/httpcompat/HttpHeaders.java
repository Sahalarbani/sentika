package id.sentika.httpcompat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.BiPredicate;

/** Pengganti java.net.http.HttpHeaders (subset yang dipakai library). */
public final class HttpHeaders {
    private final Map<String, List<String>> headers;

    private HttpHeaders(Map<String, List<String>> headers) {
        Map<String, List<String>> copy = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        headers.forEach((k, v) -> {
            if (k != null) copy.put(k, Collections.unmodifiableList(new ArrayList<>(v)));
        });
        this.headers = Collections.unmodifiableMap(copy);
    }

    public static HttpHeaders of(Map<String, List<String>> headerMap,
                                 BiPredicate<String, String> filter) {
        Map<String, List<String>> filtered = new LinkedHashMap<>();
        headerMap.forEach((k, values) -> {
            if (k == null) return;
            List<String> kept = new ArrayList<>();
            for (String v : values) {
                if (filter.test(k, v)) kept.add(v);
            }
            if (!kept.isEmpty()) filtered.put(k, kept);
        });
        return new HttpHeaders(filtered);
    }

    public Optional<String> firstValue(String name) {
        List<String> values = headers.get(name);
        return (values == null || values.isEmpty())
                ? Optional.empty() : Optional.of(values.get(0));
    }

    public List<String> allValues(String name) {
        List<String> values = headers.get(name);
        return values == null ? List.of() : values;
    }

    public Map<String, List<String>> map() {
        return headers;
    }
}
