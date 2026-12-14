package org.dynamisengine.barista.expresso.metal;

import java.nio.*;
import java.nio.file.*;
import java.util.*;
import org.dynamisengine.nn.inference.llama31metal.LlamaModel;

/** Internal qualification at the adapter boundary. Compares immutable fixtures in place. */
public class FrozenCaptures {
    public static void main(String[] args) throws Exception {
        Path modelFile = Path.of(args[0]), fixtures = Path.of(args[1]);
        MetalEngine.verifyJar();
        if (!MetalEngine.MODEL.equals(MetalEngine.digest(modelFile))) throw new AssertionError("Model digest mismatch");
        for (int depth : List.of(4096, 32768)) {
            String label = depth == 4096 ? "4k" : "32k";
            var rows = Files.readAllLines(fixtures.resolve(label + "/tokens.csv"));
            if (rows.size() != depth + 129 || !rows.getFirst().equals("position,input_token"))
                throw new AssertionError("Invalid token ledger");
            int[] ids = new int[depth + 128];
            for (int i = 0; i < ids.length; i++) {
                String[] row = rows.get(i + 1).split(",");
                if (Integer.parseInt(row[0]) != i) throw new AssertionError("Ledger position");
                ids[i] = Integer.parseInt(row[1]);
            }
            for (var mode : List.of(LlamaModel.NumericMode.DEFAULT, LlamaModel.NumericMode.FAST_EXACT)) {
                Path expected = fixtures.resolve(label + "-engine-v2" + (mode == LlamaModel.NumericMode.DEFAULT ? "" : "-fast-exact"));
                try (var model = MetalEngine.openModel(modelFile, ids.length, mode); var session = model.session()) {
                    int[] prefix = Arrays.copyOf(ids, depth);
                    int[] selected = depth == 4096 ? new int[]{0, 63, 64, 511, depth-1} : new int[]{depth-1};
                    var logits = session.append(prefix, selected);
                    for (int i = 0; i < selected.length; i++) compare(expected, selected[i], logits[i]);
                    for (int i = 0; i < 128; i++) {
                        var row = session.decode(ids[depth + i]);
                        if (i == 0 || i == 63 || i == 64 || i == 127) compare(expected, depth+i, row);
                    }
                }
                System.out.println(label + " " + mode + " matched all frozen positions");
            }
        }
    }
    private static void compare(Path folder, int position, float[] logits) throws Exception {
        byte[] frozen = Files.readAllBytes(folder.resolve("logits-" + position + ".f32"));
        var actual = ByteBuffer.allocate(logits.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        actual.asFloatBuffer().put(logits);
        int difference = Arrays.mismatch(frozen, actual.array());
        if (difference != -1) throw new AssertionError(folder.getFileName() + " position " + position + " byte " + difference);
    }
}
