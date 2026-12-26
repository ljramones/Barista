package org.dynamisengine.barista.server;

import org.dynamisengine.barista.store.Admission;
import java.nio.file.Path;
import java.util.HexFormat;
import java.security.MessageDigest;

/** In-process fixture for legacy catalog/coordinator tests on a disposable store. */
final class TestAdmission implements Admission {
    static final TestAdmission INSTANCE = new TestAdmission();

    volatile boolean permitted = true;

    private static final byte[] REPORT = "{\"fixture\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    public void verifyStored(Receipt receipt, byte[] report) {
        if (!java.util.Arrays.equals(REPORT, report)) throw Admission.unavailable();
    }
    public Result inspect(Path staged, String digest, String engine) throws Exception {
        byte[] bytes = REPORT.clone();
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var r = new Receipt(digest,hash,"test","test","test",null,"test",engine,"test","test","test","test","test");
        return new Result(Decision.ADMIT,staged,bytes,r);
    }
    public Path authorize(Path file, Receipt receipt, String engine, boolean chat) {
        if (!permitted || receipt == null || !receipt.engine().equals(engine)) throw Admission.unavailable();
        return file;
    }
}
