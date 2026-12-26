package org.dynamisengine.barista.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.dynamisengine.barista.core.*;
import org.dynamisengine.cupping.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkerAdmissionTest {
    @TempDir Path temp;
    static final String ENGINE = "engine-test";
    private Path artifact;
    private byte[] bytes;
    private String digest, limits;
    private final AtomicInteger inspections = new AtomicInteger();
    private final AtomicBoolean policyOpen = new AtomicBoolean(true);

    @BeforeEach void setup() throws Exception {
        artifact = temp.resolve("immutable-test.part");
        try (var in = getClass().getResourceAsStream("/cupping-a5.part")) { Files.copy(in,artifact); }
        bytes = Files.readAllBytes(artifact);
        digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        limits = new ObjectMapper().readTree(scan(artifact).bytes()).get("limitsSha256").textValue();
    }

    WorkerAdmission.Response scan(Path path) {
        var r = new Cupping().scan(new ScanRequest(path,null));
        return new WorkerAdmission.Response(r.outcome().exitCode(),r.canonicalJson().orElseThrow());
    }
    WorkerAdmission policy(WorkerAdmission.Worker worker) {
        return new WorkerAdmission(id -> {
            if (!policyOpen.get()) throw new IOException("Snapshot unavailable");
            return artifact;
        },worker,digest,Cupping.buildId(),Cupping.rulesDigest(),limits);
    }
    Engine engine() {
        return new Engine() {
            public String build() { return ENGINE; }
            public Set<String> capabilities() { return Set.of(); }
            public Profile inspect(Path path,String digest) {
                assertEquals(artifact,path);
                inspections.incrementAndGet();
                return new Profile(digest,ENGINE,1);
            }
            public Loaded open(Path file,Profile profile) { throw new AssertionError(); }
        };
    }
    @Test void validatesBeforeInspectionAndRecoversReceipt() throws Exception {
        var admission = policy(this::scan);
        Path home = temp.resolve("catalog");
        try (var catalog = new Catalog(home,8192,0,admission)) {
            var valid = catalog.install("m",new ByteArrayInputStream(bytes),digest,engine());
            byte[] wrong = {42};
            assertThrows(Problem.class,() -> catalog.install("m",new ByteArrayInputStream(wrong),null,engine()));
            assertEquals(List.of(valid),catalog.list());
            assertEquals(1,inspections.get());
            try (var pin = catalog.pin("m")) {
                pin.authorize(ENGINE,false);
                assertThrows(Problem.class,() -> pin.authorize("another-engine",false));
                assertThrows(Problem.class,() -> pin.authorize(ENGINE,true));
                policyOpen.set(false);
                assertThrows(Problem.class,() -> pin.authorize(ENGINE,false));
                policyOpen.set(true);
            }
        }
        try (var catalog = new Catalog(home,8192,0,admission); var pin = catalog.pin("m")) {
            assertEquals(artifact,pin.path());
        }
        var mapper = new ObjectMapper();
        var legacy = (com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(home.resolve("catalog.json").toFile());
        legacy.remove("receipts");
        legacy.put("format",1);
        mapper.writeValue(home.resolve("catalog.json").toFile(),legacy);
        try (var catalog = new Catalog(home,8192,0,admission)) {
            assertThrows(Problem.class,() -> catalog.pin("m"));
        }
    }
    @Test void recoveredReceiptMustMatchTheRetainedReportAndPermittedUse() throws Exception {
        Path home = temp.resolve("recovery");
        var admission = policy(this::scan);
        try (var catalog = new Catalog(home,8192,0,admission)) {
            catalog.install("m",new ByteArrayInputStream(bytes),digest,engine());
        }
        var mapper = new ObjectMapper();
        var snapshot = mapper.readTree(home.resolve("catalog.json").toFile());
        var receipt = (com.fasterxml.jackson.databind.node.ObjectNode)snapshot.at("/receipts/m");
        receipt.put("renderer","obsolete-renderer");
        mapper.writeValue(home.resolve("catalog.json").toFile(),snapshot);
        try (var catalog = new Catalog(home,8192,0,admission)) {
            assertThrows(Problem.class,() -> catalog.pin("m"));
            assertEquals(1,catalog.list().size());
        }
    }

    @Test void badWorkerResponsesNeverReachInspectionOrCreateAlias() throws Exception {
        var valid = scan(artifact);
        for (var bad : List.of(new WorkerAdmission.Response(0,new byte[0]),
                new WorkerAdmission.Response(2,valid.bytes()),
                new WorkerAdmission.Response(0,new byte[(8<<20)+1]),
                new WorkerAdmission.Response(0,"{}".getBytes()))) {
            try (var catalog = new Catalog(temp.resolve("bad"),8192,0,policy(p -> bad))) {
                assertThrows(IOException.class,() -> catalog.install("m",new ByteArrayInputStream(bytes),null,engine()));
                assertTrue(catalog.list().isEmpty());
                assertEquals(0,inspections.get());
            }
        }
        try (var catalog = new Catalog(temp.resolve("disabled"),8192,0)) {
            assertThrows(Problem.class,() -> catalog.install("m",new ByteArrayInputStream(bytes),null,engine()));
            assertTrue(catalog.list().isEmpty());
        }
    }
    @Test void quarantinesReviewAndRetainsDecisionAcrossRestart() throws Exception {
        bytes[1025] = 0x7c;
        Files.write(artifact,bytes);
        digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        Path home = temp.resolve("quarantine-case");
        try (var catalog = new Catalog(home,8192,0,policy(this::scan))) {
            assertThrows(Problem.class,() -> catalog.install("m",new ByteArrayInputStream(bytes),null,engine()));
            assertArrayEquals(bytes,Files.readAllBytes(home.resolve("quarantine").resolve(digest)));
            assertEquals(0,inspections.get());
        }
        try (var catalog = new Catalog(home,8192,0,policy(this::scan)); var decisions = Files.list(home.resolve("decisions"))) {
            assertTrue(catalog.list().isEmpty());
            assertTrue(Files.readString(decisions.findFirst().orElseThrow()).contains("QUARANTINE"));
        }
    }
    @Test void rejectsMismatchedWorkerAndDigest() throws Exception {
        var original = scan(artifact);
        String json = new String(original.bytes(),java.nio.charset.StandardCharsets.UTF_8);
        for (String pin : List.of(digest,Cupping.buildId(),Cupping.rulesDigest(),limits)) {
            var bad = new WorkerAdmission.Response(0,json.replace(pin,"a".repeat(64)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertThrows(Problem.class,() -> policy(p -> bad).inspect(artifact,digest,ENGINE));
        }
    }
    @Test void supervisorBoundsOutputAndTerminatesOnDeadline() throws Exception {
        var good = LinuxWorker.supervise(List.of("/usr/bin/printf","OK"),Duration.ofSeconds(2),2,2);
        assertEquals("OK", new String(good.bytes()));
        assertThrows(Exception.class,() -> LinuxWorker.supervise(List.of("/usr/bin/printf","long"),
                Duration.ofSeconds(2),2,2));
        assertThrows(IOException.class,() -> LinuxWorker.supervise(List.of("/bin/sleep","5"),
                Duration.ofMillis(50),2,2));
    }
}
