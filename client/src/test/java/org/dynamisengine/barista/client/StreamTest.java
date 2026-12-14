package org.dynamisengine.barista.client;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StreamTest {
    InputStream body(String s){return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));}
    @Test void committedTextAndTerminalReceipt() throws Exception {
        var chunks=new ArrayList<String>();
        var result=BaristaClient.readEvents(body(": heartbeat\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"🌍\"}}]}\n\n"
            +"data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{},\"barista\":{}}\n\ndata: [DONE]\n\n"),true,chunks::add);
        assertEquals("🌍",String.join("",chunks)); assertTrue(result.has("barista"));
    }
    @Test void interruptedOrMalformedStreamNeverSucceeds() {
        for(String s:List.of("", "data: [DONE]\n\n", "data: {\"error\":{\"code\":\"cancelled\"}}\n\n",
            "data: {\"choices\":[{\"text\":\"partial\"}]}\n\n"))
            assertThrows(IOException.class,()->BaristaClient.readEvents(body(s),false,x->{}));
    }
}
