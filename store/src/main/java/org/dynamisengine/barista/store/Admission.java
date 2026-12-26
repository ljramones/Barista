package org.dynamisengine.barista.store;

import org.dynamisengine.barista.core.Problem;
import java.io.IOException;
import java.nio.file.Path;

/** Service-owned decision and receipt. Scanning must finish before engine inspection. */
public interface Admission {
    record Receipt(String artifact, String report, String scanner, String rules, String limits,
                   String reference, String profile, String engine, String policy, String use,
                   String tokenizer, String renderer, String template) {}
    enum Decision { ADMIT, HOLD, QUARANTINE, REJECT }
    record Result(Decision decision, Path protectedFile, byte[] report, Receipt receipt) {}

    Result inspect(Path staged, String digest, String engine) throws Exception;
    void verifyStored(Receipt receipt, byte[] report) throws IOException;
    Path authorize(Path object, Receipt receipt, String engine, boolean chat);

    static Admission disabled() {
        return new Admission() {
            public Result inspect(Path staged, String digest, String engine) { throw unavailable(); }
            public void verifyStored(Receipt receipt, byte[] report) { throw unavailable(); }
            public Path authorize(Path file, Receipt receipt, String engine, boolean chat) { throw unavailable(); }
        };
    }
    static Problem unavailable() { return new Problem("unavailable","Model admission requires current qualified evidence"); }
}
