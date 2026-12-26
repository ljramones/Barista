package org.dynamisengine.barista.store;

import org.dynamisengine.cupping.Cupping;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Run a pinned JVM inside an immutable operator-provisioned Linux worker image. */
final class LinuxWorker {
    // Cupping S5 candidate whose canonical reports and consumer fixtures were verified.
    private static final String SCANNER_BUILD = "6f1372735ac7a869461368d33349bd2fda9be85fa5d86f07a680d645484e28ea";
    private static final String RULES = "e4d956f7d464a903b29ce488f686949b4299e63ad202cac5789a5059bc492607";
    private static final Duration DEADLINE = Duration.ofMinutes(3);
    private static final int MAX_REPORT = 8 << 20, MAX_DIAGNOSTIC = 64 << 10;
    private final Path root;

    private LinuxWorker(Path root) { this.root = root; }

    static Admission profile(Path directory) throws IOException {
        if (!System.getProperty("os.name").equals("Linux")) throw new IOException("Worker platform unqualified");
        if (!SCANNER_BUILD.equals(Cupping.buildId()) || !RULES.equals(Cupping.rulesDigest()))
            throw new IOException("Unexpected Cupping scanner or rules for this admission profile");
        Path profile = immutable(directory);
        Path root = immutable(profile.resolve("root"));
        var worker = new LinuxWorker(root);
        // The trusted image contains only the JDK, scanner jars, probe and empty bind targets.
        Path models = immutable(profile.resolve("models"));
        Path probeFile = immutable(profile.resolve("probe.part"));
        WorkerAdmission.Response probe;
        try { probe = worker.invoke(probeFile,List.of("org.dynamisengine.barista.worker.IsolationProbe"),Duration.ofSeconds(15)); }
        catch (Exception ex) { throw new IOException("Worker isolation unavailable",ex); }
        if (probe.exit() != 0 || !Arrays.equals(probe.bytes(),"ISOLATED".getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
            throw new IOException("Worker isolation probe failed");
        String limits = Files.readString(immutable(profile.resolve("limits.sha256"))).strip();
        if (!limits.matches("[0-9a-f]{64}")) throw new IOException("Invalid limits pin");
        return new WorkerAdmission(digest -> immutable(models.resolve(digest)),
                path -> worker.invoke(path,List.of("org.dynamisengine.cupping.cli.Main","scan","/model","--json"),DEADLINE),
                WorkerAdmission.QUALIFIED,SCANNER_BUILD,RULES,limits);
    }

    private static Path immutable(Path path) throws IOException {
        Path real = path.toRealPath();
        if (!real.equals(path.toAbsolutePath().normalize())) throw new IOException("Snapshot contains a link");
        var store = Files.getFileStore(real);
        if (!store.isReadOnly() || !Set.of("squashfs","erofs").contains(store.type()))
            throw new IOException("Immutable model and runtime image required");
        return real;
    }

    private WorkerAdmission.Response invoke(Path file, List<String> args, Duration deadline) throws Exception {
        var command = new ArrayList<>(List.of("/usr/bin/prlimit","--as=6442450944","--cpu=120","--",
                "/usr/bin/bwrap","--unshare-all","--die-with-parent","--new-session","--cap-drop","ALL",
                "--clearenv","--ro-bind",root.toString(),"/","--ro-bind",file.toString(),"/model",
                "--dev","/dev","--proc","/proc","--chdir","/","/jdk/bin/java","-Xmx512m",
                "-XX:+UseSerialGC","-XX:MaxMetaspaceSize=192m","-XX:ReservedCodeCacheSize=64m",
                "-XX:CompressedClassSpaceSize=128m","-XX:-UsePerfData","-cp","/lib/cupping/*"));
        command.addAll(args);
        return supervise(command,deadline,MAX_REPORT,MAX_DIAGNOSTIC);
    }
    static WorkerAdmission.Response supervise(List<String> cmd, Duration deadline, int outLimit, int errLimit) throws Exception {
        var builder = new ProcessBuilder(cmd).directory(new File("/"));
        builder.environment().clear();
        var process = builder.start();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                process.getOutputStream().close();
                var stdout = pool.submit(() -> drain(process.getInputStream(),outLimit,process));
                var stderr = pool.submit(() -> drain(process.getErrorStream(),errLimit,process));
                long end = System.nanoTime() + deadline.toNanos();
                if (!process.waitFor(deadline.toMillis(),TimeUnit.MILLISECONDS)) throw new IOException("Worker timeout");
                byte[] output = stdout.get(Math.max(1,end-System.nanoTime()),TimeUnit.NANOSECONDS);
                stderr.get(Math.max(1,end-System.nanoTime()),TimeUnit.NANOSECONDS);
                return new WorkerAdmission.Response(process.exitValue(),output);
            } finally {
                process.destroyForcibly();
                process.getInputStream().close();
                process.getErrorStream().close();
                process.waitFor();
            }
        }
    }
    private static byte[] drain(InputStream input, int limit, Process process) throws IOException {
        byte[] bytes = input.readNBytes(limit+1);
        if (bytes.length > limit) {
            process.destroyForcibly();
            throw new IOException("Worker output limit");
        }
        return bytes;
    }
}
