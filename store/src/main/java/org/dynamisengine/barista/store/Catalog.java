package org.dynamisengine.barista.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.dynamisengine.barista.core.*;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.function.LongSupplier;
import static java.nio.file.StandardCopyOption.*;
import static java.nio.file.StandardOpenOption.*;

public final class Catalog implements Models, AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    public record Snapshot(int format, long sequence, Map<String, Revision> aliases, Map<String, Admission.Receipt> receipts) {}
    private final Path home, objects, staging, reports, quarantine, decisions;
    private final Admission admission;
    private final FileChannel lockChannel;
    private final FileLock lock;
    private final Map<String,Integer> pins = new HashMap<>();
    private final Semaphore uploads = new Semaphore(1);
    private final long maxImport, reserve;
    private final LongSupplier free;
    private Snapshot snapshot;
    private boolean uncertain;
    private Set<String> recoveredOrphans = Set.of();

    public Catalog(Path home, long maxImport, long reserve) throws IOException {
        this(home, maxImport, reserve, Admission.disabled());
    }
    public Catalog(Path home, long maxImport, long reserve, Admission admission) throws IOException {
        this(home, maxImport, reserve, () -> home.toFile().getUsableSpace(), admission);
    }
    Catalog(Path home, long maxImport, long reserve, LongSupplier free, Admission admission) throws IOException {
        this.admission = Objects.requireNonNull(admission);
        this.home = home;
        this.maxImport = maxImport;
        this.reserve = reserve;
        this.free = free;
        privateDirectory(home);
        objects = home.resolve("objects");
        staging = home.resolve("staging");
        reports = home.resolve("reports");
        quarantine = home.resolve("quarantine");
        decisions = home.resolve("decisions");
        lockChannel = FileChannel.open(home.resolve("store.lock"), CREATE, WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            lock = lockChannel.tryLock();
            if (lock == null) throw new IOException("Another service owns this store");
            privateDirectory(objects);
            privateDirectory(staging);
            privateDirectory(reports);
            privateDirectory(quarantine);
            privateDirectory(decisions);
            snapshot = recover();
        } catch (IOException | RuntimeException e) {
            lockChannel.close();
            throw e;
        }
    }
    public static void privateDirectory(Path dir) throws IOException {
        Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) ||
            Files.getPosixFilePermissions(dir).stream().anyMatch(p -> !p.name().startsWith("OWNER_")))
            throw new IOException("Store directory must be private (0700)");
    }
    private Snapshot recover() throws IOException {
        Path file = home.resolve("catalog.json");
        Snapshot state = Files.exists(file) ? JSON.readValue(file.toFile(), Snapshot.class)
            : new Snapshot(2, 0, Map.of(), Map.of());
        if (state.format == 1) state = new Snapshot(2,state.sequence,state.aliases,Map.of());
        if (state.format != 2 || state.receipts == null || state.sequence < 0) throw new IOException("Invalid catalog version");
        Set<String> verified = new HashSet<>();
        for (var entry : state.aliases.entrySet()) {
            Revision rev = entry.getValue();
            validateAlias(entry.getKey());
            if (!entry.getKey().equals(rev.alias()) || rev.version() < 1 || rev.version() > state.sequence)
                throw new IOException("Invalid catalog entry");
            String digest = rev.profile().digest();
            if (verified.add(digest)) verifyObject(objects.resolve(digest), digest);
        }
        try (var files = Files.newDirectoryStream(staging, "upload-*.part")) {
            for (Path path : files) Files.delete(path);
        }
        try (var files = Files.list(objects)) {
            recoveredOrphans = new TreeSet<>(files.map(p -> p.getFileName().toString())
                .filter(n -> !verified.contains(n)).toList());
        }
        try (var files = Files.newDirectoryStream(home, "catalog-*.tmp")) {
            for (Path path : files) Files.delete(path);
        }
        return state;
    }
    private static void verifyObject(Path path, String expected) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing catalog object");
        try (var in = new DigestInputStream(Files.newInputStream(path), sha256())) {
            in.transferTo(OutputStream.nullOutputStream());
            if (!HexFormat.of().formatHex(in.getMessageDigest().digest()).equals(expected))
                throw new IOException("Catalog object checksum mismatch");
        }
    }
    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
    public static void validateAlias(String alias) {
        if (alias == null || !alias.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,95}"))
            throw Problem.invalid("Invalid model alias");
    }
    public synchronized List<String> recoveredOrphans() { return List.copyOf(recoveredOrphans); }
    public synchronized List<Revision> list() {
        healthy();
        return snapshot.aliases.values().stream().sorted(Comparator.comparing(Revision::alias)).toList();
    }
    private void healthy() {
        if (uncertain || !lock.isValid()) throw new Problem("unavailable", "Restart the service to recover the catalog");
    }
    public Revision install(String alias, InputStream in, String expected, Engine engine) throws Exception {
        validateAlias(alias);
        if (expected != null && !expected.matches("[0-9a-f]{64}")) throw Problem.invalid("Invalid expected digest");
        if (!uploads.tryAcquire()) throw new Problem("busy", "Another import is in progress");
        try {
            Revision before;
            synchronized (this) { healthy(); before = snapshot.aliases.get(alias); }
            Path part = Files.createTempFile(staging, "upload-", ".part");
            try {
                String digest = stage(in, part);
                if (expected != null && !digest.equals(expected)) throw Problem.invalid("Import checksum mismatch");
                Admission.Result inspection;
                try {
                    inspection = admission.inspect(part, digest, engine.build());
                } catch (Exception ex) {
                    retainDecision(alias,digest,"HOLD",null);
                    throw ex;
                }
                var receipt = inspection.receipt();
                if (receipt == null || !digest.equals(receipt.artifact()) || !engine.build().equals(receipt.engine()))
                    throw Admission.unavailable();
                retainReport(inspection);
                retainDecision(alias,digest,inspection.decision().name(),receipt);
                if (inspection.decision() != Admission.Decision.ADMIT) {
                    if (inspection.decision() == Admission.Decision.QUARANTINE) {
                        Files.move(part,quarantine.resolve(digest),ATOMIC_MOVE,REPLACE_EXISTING);
                        sync(quarantine);
                    }
                    throw new Problem("unavailable","Model admission " + inspection.decision().name());
                }
                Engine.Profile profile = engine.inspect(inspection.protectedFile(), digest);
                if (!digest.equals(profile.digest())) throw new IOException("Engine profile digest mismatch");
                synchronized (this) {
                    healthy();
                    if (!Objects.equals(before, snapshot.aliases.get(alias)))
                        throw new Problem("conflict", "Alias changed during import");
                    Path dest = objects.resolve(digest);
                    if (Files.exists(dest)) verifyObject(dest, digest);
                    else Files.move(part, dest, ATOMIC_MOVE);
                    sync(objects);
                    var rev = new Revision(alias, Math.incrementExact(snapshot.sequence), profile);
                    var aliases = new HashMap<>(snapshot.aliases);
                    aliases.put(alias, rev);
                    var receipts = new HashMap<>(snapshot.receipts);
                    receipts.put(alias,receipt);
                    publish(new Snapshot(2, rev.version(), aliases, receipts));
                    recoveredOrphans.remove(digest);
                    if (before != null) reclaim(before.profile().digest());
                    return rev;
                }
            } finally { Files.deleteIfExists(part); }
        } finally { uploads.release(); }
    }
    // Evaluation history survives replacement. The catalog snapshot alone publishes an alias.
    private void retainDecision(String alias, String digest, String outcome, Admission.Receipt receipt) throws IOException {
        record Evaluation(String alias, String artifact, String outcome, String time, Admission.Receipt receipt) {}
        Path tmp = Files.createTempFile(decisions,"evaluation-", ".tmp");
        try {
            Files.write(tmp,JSON.writeValueAsBytes(new Evaluation(alias,digest,outcome,
                    java.time.Instant.now().toString(),receipt)));
            sync(tmp);
            Files.move(tmp,decisions.resolve(UUID.randomUUID()+".json"),ATOMIC_MOVE);
            sync(decisions);
        } finally { Files.deleteIfExists(tmp); }
    }
    private void retainReport(Admission.Result result) throws IOException {
        byte[] bytes = result.report();
        if (bytes == null || bytes.length > (8 << 20)) throw new IOException("Admission report limit");
        String hash = HexFormat.of().formatHex(sha256().digest(bytes));
        if (!hash.equals(result.receipt().report())) throw new IOException("Admission report mismatch");
        Path tmp = Files.createTempFile(reports,"report-", ".tmp");
        try {
            Files.write(tmp,bytes);
            sync(tmp);
            Files.move(tmp,reports.resolve(hash),ATOMIC_MOVE,REPLACE_EXISTING);
            sync(reports);
        } finally { Files.deleteIfExists(tmp); }
    }
    private String stage(InputStream in, Path path) throws IOException {
        MessageDigest digest = sha256();
        long total = 0;
        byte[] buf = new byte[128 * 1024];
        try (var channel = FileChannel.open(path, WRITE); var out = Channels.newOutputStream(channel)) {
            for (int n; (n = in.read(buf)) != -1;) {
                if (n > maxImport - total) throw new Problem("too_large", "Model exceeds import limit");
                if (free.getAsLong() - n < reserve) throw new Problem("storage_full", "Insufficient disk space");
                total += n;
                out.write(buf, 0, n);
                digest.update(buf, 0, n);
            }
            channel.force(true);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
    private void publish(Snapshot next) throws IOException {
        Path tmp = Files.createTempFile(home, "catalog-", ".tmp");
        try {
            Files.write(tmp, JSON.writeValueAsBytes(next));
            sync(tmp);
            Files.move(tmp, home.resolve("catalog.json"), ATOMIC_MOVE, REPLACE_EXISTING);
            try { sync(home); } catch (IOException e) { uncertain = true; throw e; }
            snapshot = next;
        } finally { Files.deleteIfExists(tmp); }
    }
    private static void sync(Path path) throws IOException {
        try (var file = FileChannel.open(path, Files.isDirectory(path) ? READ : WRITE)) { file.force(true); }
    }
    public synchronized void remove(String alias) throws IOException {
        Revision old = lookup(alias);
        var next = new HashMap<>(snapshot.aliases);
        next.remove(alias);
        var receipts = new HashMap<>(snapshot.receipts);
        receipts.remove(alias);
        publish(new Snapshot(2, Math.incrementExact(snapshot.sequence), next, receipts));
        reclaim(old.profile().digest());
    }
    @Override public synchronized Revision lookup(String alias) {
        healthy();
        validateAlias(alias);
        Revision rev = snapshot.aliases.get(alias);
        if (rev == null) throw new Problem("not_found", "Unknown model");
        return rev;
    }
    public synchronized Pin pin(String alias) {
        Revision revision = lookup(alias);
        String digest = revision.profile().digest();
        var receipt = snapshot.receipts.get(alias);
        if (receipt == null || !digest.equals(receipt.artifact()) || receipt.report() == null || !receipt.report().matches("[0-9a-f]{64}"))
            throw Admission.unavailable();
        try {
            Path report = reports.resolve(receipt.report());
            int limit = 8 << 20;
            if (!Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS) || Files.size(report) > limit)
                throw Admission.unavailable();
            try (var in = Files.newInputStream(report, LinkOption.NOFOLLOW_LINKS)) {
                var evidence = in.readNBytes(limit + 1);
                if (evidence.length > limit) throw Admission.unavailable();
                admission.verifyStored(receipt, evidence);
            }
        }
        catch (IOException e) { throw Admission.unavailable(); }
        Path stored = objects.resolve(digest);
        Path protectedPath = admission.authorize(stored,receipt,receipt.engine(),false);
        pins.merge(digest, 1, Integer::sum);
        return new Pin() {
            boolean closed;
            public Revision revision() { return revision; }
            public Path path() { return protectedPath; }
            public void authorize(String engine, boolean chat) {
                if (!protectedPath.equals(admission.authorize(stored,receipt,engine,chat)))
                    throw Admission.unavailable();
            }
            public void close() {
                synchronized (Catalog.this) {
                    if (closed) return;
                    closed = true;
                    pins.compute(digest, (k, n) -> n == 1 ? null : n - 1);
                    try { reclaim(digest); } catch (IOException e) { throw new UncheckedIOException(e); }
                }
            }
        };
    }
    private void reclaim(String digest) throws IOException {
        if (!uncertain && !pins.containsKey(digest) && snapshot.aliases.values().stream().noneMatch(r -> r.profile().digest().equals(digest))) {
            Files.deleteIfExists(objects.resolve(digest));
            sync(objects);
        }
    }
    @Override public synchronized void close() throws IOException { lockChannel.close(); }
}
