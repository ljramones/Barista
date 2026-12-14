package org.dynamisengine.barista.client;

import com.fasterxml.jackson.databind.JsonNode;
import org.dynamisengine.barista.protocol.Wire;
import static org.dynamisengine.barista.protocol.Wire.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class BaristaClient implements AutoCloseable {
    private static final ScheduledThreadPoolExecutor DEADLINES = new ScheduledThreadPoolExecutor(1,
        Thread.ofPlatform().daemon(true).name("barista-client-deadline").factory());
    static { DEADLINES.setRemoveOnCancelPolicy(true); }
    private static final class ResponseDeadline implements AutoCloseable {
        private final ScheduledFuture<?> task;
        ResponseDeadline(InputStream stream) {
            task = DEADLINES.schedule(() -> {
                try { stream.close(); } catch (IOException ignored) {}
            }, 4, TimeUnit.MINUTES);
        }
        public void close() { task.cancel(false); }
    }
    public static final class Failure extends IOException {
        public final int exit;
        Failure(int exit, String message) { super(message); this.exit = exit; }
    }
    private final Path home;
    private final URI base;
    private final HttpClient http;
    public BaristaClient(Path home) throws IOException {
        this.home = home;
        Wire.Discovery config;
        try { config = JSON.readValue(home.resolve("discovery.json").toFile(), Wire.Discovery.class); }
        catch (IOException e) { throw new Failure(3, "Service unavailable. Start barista serve."); }
        if (config.version() != 1 || config.port() <= 0 || config.port() > 65535) throw new Failure(3, "Invalid service discovery");
        base = URI.create("http://127.0.0.1:" + config.port());
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }
    private HttpResponse<InputStream> send(String path, String method, HttpRequest.BodyPublisher body, boolean operator, UUID id, String type)
            throws IOException, InterruptedException {
        String credential = Files.readString(home.resolve(operator ? "operator.token" : "inference.token")).trim();
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofMinutes(4))
            .header("Authorization", "Bearer " + credential).header("Content-Type", type).method(method, body);
        if (id != null) request.header("X-Request-ID", id.toString());
        try { return http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream()); }
        catch (ConnectException e) { throw new Failure(3, "Service unavailable. Start barista serve."); }
    }
    private static JsonNode json(InputStream in) throws IOException {
        return JSON.readTree(Wire.bounded(in, RESPONSE_LIMIT));
    }
    private static void check(HttpResponse<InputStream> r) throws IOException {
        if (r.statusCode() / 100 == 2) return;
        var response = json(r.body());
        if (response == null) throw new Failure(5, "Incomplete error response");
        var err = response.path("error");
        throw new Failure(r.statusCode() == 503 ? 3 : r.statusCode() < 500 ? 4 : 5,
            err.path("code").asText("error") + ": " + err.path("message").asText("Request failed"));
    }
    private JsonNode operation(String path, String method, HttpRequest.BodyPublisher body, boolean operator, String type) throws Exception {
        var r = send(path, method, body, operator, null, type);
        try (var in = r.body(); var deadline = new ResponseDeadline(in)) { check(r); return json(in); }
    }
    @Override public void close() { http.close(); }
    private static String alias(String name) {
        if (!name.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")) throw new IllegalArgumentException("Invalid model alias");
        return name;
    }
    public JsonNode status() throws Exception { return operation(LOCAL+"/status", "GET", HttpRequest.BodyPublishers.noBody(), true, "application/json"); }
    public JsonNode models() throws Exception { return operation(LOCAL+"/models", "GET", HttpRequest.BodyPublishers.noBody(), true, "application/json"); }
    public JsonNode install(Path file, String name) throws Exception {
        return operation(LOCAL+"/imports?alias="+alias(name), "POST", HttpRequest.BodyPublishers.ofFile(file), true, "application/octet-stream");
    }
    public JsonNode stop(String name) throws Exception { return operation(LOCAL+"/models/"+alias(name)+"/stop", "POST", HttpRequest.BodyPublishers.noBody(), true, "application/json"); }
    public JsonNode remove(String name) throws Exception { return operation(LOCAL+"/models/"+alias(name), "DELETE", HttpRequest.BodyPublishers.noBody(), true, "application/json"); }
    public JsonNode cancel(UUID id) throws Exception { return operation(LOCAL+"/requests/"+id+"/cancel", "POST", HttpRequest.BodyPublishers.noBody(), false, "application/json"); }

    public JsonNode generate(UUID id, Map<String,Object> data, boolean chat, Consumer<String> content) throws Exception {
        var body = HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(data));
        var r = send(chat ? "/v1/chat/completions" : "/v1/completions", "POST", body, false, id, "application/json");
        try (var in = r.body(); var deadline = new ResponseDeadline(in)) {
            check(r);
            if (!Boolean.TRUE.equals(data.get("stream"))) {
                var result = json(in);
                if (result == null || !result.path("choices").isArray() || result.path("choices").isEmpty())
                    throw new Failure(5, "Incomplete generation response");
                return result;
            }
            if (!r.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"))
                throw new Failure(5, "Expected a streaming response");
            return readEvents(in, chat, content);
        }
    }
    static JsonNode readEvents(InputStream in, boolean chat, Consumer<String> content) throws IOException {
        JsonNode terminal = null;
        var line = new ByteArrayOutputStream();
        var buffered = new BufferedInputStream(in);
        int received = 0;
        for (int b; (b = buffered.read()) != -1;) {
            if (++received > RESPONSE_LIMIT) throw new Failure(5, "Stream exceeded output limit");
            if (b != '\n') { line.write(b); continue; }
            String event = StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(line.toByteArray())).toString().stripTrailing();
            line.reset();
            if (event.isEmpty() || event.startsWith(":")) continue;
            if (!event.startsWith("data: ")) throw new Failure(5, "Invalid stream event");
            String value = event.substring(6);
            if (value.equals("[DONE]")) {
                if (terminal == null) throw new Failure(5, "Stream ended without a final result");
                return terminal;
            }
            if (terminal != null) throw new Failure(5, "Unexpected event after final result");
            JsonNode msg = JSON.readTree(value);
            if (msg.has("error")) throw new Failure(5, "Generation interrupted: " + msg.path("error").path("code").asText());
            JsonNode choice = msg.path("choices").path(0);
            if (choice.isMissingNode()) throw new Failure(5, "Missing stream choice");
            content.accept(chat ? choice.path("delta").path("content").asText("") : choice.path("text").asText(""));
            if (choice.hasNonNull("finish_reason") && msg.has("usage") && msg.has("barista")) terminal = msg;
        }
        throw new Failure(5, "Connection closed before the stream completed");
    }
}
