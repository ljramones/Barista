package org.dynamisengine.barista.server;

import org.dynamisengine.barista.core.Coordinator;
import org.dynamisengine.barista.protocol.Wire;
import org.dynamisengine.barista.store.Catalog;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class ServiceTest {
    @TempDir Path tmp;
    Catalog catalog;
    Coordinator queue;
    Service service;
    Credentials keys;
    ScriptedEngine engine = new ScriptedEngine();
    @BeforeEach void setup() throws Exception {
        var config=Settings.read(Map.of());
        var home=tmp.resolve("service");
        catalog=new Catalog(home,1024,0,TestAdmission.INSTANCE);
        keys=Credentials.load(home);
        queue=new Coordinator(catalog,engine,config.limits());
        service=new Service(catalog,engine,queue,keys,8);
    }
    @AfterEach void close() throws Exception {queue.close();catalog.close();}
    Exchange call(String method,String path,String body,String key,int code) {
        var x=new Exchange(method,path,body,key); service.handle(x); assertEquals(code,x.code,x.body()); return x;
    }
    void install() {call("POST","/barista/v1/imports?alias=test","fixture-one",keys.operator(),201);}
    @Test void localAccessAndCredentials() throws Exception {
        assertNotEquals(keys.inference(),keys.operator());
        assertEquals(keys,Credentials.load(tmp.resolve("service")));
        call("GET","/v1/models","",null,401);
        call("POST","/barista/v1/imports?alias=test","fixture-one",keys.inference(),403);
        call("GET","/barista/v1/status","",keys.inference(),403);
        for(String header:new String[]{"Host","Origin"}) {
            var x=new Exchange("GET","/v1/models","",keys.operator()); x.getRequestHeaders().set(header,"untrusted.invalid");
            service.handle(x); assertEquals(403,x.code);
        }
        install();
        assertEquals("test",Wire.JSON.readTree(call("GET","/v1/models","",keys.inference(),200).body()).path("data").get(0).path("id").asText());
        call("DELETE","/barista/v1/models/test","",keys.inference(),403);
        call("POST","/barista/v1/models/test/stop","",keys.inference(),403);
        call("DELETE","/barista/v1/models/test","",keys.operator(),200);
    }
    @Test void structuresAndLimitsAreEnforcedBeforeGeneration() {
        install();
        for (String body : new String[]{"{}", "{\"model\":5}", "{\"model\":\"test\",\"prompt\":5}",
            "{\"model\":\"test\",\"prompt\":\"x\",\"seed\":1.5}", "{\"model\":\"test\",\"prompt\":\"x\",\"n\":3}",
            "{\"model\":\"test\",\"prompt\":\"x\",\"prompt\":\"y\"}"})
            call("POST","/v1/completions",body,keys.inference(),400);
        call("POST","/v1/completions","x".repeat(Wire.REQUEST_LIMIT+1),keys.inference(),413);
        call("POST","/barista/v1/imports?alias=%2e%2e","fixture-one",keys.operator(),400);
        assertEquals(0L,queue.status().get("sessions"));
    }
    @Test void chatTextStreamingAndCompleteResponsesAgree() throws Exception {
        install();
        for(boolean chat : new boolean[]{false,true}) {
            String field=chat ? "\"messages\":[{\"role\":\"user\",\"content\":\"café 🌍\"}]" : "\"prompt\":\"café 🌍\"";
            String body="{\"model\":\"test\","+field;
            String path=chat?"/v1/chat/completions":"/v1/completions";
            var result=Wire.JSON.readTree(call("POST",path,body+"}",keys.inference(),200).body());
            assertEquals(3,result.path("usage").path("total_tokens").asInt());
            var choice=result.path("choices").get(0);
            assertEquals("café 🌍",chat?choice.path("message").path("content").asText():choice.path("text").asText());
            var stream=call("POST",path,body+",\"stream\":true}",keys.inference(),200);
            assertTrue(stream.body().contains("café 🌍"));
            assertTrue(stream.body().contains("\"barista\""));
            assertTrue(stream.body().endsWith("data: [DONE]\n\n"));
        }
    }
    @Test void brokenResponseWriterCancelsGeneration() throws Exception {
        install(); engine.waitForCancel=true;
        var x=new Exchange("POST","/v1/completions","{\"model\":\"test\",\"prompt\":\"x\",\"stream\":true}",keys.inference());
        x.output=new OutputStream(){public void write(int b)throws IOException{throw new IOException("closed");}};
        service.handle(x);
        assertTrue(engine.releasing.await(2,TimeUnit.SECONDS));
        String id=x.getResponseHeaders().getFirst("X-Request-ID");
        var status=call("GET","/barista/v1/requests/"+id,"",keys.inference(),200);
        assertEquals("interrupted",Wire.JSON.readTree(status.body()).path("delivery").asText());
    }
    @Test void prefillDisconnectUsesHeartbeatWithoutWaitingForAToken() throws Exception {
        install(); engine.waitForCancel=true; engine.silentPrefill=true;
        var x=new Exchange("POST","/v1/completions","{\"model\":\"test\",\"prompt\":\"x\",\"stream\":true}",keys.inference());
        x.output=new OutputStream(){public void write(int b)throws IOException{throw new IOException("closed");}};
        service.handle(x);
        assertTrue(engine.releasing.await(2,TimeUnit.SECONDS));
        assertEquals(1L,queue.status().get("cancellations"));
    }
    @Test void stalledWriterCannotHoldTheEngineOwner() throws Exception {
        install(); engine.extraChunks=64;
        var resume=new java.util.concurrent.CountDownLatch(1);
        var x=new Exchange("POST","/v1/completions","{\"model\":\"test\",\"prompt\":\"x\",\"stream\":true}",keys.inference());
        x.output=new OutputStream(){
            public void write(int b)throws IOException{
                engine.writerEntered.countDown();
                try { if(!resume.await(3,TimeUnit.SECONDS)) throw new IOException("test timeout"); x.bytes.write(b); }
                catch(InterruptedException e) { throw new IOException(e); }
            }
        };
        var handler=Thread.ofVirtual().start(()->service.handle(x));
        try {
            assertTrue(engine.releasing.await(2,TimeUnit.SECONDS),"Engine blocked on network writer");
            engine.extraChunks=0;
            call("POST","/v1/completions","{\"model\":\"test\",\"prompt\":\"second\"}",keys.inference(),200);
        } finally { resume.countDown(); handler.join(3000); }
        assertFalse(handler.isAlive());
        assertTrue(engine.events.contains("engine observed cancellation"));
        assertTrue(x.body().contains("\"code\":\"slow_reader\""));
        assertFalse(x.body().contains("[DONE]"));
        String id=x.getResponseHeaders().getFirst("X-Request-ID");
        assertEquals(Map.of("execution","cancelled","delivery","interrupted"),
            queue.inspect(java.util.UUID.fromString(id),"inference",false));
    }
    @Test void serviceDoesNotEchoPromptsInErrors() {
        install();
        String body="{\"model\":\"unknown\",\"prompt\":\"private marker\"}";
        var response=call("POST","/v1/completions",body,keys.inference(),404);
        assertFalse(response.body().contains("private marker"));
        assertFalse(response.body().contains(keys.inference()));
    }
}
