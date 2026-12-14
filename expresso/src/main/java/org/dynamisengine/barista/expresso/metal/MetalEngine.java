package org.dynamisengine.barista.expresso.metal;

import org.dynamisengine.barista.core.*;
import org.dynamisengine.nn.inference.llama31metal.LlamaModel;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.*;

public final class MetalEngine implements Engine {
    public static final String MODEL = "667b0c1932bc6ffc593ed1d03f895bf2dc8dc6df21db3042284a6f4416b06a29";
    public static final String JAR = "1e703485cf0001939cbd1ec0ff14105327410433cddeffbe2a0dcb3d0b50454d";
    public static final int CAPACITY = 4224;
    private static final String REV = "metal-0.2.0-default-4224-v1";
    private final long peak;
    public MetalEngine() throws Exception {
        verifyJar();
        String config = System.getenv("BARISTA_MEASURED_PROFILE");
        if (config == null) { peak = 0; return; }
        var props = new Properties();
        try (var in = Files.newInputStream(Path.of(config))) { props.load(in); }
        if (!REV.equals(props.getProperty("revision")) || !MODEL.equals(props.getProperty("model")) ||
            !JAR.equals(props.getProperty("engine"))) throw new IOException("Incompatible measured profile");
        peak = Long.parseLong(props.getProperty("peakBytes"));
        if (peak <= 0) throw new IOException("Invalid measured memory bound");
    }
    public static void verifyJar() throws Exception {
        String digest = digest(Path.of(LlamaModel.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
        if (!JAR.equals(digest)) throw new IOException("Engine JAR digest mismatch");
    }
    public static String digest(Path path) throws Exception {
        try (var in = new DigestInputStream(Files.newInputStream(path), MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(in.getMessageDigest().digest());
        }
    }
    static String tokenDigest(int[] ids) {
        var bytes = java.nio.ByteBuffer.allocate(ids.length * Integer.BYTES);
        for (int token : ids) bytes.putInt(token);
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.array())); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
    public String build() { return "expresso-inference:0.2.0"; }
    public Set<String> capabilities() { return peak == 0 ? Set.of() : Set.of("text"); }
    public Profile inspect(Path path, String digest) {
        if (!MODEL.equals(digest)) throw Problem.invalid("Model is outside the qualified preview profile");
        if (peak == 0) throw Problem.unsupported("Measured model memory profile");
        return new Profile(digest, REV, peak);
    }
    static LlamaModel openModel(Path path, int capacity, LlamaModel.NumericMode mode) throws IOException {
        return LlamaModel.open(path, capacity, mode);
    }
    public Loaded open(Path path, Profile profile) throws Exception {
        if (!inspect(path, profile.digest()).equals(profile)) throw Problem.invalid("Serving profile changed; reimport required");
        var model = openModel(path, CAPACITY, LlamaModel.NumericMode.DEFAULT);
        return new Loaded() {
            public Session session() {
                var handle = model.session();
                return new Session() {
                    int[] tokens;
                    Input input;
                    public void prepare(Input request) {
                        if (request.chat() || request.stream()) throw Problem.unsupported("Chat or streaming");
                        tokens = model.tokenizer().encode(request.prompt(), true, false);
                        if ((long) tokens.length + request.maxTokens() > model.capacity())
                            throw Problem.invalid("Prompt and output exceed the fixed model context");
                        input = request;
                    }
                    public Result generate(BooleanSupplier cancelled, Consumer<String> output) {
                        if (cancelled.getAsBoolean()) throw new Problem("cancelled", "Request cancelled");
                        int[] ids = handle.generate(tokens, input.maxTokens(), input.temperature(), input.seed());
                        boolean end = ids.length > 0 && LlamaModel.isEndOfGeneration(ids[ids.length - 1]);
                        int[] visible = end ? Arrays.copyOf(ids, ids.length - 1) : ids;
                        return new Result(model.tokenizer().decode(visible, false), end ? "stop" : "length",
                            tokens.length, ids.length, Map.of("engine", build(), "engine_sha256", JAR,
                                "model_sha256", MODEL, "numeric_mode", model.numericMode().name(), "seed", input.seed(),
                                "temperature", input.temperature(), "max_tokens", input.maxTokens(), "profile", REV, "output_token_sha256", tokenDigest(ids)));
                    }
                    public void close() { handle.close(); }
                };
            }
            public void close() { model.close(); }
        };
    }
}
