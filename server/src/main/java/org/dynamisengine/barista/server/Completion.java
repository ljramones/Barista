package org.dynamisengine.barista.server;

import com.fasterxml.jackson.databind.JsonNode;
import org.dynamisengine.barista.core.*;
import java.util.*;
import java.time.Instant;

record Completion(String model, Engine.Input input) {
    static Completion parse(JsonNode node, boolean chat) {
        if (node == null || !node.isObject()) throw Problem.invalid("Expected a JSON object");
        Set<String> allowed = Set.of("model", chat ? "messages" : "prompt", "stream", "seed", "temperature", "max_tokens", "stop", "top_p", "top_k", "logit_bias");
        node.fieldNames().forEachRemaining(k -> { if (!allowed.contains(k)) throw Problem.invalid("Unsupported request field"); });
        String model = string(node, "model");
        var messages = new ArrayList<Engine.Message>();
        if (chat) {
            var entries = node.path("messages");
            if (!entries.isArray() || entries.isEmpty()) throw Problem.invalid("Expected chat messages");
            for (var entry : entries) {
                String role = string(entry, "role");
                if (!Set.of("system", "user", "assistant").contains(role) || entry.size() != 2)
                    throw Problem.invalid("Unsupported chat message");
                messages.add(new Engine.Message(role, string(entry, "content")));
            }
        }
        var stream = node.get("stream");
        var temp = node.get("temperature");
        if ((stream != null && !stream.isBoolean()) || (temp != null && !temp.isNumber()))
            throw Problem.invalid("Invalid generation option");
        long max = integer(node, "max_tokens", 32);
        if (max > Integer.MAX_VALUE || max < 1) throw Problem.invalid("Invalid max_tokens");
        return new Completion(model, new Engine.Input(chat ? null : string(node, "prompt"), messages, (int)max,
            integer(node, "seed", 401), temp == null ? 0.7 : temp.doubleValue(), stream != null && stream.booleanValue(), sampling(node)));
    }
    private static Engine.Sampling sampling(JsonNode n) {
        Double topP = null;
        if (n.has("top_p")) {
            if (!n.get("top_p").isNumber()) throw Problem.invalid("Invalid top_p");
            topP = n.get("top_p").doubleValue();
        }
        Integer topK = null;
        if (n.has("top_k")) {
            long k = integer(n, "top_k", 0);
            if (k < 1 || k > Integer.MAX_VALUE) throw Problem.invalid("Invalid top_k");
            topK = (int)k;
        }
        var stops = new ArrayList<String>();
        if (n.has("stop")) {
            var field = n.get("stop");
            if (field.isTextual()) stops.add(field.textValue());
            else if (field.isArray() && !field.isEmpty()) {
                for (var item : field) {
                    if (!item.isTextual()) throw Problem.invalid("Invalid stop sequence");
                    stops.add(item.textValue());
                }
            } else throw Problem.invalid("Expected stop string or list");
        }
        var bias = new HashMap<Integer, Double>();
        if (n.has("logit_bias")) {
            var field = n.get("logit_bias");
            if (!field.isObject()) throw Problem.invalid("Expected logit_bias object");
            for (var entry : field.properties()) {
                try {
                    int token = Integer.parseInt(entry.getKey());
                    if (!entry.getValue().isNumber() || bias.put(token, entry.getValue().doubleValue()) != null)
                        throw Problem.invalid("Invalid logit bias");
                } catch (NumberFormatException e) { throw Problem.invalid("Invalid logit bias token"); }
            }
        }
        return new Engine.Sampling(topP, topK, stops, bias);
    }
    private static long integer(JsonNode n, String key, long fallback) {
        JsonNode v = n.get(key);
        if (v == null) return fallback;
        if (!v.isIntegralNumber() || !v.canConvertToLong()) throw Problem.invalid("Invalid " + key);
        return v.longValue();
    }
    private static String string(JsonNode n, String key) {
        var v = n.path(key);
        if (!v.isTextual()) throw Problem.invalid("Expected string for " + key);
        return v.textValue();
    }
    Map<String,Object> response(Coordinator.Job job, Engine.Result result, String delta) {
        var response = new LinkedHashMap<String,Object>();
        response.put("id", job.id.toString());
        response.put("created", Instant.now().getEpochSecond());
        response.put("model", model);
        response.put("object", input.chat() ? (input.stream() ? "chat.completion.chunk" : "chat.completion") : "text_completion");
        var choice = new LinkedHashMap<String,Object>();
        choice.put("index", 0);
        choice.put("finish_reason", result == null ? null : result.finish());
        String content = input.stream() ? delta : result.text();
        if (!input.chat()) choice.put("text", content);
        else if (input.stream()) choice.put("delta", content.isEmpty() ? Map.of() : Map.of("content", content));
        else choice.put("message", Map.of("role", "assistant", "content", content));
        response.put("choices", List.of(choice));
        if (result != null) {
            var receipt = new LinkedHashMap<>(result.receipt());
            receipt.put("barista_version", "0.1.0-SNAPSHOT");
            receipt.put("model_sha256", job.revision.profile().digest());
            receipt.put("alias_revision", job.revision.version());
            response.put("barista", receipt);
            response.put("usage", Map.of("prompt_tokens", result.inputTokens(), "completion_tokens", result.outputTokens(),
                "total_tokens", result.inputTokens() + result.outputTokens()));
        }
        return response;
    }
}
