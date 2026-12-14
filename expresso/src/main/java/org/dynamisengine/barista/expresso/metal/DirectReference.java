package org.dynamisengine.barista.expresso.metal;

import java.nio.file.*;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import org.dynamisengine.nn.inference.llama31metal.LlamaModel;

/** Run under the shared hardware lock. The direct calls bypass the service. */
public final class DirectReference {
    public static void main(String[] args) throws Exception {
        Path path = Path.of(args[0]);
        MetalEngine.verifyJar();
        if (!MetalEngine.MODEL.equals(MetalEngine.digest(path))) throw new IllegalArgumentException("Model digest mismatch");
        try (var model = MetalEngine.openModel(path, MetalEngine.CAPACITY, LlamaModel.NumericMode.DEFAULT)) {
            int idle = model.kvUsage().usedPages();
            var wrongThread = new FutureTask<>(() -> {
                try (var unexpected = model.session()) { throw new AssertionError("Foreign session accepted"); }
                catch (IllegalStateException expected) { return true; }
            });
            Thread.ofPlatform().start(wrongThread);
            wrongThread.get();
            int[] prompt = model.tokenizer().encode("The largest planet is", true, false);
            int[] reference = null;
            for (int run = 0; run < 2; run++) {
                try (var session = model.session()) {
                    try { session.generate(prompt, model.capacity(), 0.7, 401); throw new AssertionError("Context overflow accepted"); }
                    catch (IllegalArgumentException expected) { if (session.position() != 0) throw new AssertionError("Partial refusal"); }
                    int[] ids = session.generate(prompt, 32, 0.7, 401);
                    if (reference != null && !Arrays.equals(reference, ids)) throw new AssertionError("Token IDs differ");
                    reference = ids;
                }
                if (model.kvUsage().usedPages() != idle) throw new AssertionError("KV release not confirmed");
            }
            // Fill the preview context to exercise loading and execution at its configured ceiling.
            try (var session = model.session()) {
                int[] full = new int[4096];
                Arrays.fill(full, prompt[prompt.length - 1]);
                session.generate(full, 128, 0.7, 401);
            }
            System.out.println("model=" + MetalEngine.MODEL + " engine=" + MetalEngine.JAR + " mode=" + model.numericMode());
            System.out.println("seed=401 temperature=0.7 prompt_ids=" + Arrays.toString(prompt) + " token_ids=" + Arrays.toString(reference));
            System.out.println("output_token_sha256=" + MetalEngine.tokenDigest(reference));
            boolean ended = LlamaModel.isEndOfGeneration(reference[reference.length - 1]);
            int[] visible = ended ? Arrays.copyOf(reference, reference.length - 1) : reference;
            System.out.println("text_hex=" + java.util.HexFormat.of().formatHex(model.tokenizer().decode(visible, false)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            System.out.println("finish=" + (ended ? "stop" : "length") + " input=" + prompt.length + " output=" + reference.length);
            if (model.kvUsage().usedPages() != idle) throw new AssertionError("Full-context KV release failed");
            System.out.println("idle_pages=" + idle + " released_pages_in_use=" + model.kvUsage().usedPages());
        }
        System.out.println("model_close=confirmed");
    }
}
