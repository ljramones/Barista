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
    Catalog catalog;
    Coordinator queue;
    @BeforeEach void setup() throws Exception {
        catalog = new Catalog(tmp.resolve("store"), 1000, 0);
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
    @Test void loadFailureIsVisibleAndNextRequestRuns() throws Exception {
        e.failLoad=true;
        var first = submit("a","one");
        assertThrows(ExecutionException.class, () -> first.result.get(2,TimeUnit.SECONDS));
        e.failLoad=false;
        assertEquals("two",submit("a","two").result.get(2,TimeUnit.SECONDS).text());
    }
}
