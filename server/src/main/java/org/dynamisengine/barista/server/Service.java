package org.dynamisengine.barista.server;

import com.sun.net.httpserver.*;
import org.dynamisengine.barista.core.*;
import org.dynamisengine.barista.protocol.Wire;
import org.dynamisengine.barista.store.Catalog;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.dynamisengine.barista.protocol.Wire.*;

final class Service implements HttpHandler {
    private final Catalog catalog;
    private final Engine engine;
    private final Coordinator coordinator;
    private final Credentials credentials;
    private final Semaphore slots;
    Service(Catalog catalog, Engine engine, Coordinator coordinator, Credentials credentials, int connections) {
        this.catalog = catalog; this.engine = engine; this.coordinator = coordinator; this.credentials = credentials;
        slots = new Semaphore(connections);
    }
    public void handle(HttpExchange x) {
        UUID id = UUID.randomUUID();
        boolean admitted = slots.tryAcquire();
        try {
            if (!admitted) throw new Problem("busy", "Connection limit reached");
            if (x.getRequestHeaders().containsKey("Origin") || !("127.0.0.1:" + x.getLocalAddress().getPort()).equals(x.getRequestHeaders().getFirst("Host")))
                throw new Problem("forbidden", "Unexpected host or origin");
            var ids = x.getRequestHeaders().get("X-Request-ID");
            if (ids != null) {
                if (ids.size() != 1) throw Problem.invalid("Duplicate request ID");
                id = uuid(ids.getFirst());
            }
            x.getResponseHeaders().set("X-Request-ID", id.toString());
            String caller = credentials.caller(x.getRequestHeaders().getFirst("Authorization"));
            if (caller.isEmpty()) throw new Problem("unauthorized", "Bearer credential required");
            route(x, caller, id);
        } catch (Exception failure) {
            Throwable cause = failure;
            while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) cause = cause.getCause();
            Problem problem = switch (cause) {
                case Problem p -> p;
                case Wire.SizeLimit ignored -> new Problem("too_large", "Request exceeds size limit");
                case com.fasterxml.jackson.core.JsonProcessingException ignored -> Problem.invalid("Invalid JSON");
                default -> new Problem("internal", "Operation failed");
            };
            try {
                if (x.getResponseCode() == -1) {
                    x.getResponseHeaders().set("X-Request-ID", id.toString());
                    json(x, code(problem), Wire.error(problem.code(), problem.getMessage(), id.toString()));
                } else if ("text/event-stream".equals(x.getResponseHeaders().getFirst("Content-Type"))) {
                    event(x.getResponseBody(), JSON.writeValueAsString(Wire.error(problem.code(), problem.getMessage(), id.toString())));
                }
            } catch (IOException ignored) { /* Client disconnected. */ }
        } finally { x.close(); if (admitted) slots.release(); }
    }
    private static UUID uuid(String s) {
        try {
            UUID id = UUID.fromString(s);
            if (id.toString().equalsIgnoreCase(s)) return id;
        } catch (IllegalArgumentException ignored) {}
        throw Problem.invalid("Invalid request ID");
    }
    static int code(Problem p) {
        return switch (p.code()) {
            case "invalid_request", "unsupported_capability" -> 400;
            case "unauthorized" -> 401; case "forbidden" -> 403; case "not_found" -> 404;
            case "conflict", "cancelled" -> 409; case "too_large" -> 413;
            case "busy", "slow_reader", "deadline" -> 429; case "storage_full" -> 507;
            case "unavailable" -> 503; default -> 500;
        };
    }
    private void route(HttpExchange x, String caller, UUID id) throws Exception {
        String path = x.getRequestURI().getRawPath();
        String method = x.getRequestMethod();
        boolean op = caller.equals("operator");
        if (path.equals("/v1/models") && method.equals("GET")) {
            var models = catalog.list().stream().map(r -> Map.of("id", r.alias(), "object", "model", "owned_by", "local", "created", 0)).toList();
            json(x, 200, Map.of("object", "list", "data", models)); return;
        }
        if ((path.equals("/v1/completions") || path.equals("/v1/chat/completions")) && method.equals("POST")) {
            byte[] body = Wire.bounded(x.getRequestBody(), REQUEST_LIMIT);
            var completion = Completion.parse(JSON.readTree(body), path.contains("/chat/"));
            generate(x, id, caller, completion, body.length); return;
        }
        if (path.startsWith(LOCAL + "/requests/")) {
            String[] parts = path.substring((LOCAL + "/requests/").length()).split("/", -1);
            UUID target = uuid(parts[0]);
            if (parts.length == 1 && method.equals("GET")) { json(x, 200, coordinator.inspect(target, caller, op)); return; }
            if (parts.length == 2 && parts[1].equals("cancel") && method.equals("POST")) {
                coordinator.cancel(target, caller, op); json(x, 200, coordinator.inspect(target, caller, op)); return;
            }
        }
        if (!path.startsWith(LOCAL + "/")) throw new Problem("not_found", "Unknown operation");
        if (!op) throw new Problem("forbidden", "Operator credential required");
        String local = path.substring(LOCAL.length());
        if (method.equals("GET")) {
            switch (local) {
                case "/models" -> { json(x, 200, catalog.list()); return; }
                case "/metrics" -> { json(x, 200, coordinator.status()); return; }
                case "/status" -> {
                    var state = new LinkedHashMap<>(coordinator.status());
                    state.put("recovered_unreferenced_files", catalog.recoveredOrphans().size());
                    json(x, 200, state); return;
                }
            }
        }
        if (local.equals("/imports") && method.equals("POST")) {
            String query = x.getRequestURI().getRawQuery();
            if (query == null || !query.startsWith("alias=")) throw Problem.invalid("Model alias required");
            var revision = catalog.install(query.substring(6), x.getRequestBody(), x.getRequestHeaders().getFirst("X-Expected-SHA256"), engine);
            json(x, 201, revision); return;
        }
        if (local.startsWith("/models/")) {
            String[] parts = local.substring("/models/".length()).split("/", -1);
            if (method.equals("DELETE") && parts.length == 1) {
                catalog.remove(parts[0]); json(x, 200, Map.of("removed", parts[0])); return;
            }
            if (method.equals("POST") && parts.length == 2 && parts[1].equals("stop")) {
                coordinator.stop(parts[0]).join(); json(x, 200, Map.of("stopped", parts[0])); return;
            }
        }
        throw new Problem("not_found", "Unknown operation");
    }
    private void generate(HttpExchange x, UUID id, String caller, Completion completion, int bytes) throws Exception {
        var job = coordinator.submit(id, caller, completion.model(), completion.input(), bytes);
        boolean sent = false;
        try {
            job.prepared.join();
            if (completion.input().stream()) {
                x.getResponseHeaders().set("Content-Type", "text/event-stream");
                x.getResponseHeaders().set("Cache-Control", "no-store");
                x.sendResponseHeaders(200, 0);
                var out = x.getResponseBody();
                long heartbeat = System.nanoTime();
                while (!job.result.isDone() || !job.deltas.isEmpty()) {
                    String text = job.deltas.poll(100, TimeUnit.MILLISECONDS);
                    if (text != null) event(out, JSON.writeValueAsString(completion.response(job, null, text)));
                    else if (System.nanoTime() - heartbeat > TimeUnit.SECONDS.toNanos(1)) {
                        out.write(": keepalive\n\n".getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                        heartbeat = System.nanoTime();
                    }
                }
                job.checkStreamDelivery();
                event(out, JSON.writeValueAsString(completion.response(job, job.result.join(), "")));
                event(out, "[DONE]");
            } else json(x, 200, completion.response(job, job.result.join(), ""));
            sent = true;
        } finally {
            if (!sent && !job.result.isDone()) coordinator.disconnected(job);
            coordinator.delivered(job, sent);
        }
    }
    private static void event(OutputStream out, String data) throws IOException {
        out.write(("data: " + data + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
    private static void json(HttpExchange x, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        if (bytes.length > RESPONSE_LIMIT) throw new IOException("Response too large");
        x.getResponseHeaders().set("Content-Type", "application/json");
        x.getResponseHeaders().set("Cache-Control", "no-store");
        x.sendResponseHeaders(status, bytes.length);
        x.getResponseBody().write(bytes);
        x.getResponseBody().flush();
    }
}
