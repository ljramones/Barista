package org.dynamisengine.barista.core;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Coordinator implements AutoCloseable {
    public record Limits(int queueCount, long queueBytes, long memoryBytes, Duration queueTime, Duration runTime, Duration idleTime) {
        public Limits {
            if (queueCount < 1 || queueBytes < 1 || memoryBytes < 1 ||
                List.of(queueTime, runTime, idleTime).stream().anyMatch(d -> d.isNegative() || d.isZero()))
                throw new IllegalArgumentException("Coordinator limits must be positive");
        }
    }
    public static final class Job {
        public final UUID id;
        public final String caller;
        public final Models.Revision revision;
        public final CompletableFuture<Void> prepared = new CompletableFuture<>();
        public final CompletableFuture<Engine.Result> result = new CompletableFuture<>();
        public final BlockingQueue<String> deltas = new ArrayBlockingQueue<>(32);
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final Models.Pin pin;
        private final Engine.Input input;
        private final long bytes, accepted = System.nanoTime();
        private volatile long started, firstOutput;
        private long emittedBytes;
        private volatile Problem streamFailure;
        private volatile String state = "queued", delivery = "pending";
        private Job(UUID id, String caller, Models.Pin pin, Engine.Input input, long bytes) {
            this.id = id; this.caller = caller; this.pin = pin; this.input = input; this.bytes = bytes;
            revision = pin.revision();
        }
        public String state() { return state; }
        public String delivery() { return delivery; }
        public void delivered(boolean success) { delivery = success ? "complete" : "interrupted"; }
        public void checkStreamDelivery() {
            if (streamFailure != null) throw streamFailure;
        }
        private static Problem cancelled() { return new Problem("cancelled", "Request cancelled"); }
    }
    private final Models models;
    private final Engine engine;
    private final Limits limits;
    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    // Only active requests retain prompts, pins and output buffers.
    private record Finished(String caller, String state, String delivery, long closed) {}
    private final LinkedHashMap<UUID,Finished> history = new LinkedHashMap<>();
    private final Map<Engine.Profile, CompletableFuture<Void>> drains = new HashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon(true).factory());
    private final Thread owner;
    private Job active;
    private long queuedBytes, loads, sessions, refused, cancellations, idleSince;
    private double lastRate;
    private long lastQueueNanos, lastLoadNanos, lastFirstOutputNanos, lastDeliveryNanos;
    private volatile Models.Pin resident;
    private Engine.Loaded loaded;
    private volatile boolean ready = true, closing;
    public Coordinator(Models models, Engine engine, Limits limits) {
        this.models = models; this.engine = engine; this.limits = limits;
        owner = Thread.ofPlatform().name("barista-engine-owner").daemon(true).start(this::loop);
        timer.scheduleWithFixedDelay(this::expire, 25, 25, TimeUnit.MILLISECONDS);
    }
    public synchronized Job submit(UUID id, String caller, String alias, Engine.Input input, int bytes) {
        if (closing || !ready) throw new Problem("unavailable", "Engine unavailable");
        input.sampling().requireSupport(engine.capabilities());
        if (!input.chat() && !engine.capabilities().contains("text")) throw Problem.unsupported("Text generation");
        if (input.chat() && !engine.capabilities().contains("chat")) throw Problem.unsupported("Chat");
        if (input.stream() && !engine.capabilities().contains("stream")) throw Problem.unsupported("Streaming");
        if (find(id) != null || history.containsKey(id)) throw new Problem("conflict", "Duplicate request ID");
        if (bytes < 0 || queue.size() >= limits.queueCount || bytes > limits.queueBytes - queuedBytes) {
            refused++;
            throw new Problem("busy", "Queue capacity exceeded");
        }
        Models.Pin pin = models.pin(alias);
        try {
            pin.authorize(engine.build(),input.chat());
            var profile = pin.revision().profile();
            if (drains.containsKey(profile)) throw new Problem("conflict", "Model is draining");
            if (profile.peakBytes() > limits.memoryBytes) throw new Problem("busy", "Model exceeds memory budget");
            Job job = new Job(id, caller, pin, input, bytes);
            queue.add(job);
            queuedBytes += bytes;
            notifyAll();
            return job;
        } catch (RuntimeException e) { pin.close(); refused++; throw e; }
    }
    private Job find(UUID id) {
        if (active != null && active.id.equals(id)) return active;
        return queue.stream().filter(j -> j.id.equals(id)).findFirst().orElse(null);
    }
    public synchronized Map<String,String> inspect(UUID id, String caller, boolean operator) {
        Job job = find(id);
        Finished past = history.get(id);
        String who = job != null ? job.caller : past == null ? null : past.caller;
        if (who == null || (!operator && !who.equals(caller))) throw new Problem("not_found", "Unknown request");
        return Map.of("execution", job == null ? past.state : job.state, "delivery", job == null ? past.delivery : job.delivery);
    }
    public synchronized void delivered(Job job, boolean success) {
        job.delivered(success);
        lastDeliveryNanos = System.nanoTime() - job.accepted;
        history.computeIfPresent(job.id, (k,v) -> new Finished(v.caller, v.state, job.delivery, v.closed));
    }
    public synchronized void cancel(UUID id, String caller, boolean operator) {
        inspect(id, caller, operator);
        Job job = find(id);
        if (job != null && job == active && job.state.equals("running") && !engine.capabilities().contains("cancel"))
            throw Problem.unsupported("Active generation cancellation");
        if (job != null) cancel(job, Job.cancelled());
    }
    private void cancel(Job job, Problem reason) {
        if (!job.cancelled.compareAndSet(false, true)) return;
        cancellations++;
        if (queue.remove(job)) {
            queuedBytes -= job.bytes;
            Throwable outcome = reason;
            try { job.pin.close(); } catch (RuntimeException failedRelease) { outcome = failedRelease; }
            finish(job, null, outcome);
        } else job.state = "cancelling";
        notifyAll();
    }
    public synchronized void disconnected(Job job) {
        if (find(job.id) == job) cancel(job, Job.cancelled());
    }
    public synchronized CompletableFuture<Void> stop(String alias) {
        if (!ready || closing) throw new Problem("unavailable", "Engine unavailable");
        var profile = models.lookup(alias).profile();
        var future = drains.computeIfAbsent(profile, p -> new CompletableFuture<>());
        notifyAll();
        return future;
    }
    public synchronized Map<String,Object> status() {
        var pin = resident;
        return Map.ofEntries(Map.entry("ready", ready && !closing), Map.entry("live", true),
            Map.entry("execution_ready", ready && !closing && engine.capabilities().contains("text")),
            Map.entry("last_queue_ns", lastQueueNanos), Map.entry("last_load_ns", lastLoadNanos),
            Map.entry("last_first_output_ns", lastFirstOutputNanos), Map.entry("last_end_to_end_ns", lastDeliveryNanos),
            Map.entry("engine", engine.build()), Map.entry("capabilities", engine.capabilities()),
            Map.entry("resident", pin == null ? "" : pin.revision().profile().digest()),
            Map.entry("active", active == null ? "" : active.id.toString()), Map.entry("queue_depth", queue.size()),
            Map.entry("queue_bytes", queuedBytes), Map.entry("model_loads", loads), Map.entry("sessions", sessions),
            Map.entry("reserved_peak_bytes", pin == null ? 0L : pin.revision().profile().peakBytes()),
            Map.entry("refusals", refused), Map.entry("cancellations", cancellations), Map.entry("last_tokens_per_second", lastRate));
    }
    private synchronized void expire() {
        long now = System.nanoTime();
        for (Job job : List.copyOf(queue))
            if (now - job.accepted >= limits.queueTime.toNanos()) cancel(job, new Problem("deadline", "Queue deadline exceeded"));
        if (active != null && now - active.started >= limits.runTime.toNanos()) cancel(active, new Problem("deadline", "Execution deadline exceeded"));
        history.values().removeIf(v -> now - v.closed > TimeUnit.MINUTES.toNanos(5));
        notifyAll();
    }
    private void loop() {
        try {
            while (true) {
                Job job = null;
                synchronized (this) {
                    for (var iter = drains.entrySet().iterator(); iter.hasNext();) {
                        var drain = iter.next();
                        if (queue.stream().anyMatch(j -> j.revision.profile().equals(drain.getKey()))) continue;
                        if (resident != null && resident.revision().profile().equals(drain.getKey())) break;
                        drain.getValue().complete(null); iter.remove();
                    }
                    boolean unload = resident != null && (closing || (queue.isEmpty() && System.nanoTime() - idleSince >= limits.idleTime.toNanos())
                        || (drains.containsKey(resident.revision().profile()) && queue.stream().noneMatch(j -> j.revision.profile().equals(resident.revision().profile()))));
                    if (!unload) {
                        if (closing || !ready) return;
                        job = queue.poll();
                        if (job == null) { wait(); continue; }
                        queuedBytes -= job.bytes;
                        active = job; job.started = System.nanoTime(); job.state = "preparing";
                    }
                }
                if (job == null) unload();
                else execute(job);
            }
        } catch (Throwable failure) { fence(); }
    }
    private void unload() throws Exception {
        if (loaded != null) loaded.close();
        loaded = null;
        if (resident != null) resident.close();
        resident = null;
    }
    private synchronized void fence() {
        ready = false;
        var problem = new Problem("unavailable", "Engine cleanup uncertain; restart required");
        for (Job j : List.copyOf(queue)) cancel(j, problem);
        drains.values().forEach(f -> f.completeExceptionally(problem));
        drains.clear();
        notifyAll();
    }
    private void acceptCommittedText(Job job, String text) {
        if (job.firstOutput == 0) job.firstOutput = System.nanoTime();
        if (!job.input.stream() || job.streamFailure != null) return;

        long remaining = 4 * 1024 * 1024L - job.emittedBytes;
        int bytes = text.length() > remaining ? -1 : text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        if (bytes < 0 || bytes > remaining) {
            job.streamFailure = new Problem("output_limit", "Output exceeds byte limit");
        } else if (!job.deltas.offer(text)) {
            job.streamFailure = new Problem("slow_reader", "Output buffer full");
        } else {
            job.emittedBytes += bytes;
            return;
        }
        synchronized (this) { cancel(job, job.streamFailure); }
    }
    private void execute(Job job) {
        Engine.Session session = null;
        Engine.Result result = null;
        Throwable failure = null;
        try {
            if (resident == null || !resident.revision().profile().equals(job.revision.profile())
                    || !resident.path().equals(job.pin.path())) {
                job.pin.authorize(engine.build(), job.input.chat());
                try { unload(); } catch (Exception e) { fence(); throw e; }
                long loadStart = System.nanoTime();
                loaded = engine.open(job.pin.path(), job.revision.profile());
                resident = job.pin;
                synchronized (this) { loads++; lastLoadNanos = System.nanoTime() - loadStart; }
            }
            if (job.cancelled.get()) throw Job.cancelled();
            job.pin.authorize(engine.build(), job.input.chat());
            session = loaded.session();
            synchronized (this) { sessions++; }
            session.prepare(job.input);
            if (job.cancelled.get()) throw Job.cancelled();
            job.state = "running"; job.prepared.complete(null);
            long start = System.nanoTime();
            result = session.generate(job.cancelled::get, text -> acceptCommittedText(job, text));
            if (result.text().length() > 4 * 1024 * 1024 || result.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 4 * 1024 * 1024)
                throw new Problem("output_limit", "Output exceeds byte limit");
            synchronized (this) { lastRate = result.outputTokens() * 1e9 / Math.max(1, System.nanoTime() - start); }
        } catch (Throwable e) { failure = e; }
        finally {
            job.state = "releasing";
            try { if (session != null) session.close(); }
            catch (Throwable e) { fence(); failure = new Problem("unavailable", "Session release failed"); }
            if (ready && failure != null && !(failure instanceof Problem) && loaded != null) {
                try { unload(); }
                catch (Exception closeFailure) { fence(); failure = new Problem("unavailable", "Model release failed"); }
            }
            synchronized (this) {
                if (ready && job.pin != resident) {
                    try { job.pin.close(); }
                    catch (RuntimeException releaseFailure) { fence(); failure = releaseFailure; }
                }
                lastQueueNanos = job.started - job.accepted;
                lastFirstOutputNanos = job.firstOutput == 0 ? 0 : job.firstOutput - job.accepted;
                finish(job, result, failure);
                active = null;
                idleSince = System.nanoTime();
                notifyAll();
            }
        }
    }
    private void finish(Job job, Engine.Result result, Throwable error) {
        job.state = error == null ? "succeeded" : error instanceof Problem p ? p.code() : "execution_error";
        if (history.size() >= 1024) history.pollFirstEntry();
        history.put(job.id, new Finished(job.caller, job.state, job.delivery, System.nanoTime()));
        if (error == null) job.result.complete(result);
        else { job.prepared.completeExceptionally(error); job.result.completeExceptionally(error); }
    }
    @Override public void close() {
        synchronized (this) {
            closing = true;
            for (Job job : List.copyOf(queue)) cancel(job, Job.cancelled());
            if (active != null) cancel(active, Job.cancelled());
            notifyAll();
        }
        timer.shutdownNow();
        try { owner.join(Duration.ofSeconds(5)); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (owner.isAlive() || !ready) throw new IllegalStateException("Engine did not confirm shutdown");
    }
}
