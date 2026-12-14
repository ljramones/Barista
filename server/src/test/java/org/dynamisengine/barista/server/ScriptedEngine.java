package org.dynamisengine.barista.server;

import org.dynamisengine.barista.core.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

final class ScriptedEngine implements Engine {
    final List<String> events = new CopyOnWriteArrayList<>();
    final CountDownLatch generating = new CountDownLatch(1), releasing = new CountDownLatch(1);
    volatile boolean waitForCancel, delayClose, failClose, failLoad;
    final CountDownLatch allowClose = new CountDownLatch(1);
    private Thread owner;
    public String build() { return "test-only"; }
    public Set<String> capabilities() { return Set.of("text","chat","stream","cancel"); }
    public Profile inspect(Path staged, String digest) throws Exception {
        if (!Files.readString(staged).startsWith("fixture-")) throw Problem.invalid("Invalid fixture");
        return new Profile(digest, "test", 100);
    }
    private void owner() {
        if (owner == null) owner = Thread.currentThread();
        if (owner != Thread.currentThread() || owner.isVirtual()) throw new AssertionError("Wrong engine owner");
    }
    public Loaded open(Path p, Profile profile) throws Exception {
        owner();
        events.add("load:" + Files.readString(p));
        if (failLoad) throw new IllegalStateException("Load failure");
        return new Loaded() {
            public Session session() {
                owner(); events.add("session");
                return new Session() {
                    Input input;
                    public void prepare(Input request) { owner(); input = request; }
                    public Result generate(BooleanSupplier cancel, Consumer<String> text) throws Exception {
                        owner();
                        String content = input.chat() ? input.messages().getLast().content() : input.prompt();
                        events.add("run:" + content);
                        text.accept(content);
                        generating.countDown();
                        if (waitForCancel) {
                            for (int i=0; i<5000 && !cancel.getAsBoolean(); i++) Thread.sleep(1);
                            if (!cancel.getAsBoolean()) throw new AssertionError("Cancellation did not reach owner");
                            waitForCancel = false;
                            throw new Problem("cancelled", "Request cancelled");
                        }
                        return new Result(content,"stop",2,1,Map.of("engine",build(),"seed",input.seed()));
                    }
                    public void close() throws Exception {
                        owner(); events.add("release"); releasing.countDown();
                        if (delayClose && !allowClose.await(3, TimeUnit.SECONDS)) throw new AssertionError("Release timeout");
                        if (failClose) throw new IOExceptionForTest();
                    }
                };
            }
            public void close() { owner(); events.add("unload"); }
        };
    }
    private static final class IOExceptionForTest extends RuntimeException {}
}
