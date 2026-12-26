package org.dynamisengine.barista.server;

import com.sun.net.httpserver.HttpServer;
import org.dynamisengine.barista.core.*;
import org.dynamisengine.barista.expresso.Binding;
import org.dynamisengine.barista.protocol.Wire;
import org.dynamisengine.barista.store.Catalog;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public final class Main {
    public static void main(String[] args) {
        if (args.length != 0) { System.err.println("Usage: barista serve"); System.exit(2); }
        try { run(); } catch (Exception | LinkageError e) { System.err.println("Barista startup failed: " + e.getMessage()); System.exit(3); }
    }
    private static void run() throws Exception {
        Engine engine = Binding.load();
        var settings = Settings.read(System.getenv());
        System.setProperty("sun.net.httpserver.maxReqTime", "180");
        System.setProperty("sun.net.httpserver.maxRspTime", Long.toString(settings.limits().runTime().plus(settings.limits().queueTime()).plusSeconds(15).toSeconds()));
        System.setProperty("jdk.httpserver.maxConnections", Integer.toString(settings.connections()));
        System.setProperty("sun.net.httpserver.maxReqHeaderSize", "16384");
        Path home = Wire.home();
        try (var catalog = new Catalog(home, settings.maxImport(), settings.diskReserve(),
                org.dynamisengine.barista.store.WorkerAdmission.configured(System.getenv()));
             var coordinator = new Coordinator(catalog, engine, settings.limits());
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var credentials = Credentials.load(home);
            var http = HttpServer.create(new InetSocketAddress("127.0.0.1", settings.port()), settings.connections());
            http.setExecutor(executor);
            http.createContext("/", new Service(catalog, engine, coordinator, credentials, settings.connections()));
            var stopping = new CountDownLatch(1);
            var stopped = new CountDownLatch(1);
            Thread hook = Thread.ofPlatform().unstarted(() -> {
                stopping.countDown();
                try { stopped.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            Runtime.getRuntime().addShutdownHook(hook);
            Path discovery = home.resolve("discovery.json");
            try {
                http.start();
                var info = new Wire.Discovery(1, http.getAddress().getPort(), UUID.randomUUID().toString());
                Path tmp = Files.createTempFile(home, "discovery-", ".tmp");
                try {
                    Files.write(tmp, Wire.JSON.writeValueAsBytes(info));
                    Files.move(tmp, discovery, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally { Files.deleteIfExists(tmp); }
                System.err.println("Listening on http://127.0.0.1:" + info.port());
                stopping.await();
            } finally {
                Files.deleteIfExists(discovery);
                http.stop(0);
                try { coordinator.close(); } finally { stopped.countDown(); }
            }
        }
    }
}
