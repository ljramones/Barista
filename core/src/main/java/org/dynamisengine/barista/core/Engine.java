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
    record Input(String prompt, List<Message> messages, int maxTokens, long seed, double temperature, boolean stream) {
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
        Result generate(BooleanSupplier cancelled, Consumer<String> committedText) throws Exception;
    }
}
