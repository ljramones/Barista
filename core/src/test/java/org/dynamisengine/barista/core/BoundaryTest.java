package org.dynamisengine.barista.core;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.util.spi.ToolProvider;
import static org.junit.jupiter.api.Assertions.*;

class BoundaryTest {
    @Test void coreHasNoTransportOrEngineImports() {
        var report=new StringWriter();
        var printer=new PrintWriter(report);
        int rc=ToolProvider.findFirst("jdeps").orElseThrow().run(printer,printer,"-verbose:class","target/classes");
        assertEquals(0,rc,report.toString());
        for(String forbidden : new String[]{"java.net.http","com.sun.net.httpserver","org.dynamisengine.nn.","javafx."})
            assertFalse(report.toString().contains(forbidden),report.toString());
    }
}
