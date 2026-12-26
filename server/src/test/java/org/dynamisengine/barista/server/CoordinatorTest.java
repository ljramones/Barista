package org.dynamisengine.barista.server;

import org.dynamisengine.barista.core.*;
import org.dynamisengine.barista.store.Catalog;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class CoordinatorTest {
    @TempDir Path tmp;
    final ScriptedEngine e = new ScriptedEngine();
    final TestAdmission admission = new TestAdmission();
    Catalog catalog;
    Coordinator queue;
    @BeforeEach void setup() throws Exception {
        catalog = new Catalog(tmp.resolve("store"), 1000, 0, admission);
        install("a", "fixture-A"); install("b", "fixture-B");
        start(Duration.ofSeconds(5));
    }
    void start(Duration wait) {
        queue = new Coordinator(catalog,e,new Coordinator.Limits(2,256,1000,wait,Duration.ofSeconds(10),Duration.ofMinutes(1)));
    }
    void install(String alias, String bytes) throws Exception {
        catalog.install(alias,new ByteArrayInputStream(bytes.getBytes()),null,e);
    }
    @AfterEach void close() throws Exception { try { if (queue != null) queue.close(); } finally { catalog.close(); } }
    Coordinator.Job submit(String alias,String prompt) {
        return queue.submit(UUID.randomUUID(),"a-client",alias,new Engine.Input(prompt,List.of(),10,401,0.7,true),30);
    }
    @Test void disconnectHoldsSlotUntilReleaseAndReusesWeightsWithFreshSession() throws Exception {
        e.waitForCancel = true; e.delayClose = true;
        var a = submit("a","first");
        assertTrue(e.generating.await(2,TimeUnit.SECONDS));
        var b = submit("a","second");
        assertEquals("first",a.deltas.take());
        queue.delivered(a,false);
        queue.cancel(a.id,"a-client",false);
        assertTrue(e.releasing.await(2,TimeUnit.SECONDS));
        assertEquals("queued",b.state());
        assertFalse(b.prepared.isDone());
        e.allowClose.countDown();
        assertThrows(ExecutionException.class, () -> a.result.get(2,TimeUnit.SECONDS));
        assertEquals("second",b.result.get(2,TimeUnit.SECONDS).text());
        assertEquals(List.of("second"),List.copyOf(b.deltas));
        assertEquals(List.of("load:fixture-A","session","run:first","release","session","run:second","release"), e.events);
        assertEquals("interrupted",queue.inspect(a.id,"a-client",false).get("delivery"));
        assertThrows(Problem.class, () -> queue.inspect(a.id,"stranger",false));
        queue.stop("a").get(2,TimeUnit.SECONDS);
        assertEquals("",queue.status().get("resident"));
        assertEquals(2,catalog.list().size());
    }
    @Test void revokedQueuedRequestCannotReuseResidentWeights() throws Exception {
        e.waitForCancel = true;
        var active = submit("a","active");
        assertTrue(e.generating.await(2,TimeUnit.SECONDS));
        var queued = submit("a","waiting");
        admission.permitted = false;
        queue.cancel(active.id,active.caller,false);
        var failure = assertThrows(ExecutionException.class, () -> queued.result.get(2,TimeUnit.SECONDS));
        assertEquals("unavailable",assertInstanceOf(Problem.class,failure.getCause()).code());
        assertEquals(1L,queue.status().get("sessions"));
        assertThrows(Problem.class, () -> submit("a","new"));
    }

    @Test void operatorCanUnloadAfterEligibilityIsRevoked() throws Exception {
        submit("a","first").result.get(2,TimeUnit.SECONDS);
        admission.permitted = false;
        queue.stop("a").get(2,TimeUnit.SECONDS);
        assertEquals("",queue.status().get("resident"));
        assertTrue(e.events.contains("unload"));
        assertThrows(Problem.class, () -> submit("a","revoked"));
    }

    @Test void revocationDuringColdLoadPreventsSessionCreation() throws Exception {
        e.holdLoad = true;
        var job = submit("a","waiting for load");
        assertTrue(e.loading.await(2,TimeUnit.SECONDS));
        admission.permitted = false;
        e.allowLoad.countDown();
        var failure = assertThrows(ExecutionException.class, () -> job.result.get(2,TimeUnit.SECONDS));
        assertEquals("unavailable",assertInstanceOf(Problem.class,failure.getCause()).code());
        assertEquals(0L,queue.status().get("sessions"));
    }

    @Test void failedCloseFencesQueuedWork() throws Exception {
        e.waitForCancel = true; e.failClose = true;
        var first = submit("a","one");
        assertTrue(e.generating.await(2,TimeUnit.SECONDS));
        var next = submit("a","two");
        queue.cancel(first.id,"a-client",false);
        assertThrows(ExecutionException.class, () -> first.result.get(2,TimeUnit.SECONDS));
        assertThrows(ExecutionException.class, () -> next.result.get(2,TimeUnit.SECONDS));
        assertEquals(false,queue.status().get("ready"));
        assertEquals(1L,queue.status().get("sessions"));
        assertThrows(IllegalStateException.class,queue::close);
        queue = null;
    }
    @Test void unloadFailureCompletesDrainWithErrorAndRetainsReservation() throws Exception {
        submit("a","one").result.get(2,TimeUnit.SECONDS);
        e.failUnload=true;
        var stopped=queue.stop("a");
        assertThrows(ExecutionException.class,()->stopped.get(2,TimeUnit.SECONDS));
        assertEquals(false,queue.status().get("ready"));
        assertEquals(100L,queue.status().get("reserved_peak_bytes"));
        assertThrows(Problem.class,()->submit("b","two"));
        assertThrows(IllegalStateException.class,queue::close);
        queue=null;
    }
    @Test void fifoPinSurvivesReplacementAndDrain() throws Exception {
        e.waitForCancel = true;
        var first = submit("a","one");
        assertTrue(e.generating.await(2,TimeUnit.SECONDS));
        var second = submit("b","two");
        var third = submit("a","three");
        var drain = queue.stop("a");
        assertThrows(Problem.class, () -> submit("a","overload"));
        install("a","fixture-replacement");
        queue.cancel(first.id,"a-client",false);
        second.result.get(2,TimeUnit.SECONDS); third.result.get(2,TimeUnit.SECONDS);
        drain.get(2,TimeUnit.SECONDS);
        assertEquals(List.of("load:fixture-A","load:fixture-B","load:fixture-A"),
            e.events.stream().filter(x -> x.startsWith("load:")).toList());
    }
    @Test void queueExpiryAndDuplicateIdDoNotAllocateSessions() throws Exception {
        queue.close(); start(Duration.ofMillis(100));
        e.waitForCancel = true;
        var a = submit("a","one");
        assertTrue(e.generating.await(2,TimeUnit.SECONDS));
        var b = submit("b","two");
        assertThrows(Problem.class, () -> queue.submit(b.id,b.caller,"a",new Engine.Input("x",List.of(),1,0,0,false),1));
        assertThrows(ExecutionException.class, () -> b.result.get(2,TimeUnit.SECONDS));
        assertEquals("deadline",b.state());
        assertEquals(1L,queue.status().get("sessions"));
        queue.cancel(a.id,a.caller,false);
    }
    @Test void disconnectDuringSharedLoadKeepsWeightsForTheNextClient() throws Exception {
        e.holdLoad=true;
        var first=submit("a","first");
        assertTrue(e.loading.await(2,TimeUnit.SECONDS));
        var next=submit("a","second");
        queue.disconnected(first);
        e.allowLoad.countDown();
        assertThrows(ExecutionException.class,()->first.result.get(2,TimeUnit.SECONDS));
        assertEquals("second",next.result.get(2,TimeUnit.SECONDS).text());
        assertEquals(1L,queue.status().get("model_loads"));
        assertEquals(1L,queue.status().get("sessions"));
    }
    @Test void finalTokenCanWinCancellationWhileDeliveryIsInterrupted() throws Exception {
        e.waitForCancel=true; e.completeAtCancellation=true;
        var first=submit("a","final");
        assertTrue(e.generating.await(2,TimeUnit.SECONDS));
        queue.disconnected(first);
        queue.delivered(first,false);
        assertEquals("final",first.result.get(2,TimeUnit.SECONDS).text());
        assertEquals(Map.of("delivery","interrupted","execution","succeeded"),queue.inspect(first.id,first.caller,false));
        assertEquals(1,e.events.stream().filter("release"::equals).count());
    }
    @Test void idleExpiryUnloadsAndMemoryRefusalPrecedesLoad() throws Exception {
        queue.close();
        queue=new Coordinator(catalog,e,new Coordinator.Limits(2,256,99,Duration.ofSeconds(1),Duration.ofSeconds(5),Duration.ofMillis(10)));
        assertEquals("busy",assertThrows(Problem.class,()->submit("a","too large")).code());
        assertTrue(e.events.isEmpty());
        queue.close();
        queue=new Coordinator(catalog,e,new Coordinator.Limits(2,256,100,Duration.ofSeconds(1),Duration.ofSeconds(5),Duration.ofMillis(10)));
        submit("a","ok").result.get(2,TimeUnit.SECONDS);
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
        while(!queue.status().get("resident").equals("") && System.nanoTime()<until) Thread.sleep(5);
        assertEquals("",queue.status().get("resident"));
        assertEquals(2,catalog.list().size());
    }
    @Test void loadFailureIsVisibleAndNextRequestRuns() throws Exception {
        e.failLoad=true;
        var first = submit("a","one");
        assertThrows(ExecutionException.class, () -> first.result.get(2,TimeUnit.SECONDS));
        e.failLoad=false;
        assertEquals("two",submit("a","two").result.get(2,TimeUnit.SECONDS).text());
    }
}
