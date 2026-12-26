package org.dynamisengine.barista.server;

import com.sun.net.httpserver.HttpServer;
import org.dynamisengine.barista.core.Coordinator;
import org.dynamisengine.barista.protocol.Wire;
import org.dynamisengine.barista.store.Catalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit socket gate. A denied bind fails the requested gate. */
class LoopbackIT {
    @TempDir Path tmp;
    @Test void realSocketsDeliverLiveTextAndDetectDisconnectBeforeRelease() throws Exception {
        var cfg=Settings.read(Map.of());
        var engine=new ScriptedEngine();
        engine.waitForCancel=true; engine.delayClose=true;
        var dir=tmp.resolve("data");
        try(var catalog=new Catalog(dir,1024,0,TestAdmission.INSTANCE);
            var coordinator=new Coordinator(catalog,engine,cfg.limits());
            var executor=Executors.newVirtualThreadPerTaskExecutor();
            var client=HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            var keys=Credentials.load(dir);
            catalog.install("a",new ByteArrayInputStream("fixture-A".getBytes()),null,engine);
            var http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),8);
            http.setExecutor(executor); http.createContext("/",new Service(catalog,engine,coordinator,keys,8)); http.start();
            try {
                URI base=URI.create("http://127.0.0.1:"+http.getAddress().getPort()+"/v1/completions");
                var request=HttpRequest.newBuilder(base).header("Authorization","Bearer "+keys.inference());
                var first=request.POST(HttpRequest.BodyPublishers.ofString("{\"model\":\"a\",\"prompt\":\"first\",\"stream\":true}")).build();
                var live=client.send(first,HttpResponse.BodyHandlers.ofInputStream());
                assertEquals(200,live.statusCode());
                var reader=new BufferedReader(new InputStreamReader(live.body(),StandardCharsets.UTF_8));
                assertTrue(reader.readLine().contains("first"));
                var second=request.POST(HttpRequest.BodyPublishers.ofString("{\"model\":\"a\",\"prompt\":\"second\"}")).build();
                var next=client.sendAsync(second,HttpResponse.BodyHandlers.ofString());
                live.body().close();
                assertTrue(engine.releasing.await(5,TimeUnit.SECONDS),"Transport failed to signal generation");
                assertFalse(next.isDone());
                engine.allowClose.countDown();
                var response=next.get(5,TimeUnit.SECONDS);
                assertEquals(200,response.statusCode());
                assertEquals("second",Wire.JSON.readTree(response.body()).path("choices").get(0).path("text").asText());
                assertEquals(1L,coordinator.status().get("model_loads"));
            } finally { engine.allowClose.countDown(); http.stop(0); }
        }
    }
}
