package org.example.app.delivery;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Shared HTTP handling of the two targets: one client, authentication, and a uniform way to turn failures into DeliveryException. */
abstract class HttpTargetSupport implements DeliveryTarget {

    protected final String baseUrl;
    protected final HttpClient client;
    protected final HttpAuth auth;
    protected final Duration timeout;

    protected HttpTargetSupport(String baseUrl, HttpClient client, HttpAuth auth, Duration timeout) {
        if (baseUrl == null || baseUrl.isBlank()) throw new IllegalArgumentException("base-url is required");
        URI uri = URI.create(baseUrl.trim());
        if (uri.getScheme() == null || !(uri.getScheme().equals("http") || uri.getScheme().equals("https")) || uri.getHost() == null) {
            throw new IllegalArgumentException("base-url must be an http or https address, got: " + baseUrl);
        }
        this.baseUrl = baseUrl.trim().replaceAll("/+$", "");
        this.client = client;
        this.auth = auth;
        this.timeout = timeout;
    }

    protected HttpRequest.Builder request(String url) throws DeliveryException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(timeout);
        auth.apply(b);
        return b;
    }

    protected HttpResponse<String> send(HttpRequest request) throws DeliveryException {
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new DeliveryException("The server cannot be reached (" + request.uri().getHost() + "): " + e.getMessage(), true, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DeliveryException("Interrupted", true, e);
        }
    }

    /** Server errors, timeouts and rate limits may pass; everything else needs a person. */
    protected static boolean retryable(int status) { return status >= 500 || status == 408 || status == 429; }

    protected static String shorten(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 300 ? t.substring(0, 297) + "..." : t;
    }
}
