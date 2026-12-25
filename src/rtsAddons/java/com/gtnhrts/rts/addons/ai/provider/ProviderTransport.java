package com.gtnhrts.rts.addons.ai.provider;

import java.io.InputStream;
import java.net.URI;
import java.util.Map;

/** Injectable HTTP boundary; tests use a deterministic fake and never open a socket. */
public interface ProviderTransport {
    Response send(Request request, CancelToken cancel) throws Exception;
    record Request(String method, URI uri, Map<String, String> headers, String body, int connectTimeoutMs,
            int readTimeoutMs, int totalTimeoutMs) {
        public Request { headers = Map.copyOf(headers); }
    }
    record Response(int status, Map<String, String> headers, InputStream body) implements AutoCloseable {
        public Response {
            headers = Map.copyOf(headers); body = body == null ? InputStream.nullInputStream() : body;
        }
        public String header(String name) {
            for (Map.Entry<String, String> e : headers.entrySet()) if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
            return null;
        }
        @Override public void close() throws java.io.IOException { body.close(); }
    }
}
