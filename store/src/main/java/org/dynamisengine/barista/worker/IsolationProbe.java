package org.dynamisengine.barista.worker;

import java.io.IOException;
import java.net.NetworkInterface;
import java.nio.file.*;
import java.util.*;

/** Runs inside the same restricted worker as a scan, against a disposable read-only input. */
public final class IsolationProbe {
    public static void main(String[] args) throws Exception {
        if (!Files.isReadable(Path.of("/model")) || !Files.getFileStore(Path.of("/")).isReadOnly()
                || !System.getenv().isEmpty() || Files.exists(Path.of("/credential-probe"))) System.exit(1);
        try (var ignored = Files.newByteChannel(Path.of("/model"),StandardOpenOption.WRITE)) {
            System.exit(1);
        } catch (IOException expected) { /* read-only model bind */ }
        if (NetworkInterface.networkInterfaces().anyMatch(n -> !n.getName().equals("lo"))) System.exit(1);
        String limits = Files.readString(Path.of("/proc/self/limits"));
        if (!limits.matches("(?s).*Max cpu time\\s+120\\s+120\\s+seconds.*")
                || !limits.matches("(?s).*Max address space\\s+6442450944\\s+6442450944\\s+bytes.*")) System.exit(1);
        System.out.print("ISOLATED");
    }
}
