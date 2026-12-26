package org.dynamisengine.barista.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.dynamisengine.cupping.ReportVerifier;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** First production policy permits only raw text on the qualified artifact. */
public final class WorkerAdmission implements Admission {
    static final String QUALIFIED = "667b0c1932bc6ffc593ed1d03f895bf2dc8dc6df21db3042284a6f4416b06a29";
    interface ProtectedStore { Path resolve(String digest) throws IOException; }
    interface Worker { Response run(Path immutable) throws Exception; }
    record Response(int exit, byte[] bytes) {}
    private final ProtectedStore store;
    private final Worker worker;
    private final String artifact, build, rules, limits;
    private static final String POLICY = "cupping-raw-v1";

    WorkerAdmission(ProtectedStore store, Worker worker, String artifact, String build, String rules, String limits) {
        this.store = store; this.worker = worker; this.artifact = artifact;
        this.build = build; this.rules = rules; this.limits = limits;
    }
    public static Admission configured(Map<String,String> env) throws IOException {
        String dir = env.get("BARISTA_CUPPING_PROFILE");
        if (dir == null) return Admission.disabled();
        return LinuxWorker.profile(Path.of(dir));
    }

    public Result inspect(Path staged, String digest, String engine) throws Exception {
        if (!artifact.equals(digest)) throw Admission.unavailable();
        Path immutable = store.resolve(digest);
        Response response = worker.run(immutable);
        var verified = ReportVerifier.verify(response.bytes(),response.exit());
        var receipt = receiptFor(verified, digest, engine);
        Decision decision = switch (response.exit()) {
            case 0 -> Decision.ADMIT;
            case 2 -> disposition(response.bytes());
            default -> Decision.HOLD;
        };
        return new Result(decision,immutable,response.bytes(),receipt);
    }

    private Receipt receiptFor(ReportVerifier.Verified verified, String digest, String engine) {
        if (!digest.equals(verified.artifactDigest()) || !build.equals(verified.build())
                || !rules.equals(verified.rules()) || !limits.equals(verified.limits())
                || verified.reference() != null || !"gguf-local-v1".equals(verified.profile()))
            throw Admission.unavailable();
        return new Receipt(digest,verified.reportDigest(),build,rules,limits,null,verified.profile(),
                engine,POLICY,"raw","inapplicable","inapplicable","inapplicable");
    }

    public void verifyStored(Receipt receipt, byte[] report) throws IOException {
        // A published revision needs the successful report for exactly this admission.
        var verified = ReportVerifier.verify(report, 0);
        if (!receipt.equals(receiptFor(verified, receipt.artifact(), receipt.engine())))
            throw Admission.unavailable();
    }

    private static Decision disposition(byte[] bytes) throws IOException {
        for (var check : new ObjectMapper().readTree(bytes).get("checks")) {
            for (var f : check.get("findings"))
                if (!f.path("kind").asText().equals("REVIEW")) return Decision.REJECT;
        }
        return Decision.QUARANTINE;
    }

    public Path authorize(Path object, Receipt r, String engine, boolean chat) {
        if (r == null || chat || !artifact.equals(r.artifact()) || !build.equals(r.scanner())
                || !rules.equals(r.rules()) || !limits.equals(r.limits()) || r.reference() != null
                || !POLICY.equals(r.policy()) || !"raw".equals(r.use()) || !engine.equals(r.engine())
                || !"gguf-local-v1".equals(r.profile())) throw Admission.unavailable();
        try { return store.resolve(r.artifact()); }
        catch (IOException e) { throw Admission.unavailable(); }
    }
}
