package org.dynamisengine.barista.core;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Only open, prepare, generate and close run on the dedicated engine owner. */
public interface Engine {
    record Profile(String digest, String revision, long peakBytes) {
        public Profile {
            if (!digest.matches("[a-f0-9]{64}") || revision.isBlank() || peakBytes <= 0)
                throw new IllegalArgumentException("Invalid serving profile");
        }
    }
    record Message(String role, String content) {}
    record Sampling(Double topP, Integer topK, List<String> stops, Map<Integer, Double> logitBias) {
        public Sampling {
            stops = List.copyOf(stops);
            logitBias = Map.copyOf(logitBias);
            if (topP != null && (!Double.isFinite(topP) || topP <= 0 || topP > 1) ||
                topK != null && topK < 1 || stops.size() > 4 || stops.stream().anyMatch(String::isEmpty) ||
                logitBias.entrySet().stream().anyMatch(entry -> entry.getKey() < 0 || !Double.isFinite(entry.getValue()) || Math.abs(entry.getValue()) > 100))
                throw Problem.invalid("Invalid sampling settings");
        }
        public static Sampling defaults() { return new Sampling(null, null, List.of(), Map.of()); }
        void requireSupport(Set<String> available) {
            if (topP != null && !available.contains("top_p")) throw Problem.unsupported("top_p");
            if (topK != null && !available.contains("top_k")) throw Problem.unsupported("top_k");
            if (!stops.isEmpty() && !available.contains("stop")) throw Problem.unsupported("stop");
            if (!logitBias.isEmpty() && !available.contains("logit_bias")) throw Problem.unsupported("logit_bias");
        }
    }
    record Input(String prompt, List<Message> messages, int maxTokens, long seed, double temperature, boolean stream, Sampling sampling) {
        public Input(String prompt, List<Message> messages, int maxTokens, long seed, double temperature, boolean stream) {
            this(prompt, messages, maxTokens, seed, temperature, stream, Sampling.defaults());
        }
        public Input {
            messages = List.copyOf(messages);
            if ((prompt == null) == messages.isEmpty()) throw Problem.invalid("Supply a prompt or chat messages");
            if (maxTokens < 1 || maxTokens > 32768 || !Double.isFinite(temperature) || temperature < 0 || temperature > 2)
                throw Problem.invalid("Invalid generation limits");
        }
        public boolean chat() { return prompt == null; }
    }
    record Result(String text, String finish, int inputTokens, int outputTokens, Map<String,Object> receipt) {
        public Result { receipt = Map.copyOf(receipt); }
    }
    String build();
    Set<String> capabilities();
    Profile inspect(Path stagedFile, String sha256) throws Exception;
    Loaded open(Path immutableFile, Profile profile) throws Exception;
    interface Loaded extends AutoCloseable {
        Session session() throws Exception;
    }
    interface Session extends AutoCloseable {
        void prepare(Input input) throws Exception;
        /**
         * The engine observes a cancellation request at the next step boundary, discards the
         * ahead step and delivers only committed text. Successful session close confirms release.
         */
        Result generate(BooleanSupplier cancelled, Consumer<String> committedText) throws Exception;
    }
}
