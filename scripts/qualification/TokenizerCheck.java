import java.nio.file.Path;
import java.util.Arrays;
import org.dynamisengine.nn.inference.llama31metal.LlamaTokenizer;

/** Exercise the actual release tokenizer on the B2 acceptance prompt without opening Metal. */
class TokenizerCheck {
    public static void main(String[] args) throws Exception {
        var tokenizer = LlamaTokenizer.load(Path.of(args[0]));
        String prompt = "The largest planet is";
        int[] ids = tokenizer.encode(prompt, true, false);
        if (ids.length < 2 || ids[0] != tokenizer.bosTokenId()) throw new AssertionError("Expected BOS");
        if (!prompt.equals(tokenizer.decode(Arrays.copyOfRange(ids, 1, ids.length), false)))
            throw new AssertionError("Literal prompt did not round trip");
        System.out.println("vocabulary=" + tokenizer.vocabularySize() + " input_ids=" + Arrays.toString(ids));
    }
}
