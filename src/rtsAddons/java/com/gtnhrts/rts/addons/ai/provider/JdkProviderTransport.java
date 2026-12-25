package com.gtnhrts.rts.addons.ai.provider;

import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** JDK HttpClient transport. Redirects are never followed; cancellation closes/cancels the request future. */
public final class JdkProviderTransport implements ProviderTransport {
    @Override
    public Response send(Request request, CancelToken cancel) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(request.connectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri()).timeout(Duration.ofMillis(request.readTimeoutMs()))
                .POST(HttpRequest.BodyPublishers.ofString(request.body()));
        request.headers().forEach(builder::header);
        CompletableFuture<HttpResponse<java.io.InputStream>> future = client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        cancel.onCancel(() -> future.cancel(true));
        HttpResponse<java.io.InputStream> response = future.get(request.readTimeoutMs(), TimeUnit.MILLISECONDS);
        Map<String, String> headers = new LinkedHashMap<>();
        response.headers().map().forEach((k, v) -> { if (!v.isEmpty()) headers.put(k, v.get(0)); });
        return new Response(response.statusCode(), headers, response.body());
    }
}
